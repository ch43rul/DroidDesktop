package com.droiddesktop.launcher.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OrderedInputQueueTest {

    private val holdNs = 4_000_000L
    private val gapNs = 4_000_000L
    private val tailPadNs = 1_000_000L

    @Test
    fun clickHoverDragScrollAndDoubleClickExecuteWithoutInversions() {
        val queue = OrderedInputQueue(workerName = "Test-InputQueue-Order")
        try {
            // 1) click -> hover (repeat 10x)
            repeat(10) { i ->
                val events = Collections.synchronizedList(ArrayList<String>())
                val done = CountDownLatch(3)
                queue.enqueueClick(
                    isDouble = false,
                    holdNs = holdNs,
                    doubleGapNs = gapNs,
                    tailPadNs = tailPadNs,
                    onDown = { idx, _ -> events.add("C${i}_DOWN_$idx"); done.countDown() },
                    onUp = { idx, _ -> events.add("C${i}_UP_$idx"); done.countDown() }
                )
                queue.enqueueEvent(OrderedInputQueue.InputKind.HOVER, coalesceHover = true) {
                    events.add("HOVER_$i")
                    done.countDown()
                }
                assertTrue("Timed out on click->hover #$i", done.await(2, TimeUnit.SECONDS))
                assertEquals(listOf("C${i}_DOWN_0", "C${i}_UP_0", "HOVER_$i"), events)
            }

            // 2) click -> drag (DOWN, MOVE, UP)
            repeat(10) { i ->
                val events = Collections.synchronizedList(ArrayList<String>())
                val done = CountDownLatch(5)
                queue.enqueueClick(
                    isDouble = false,
                    holdNs = holdNs,
                    doubleGapNs = gapNs,
                    tailPadNs = tailPadNs,
                    onDown = { _, _ -> events.add("C_DOWN"); done.countDown() },
                    onUp = { _, _ -> events.add("C_UP"); done.countDown() }
                )
                queue.enqueueEvent(OrderedInputQueue.InputKind.DRAG) { events.add("DRAG_DOWN"); done.countDown() }
                queue.enqueueEvent(OrderedInputQueue.InputKind.DRAG) { events.add("DRAG_MOVE"); done.countDown() }
                queue.enqueueEvent(OrderedInputQueue.InputKind.DRAG) { events.add("DRAG_UP"); done.countDown() }
                assertTrue("Timed out on click->drag #$i", done.await(2, TimeUnit.SECONDS))
                assertEquals(listOf("C_DOWN", "C_UP", "DRAG_DOWN", "DRAG_MOVE", "DRAG_UP"), events)
            }

            // 3) doubleClick -> hover -> drag
            repeat(10) { i ->
                val events = Collections.synchronizedList(ArrayList<String>())
                val done = CountDownLatch(6)
                queue.enqueueClick(
                    isDouble = true,
                    holdNs = holdNs,
                    doubleGapNs = gapNs,
                    tailPadNs = tailPadNs,
                    onDown = { idx, _ -> events.add("DC_DOWN_$idx"); done.countDown() },
                    onUp = { idx, _ -> events.add("DC_UP_$idx"); done.countDown() }
                )
                queue.enqueueEvent(OrderedInputQueue.InputKind.HOVER, coalesceHover = true) {
                    events.add("HOVER")
                    done.countDown()
                }
                queue.enqueueEvent(OrderedInputQueue.InputKind.DRAG) {
                    events.add("DRAG")
                    done.countDown()
                }
                assertTrue("Timed out on doubleClick->hover->drag #$i", done.await(2, TimeUnit.SECONDS))
                assertEquals(
                    listOf("DC_DOWN_0", "DC_UP_0", "DC_DOWN_1", "DC_UP_1", "HOVER", "DRAG"),
                    events
                )
            }

            // 4) click -> scroll
            repeat(10) { i ->
                val events = Collections.synchronizedList(ArrayList<String>())
                val done = CountDownLatch(3)
                queue.enqueueClick(
                    isDouble = false,
                    holdNs = holdNs,
                    doubleGapNs = gapNs,
                    tailPadNs = tailPadNs,
                    onDown = { _, _ -> events.add("C_DOWN"); done.countDown() },
                    onUp = { _, _ -> events.add("C_UP"); done.countDown() }
                )
                queue.enqueueEvent(OrderedInputQueue.InputKind.SCROLL) {
                    events.add("SCROLL")
                    done.countDown()
                }
                assertTrue("Timed out on click->scroll #$i", done.await(2, TimeUnit.SECONDS))
                assertEquals(listOf("C_DOWN", "C_UP", "SCROLL"), events)
            }
        } finally {
            queue.shutdown()
        }
    }

    @Test
    fun concurrentProducersAndJitteredClicksNeverNestDownBeforeUp() {
        val queue = OrderedInputQueue(workerName = "Test-InputQueue-Concurrent")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val totalClicksPerProducer = 15
            val events = Collections.synchronizedList(ArrayList<Pair<Int, String>>())
            val clickIdGen = AtomicInteger(0)
            val done = CountDownLatch(totalClicksPerProducer * 2 * 2)
            val startGate = CountDownLatch(1)

            repeat(2) {
                pool.execute {
                    startGate.await()
                    repeat(totalClicksPerProducer) { idx ->
                        val id = clickIdGen.incrementAndGet()
                        queue.enqueueClick(
                            isDouble = false,
                            holdNs = 2_000_000L,
                            doubleGapNs = 0L,
                            tailPadNs = 1_000_000L,
                            onDown = { _, _ ->
                                if (idx % 5 == 0) Thread.sleep(3)
                                events.add(id to "DOWN")
                                done.countDown()
                            },
                            onUp = { _, _ ->
                                events.add(id to "UP")
                                done.countDown()
                            }
                        )
                    }
                }
            }
            startGate.countDown()
            assertTrue("Timed out waiting for concurrent clicks", done.await(5, TimeUnit.SECONDS))

            assertEquals(totalClicksPerProducer * 2 * 2, events.size)
            var idx = 0
            while (idx < events.size) {
                val down = events[idx]
                val up = events[idx + 1]
                assertEquals("Expected DOWN at $idx", "DOWN", down.second)
                assertEquals("Expected UP at ${idx + 1}", "UP", up.second)
                assertEquals("Mismatched UP for click id at $idx", down.first, up.first)
                idx += 2
            }
        } finally {
            pool.shutdownNow()
            queue.shutdown()
        }
    }

    @Test
    fun hoverCoalescesOnlyAtQueueTailAndEpochCancelsStaleFallback() {
        val queue = OrderedInputQueue(workerName = "Test-InputQueue-Coalesce")
        try {
            val events = Collections.synchronizedList(ArrayList<String>())
            val releaseGate = CountDownLatch(1)
            val done = CountDownLatch(4) // click DOWN + click UP + final coalesced hover + drag

            var singleEpoch = -1L
            val click1Epoch = queue.enqueueClick(
                isDouble = false,
                holdNs = 1_000_000L,
                doubleGapNs = 0L,
                tailPadNs = 1_000_000L,
                onDown = { _, epoch ->
                    singleEpoch = epoch
                    releaseGate.await(2, TimeUnit.SECONDS)
                    events.add("DOWN")
                    done.countDown()
                },
                onUp = { _, _ ->
                    events.add("UP")
                    done.countDown()
                }
            )

            // Queue 3 consecutive hovers while click DOWN is held; only the last should run.
            queue.enqueueEvent(OrderedInputQueue.InputKind.HOVER, coalesceHover = true) {
                events.add("HOVER_1")
            }
            queue.enqueueEvent(OrderedInputQueue.InputKind.HOVER, coalesceHover = true) {
                events.add("HOVER_2")
            }
            val latestHoverEpoch = queue.enqueueEvent(OrderedInputQueue.InputKind.HOVER, coalesceHover = true) {
                events.add("HOVER_3")
                done.countDown()
            }

            assertFalse("Newer hover must invalidate older click epoch", queue.isCurrentEpoch(click1Epoch))
            assertTrue("Latest hover epoch must be current", queue.isCurrentEpoch(latestHoverEpoch))

            val dragEpoch = queue.enqueueEvent(OrderedInputQueue.InputKind.DRAG) {
                events.add("DRAG")
                done.countDown()
            }
            assertFalse(queue.isCurrentEpoch(latestHoverEpoch))
            assertTrue(queue.isCurrentEpoch(dragEpoch))

            releaseGate.countDown()
            assertTrue("Timed out waiting for coalesced hover + drag", done.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("DOWN", "UP", "HOVER_3", "DRAG"), events)
            assertEquals(click1Epoch, singleEpoch)

            queue.shutdown()
            assertFalse("Shutdown must invalidate last epoch", queue.isCurrentEpoch(dragEpoch))
            assertEquals(-1L, queue.enqueueEvent(OrderedInputQueue.InputKind.KEY) {})
        } finally {
            queue.shutdown()
        }
    }

    @Test
    fun doubleClickFirstClickEpochIsInvalidatedBySecondClick() {
        val queue = OrderedInputQueue(workerName = "Test-InputQueue-DoubleEpoch")
        try {
            val epochs = Collections.synchronizedList(ArrayList<Pair<Int, Long>>())
            val done = CountDownLatch(2)
            val returnedEpoch = queue.enqueueClick(
                isDouble = true,
                holdNs = 1_000_000L,
                doubleGapNs = 1_000_000L,
                tailPadNs = 0L,
                onDown = { _, _ -> },
                onUp = { idx, epoch ->
                    epochs.add(idx to epoch)
                    done.countDown()
                }
            )
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertEquals(2, epochs.size)
            assertFalse("First click epoch must not remain current", queue.isCurrentEpoch(epochs[0].second))
            assertTrue("Second click epoch must match returned epoch and be current", queue.isCurrentEpoch(epochs[1].second))
            assertEquals(returnedEpoch, epochs[1].second)
        } finally {
            queue.shutdown()
        }
    }
}
