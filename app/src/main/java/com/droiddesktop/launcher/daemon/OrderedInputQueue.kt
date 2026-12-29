package com.droiddesktop.launcher.daemon

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/**
 * Pure JVM-testable single-lane FIFO input queue ordered by monotonic target timestamps.
 *
 * Guarantees strict non-inverting execution order across clicks, double-clicks, hovers, drags,
 * scrolls, and key events even under scheduling jitter, GC stalls, or concurrent producers:
 * - Click `DOWN`/`UP` (and double-click `DOWN1 -> UP1 -> DOWN2 -> UP2`) are anchored to a single
 *   monotonic `startNs` computed under `lock` and appended strictly behind `scheduledTailNs`.
 * - Non-click events execute immediately (`executeAtNs = nowNs`) when no click is in flight, or
 *   strictly after `scheduledTailNs` when a click hold is pending.
 * - Consecutive queued `HOVER` events coalesce in place at the queue tail without reordering past
 *   clicks, drags, scrolls, or keys.
 * - A monotonic [inputEpoch] lets async fallback actions (e.g., `input tap`) skip stale replays
 *   whenever any newer input has been enqueued.
 */
class OrderedInputQueue(
    private val clockNs: () -> Long = System::nanoTime,
    private val workerName: String = "DroidDesktop-DaemonInput",
    private val onError: (Throwable) -> Unit = {}
) {
    enum class InputKind {
        CLICK_DOWN,
        CLICK_UP,
        HOVER,
        DRAG,
        SCROLL,
        KEY
    }

    private data class ScheduledItem(
        val executeAtNs: Long,
        val seq: Long,
        val kind: InputKind,
        val action: () -> Unit
    )

    private val lock = ReentrantLock()
    private val condition = lock.newCondition()
    private val deque = ArrayDeque<ScheduledItem>()
    private val inputEpoch = AtomicLong(0L)

    private var nextSeq: Long = 0L
    private var hasTail: Boolean = false
    private var scheduledTailNs: Long = 0L
    private var shutdownRequested: Boolean = false
    private var workerThread: Thread? = null

    fun currentEpoch(): Long = inputEpoch.get()

    fun isCurrentEpoch(epoch: Long): Boolean = epoch > 0L && inputEpoch.get() == epoch

    fun enqueueClick(
        isDouble: Boolean,
        holdNs: Long,
        doubleGapNs: Long,
        tailPadNs: Long,
        onDown: (clickIndex: Int, epoch: Long) -> Unit,
        onUp: (clickIndex: Int, epoch: Long) -> Unit
    ): Long {
        val safeHoldNs = holdNs.coerceAtLeast(0L)
        val safeGapNs = doubleGapNs.coerceAtLeast(0L)
        val safeTailPadNs = tailPadNs.coerceAtLeast(0L)

        lock.lock()
        try {
            if (shutdownRequested) return -1L
            ensureWorkerStartedLocked()
            val nowNs = clockNs()
            val startNs = if (hasTail && scheduledTailNs > nowNs) scheduledTailNs else nowNs

            val click1Epoch = inputEpoch.incrementAndGet()
            val up1Ns = startNs + safeHoldNs
            deque.addLast(ScheduledItem(startNs, nextSeq++, InputKind.CLICK_DOWN) { onDown(0, click1Epoch) })
            deque.addLast(ScheduledItem(up1Ns, nextSeq++, InputKind.CLICK_UP) { onUp(0, click1Epoch) })

            val lastEpoch = if (isDouble) {
                val click2Epoch = inputEpoch.incrementAndGet()
                val down2Ns = up1Ns + safeGapNs
                val up2Ns = down2Ns + safeHoldNs
                deque.addLast(ScheduledItem(down2Ns, nextSeq++, InputKind.CLICK_DOWN) { onDown(1, click2Epoch) })
                deque.addLast(ScheduledItem(up2Ns, nextSeq++, InputKind.CLICK_UP) { onUp(1, click2Epoch) })
                scheduledTailNs = up2Ns + safeTailPadNs
                click2Epoch
            } else {
                scheduledTailNs = up1Ns + safeTailPadNs
                click1Epoch
            }
            hasTail = true
            condition.signal()
            return lastEpoch
        } finally {
            lock.unlock()
        }
    }

    fun enqueueEvent(
        kind: InputKind,
        coalesceHover: Boolean = false,
        action: () -> Unit
    ): Long {
        lock.lock()
        try {
            if (shutdownRequested) return -1L
            ensureWorkerStartedLocked()
            val nowNs = clockNs()
            val executeAtNs = if (hasTail && scheduledTailNs > nowNs) scheduledTailNs else nowNs
            val epoch = inputEpoch.incrementAndGet()
            if (coalesceHover && kind == InputKind.HOVER) {
                val last = deque.lastOrNull()
                if (last != null && last.kind == InputKind.HOVER) {
                    deque.removeLast()
                    deque.addLast(ScheduledItem(last.executeAtNs, nextSeq++, InputKind.HOVER, action))
                    condition.signal()
                    return epoch
                }
            }
            deque.addLast(ScheduledItem(executeAtNs, nextSeq++, kind, action))
            scheduledTailNs = executeAtNs
            hasTail = true
            condition.signal()
            return epoch
        } finally {
            lock.unlock()
        }
    }

    fun shutdown() {
        val threadToInterrupt: Thread?
        lock.lock()
        try {
            shutdownRequested = true
            inputEpoch.incrementAndGet()
            deque.clear()
            condition.signalAll()
            threadToInterrupt = workerThread
        } finally {
            lock.unlock()
        }
        threadToInterrupt?.interrupt()
    }

    private fun ensureWorkerStartedLocked() {
        if (workerThread != null) return
        val thread = Thread(::workerLoop, workerName).apply {
            isDaemon = true
            start()
        }
        workerThread = thread
    }

    private fun workerLoop() {
        while (true) {
            val item: ScheduledItem
            lock.lock()
            try {
                while (true) {
                    if (shutdownRequested) return
                    val head = deque.firstOrNull()
                    if (head == null) {
                        condition.await()
                        continue
                    }
                    val remainingNs = head.executeAtNs - clockNs()
                    if (remainingNs <= 0L) {
                        item = deque.removeFirst()
                        break
                    }
                    condition.awaitNanos(remainingNs)
                }
            } catch (_: InterruptedException) {
                if (shutdownRequested) return
                continue
            } finally {
                lock.unlock()
            }
            try {
                item.action()
            } catch (err: Throwable) {
                onError(err)
            }
        }
    }
}
