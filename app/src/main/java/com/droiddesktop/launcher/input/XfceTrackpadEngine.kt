package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-Kotlin invisible fullscreen XFCE trackpad state machine.
 *
 * Uses an injectable [nowMs] clock on every transition so gesture timing
 * (500ms right-click hold, 180ms hold ring delay, 250ms double-tap-drag window)
 * is 100% deterministically unit-testable with zero Android framework dependencies.
 */
class XfceTrackpadEngine(
    private val physics: XfcePointerPhysics = XfcePointerPhysics()
) {
    private enum class GestureState {
        IDLE,
        DELEGATED,
        EDGE_SCROLLING,
        TOUCH_DOWN,
        PENDING_DRAG_HOLD,
        MOVING_CURSOR,
        DRAGGING,
        RIGHT_CLICK_FIRED
    }

    var cursorX: Float = 0f
        private set

    var cursorY: Float = 0f
        private set

    val isDragging: Boolean
        get() = state == GestureState.DRAGGING

    /** True when the caller should drive [tick] to advance hold or drag-promotion timers. */
    val needsTick: Boolean
        get() = state == GestureState.TOUCH_DOWN || state == GestureState.PENDING_DRAG_HOLD

    private var state: GestureState = GestureState.IDLE
    private var displayWidth: Int = DEFAULT_DISPLAY_WIDTH
    private var displayHeight: Int = DEFAULT_DISPLAY_HEIGHT
    private var cursorInitialized: Boolean = false
    private var floatingKeyboardBounds: PixelRect? = null
    private var edgeScrollStripPx: Float = DEFAULT_EDGE_SCROLL_STRIP_PX
    private var tapSlopPx: Float = DEFAULT_TAP_SLOP_PX

    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var downMs: Long = 0L
    private var lastMoveMs: Long = 0L
    private var dragDownMs: Long = 0L
    private var lastCompletedTapMs: Long? = null
    private var holdRingVisible: Boolean = false
    private var pendingHoverContext: HoverContext = HoverContext.DEFAULT
    private var activeDragShape: CursorShape = CursorShape.HAND_GRAB

    fun setDisplaySize(width: Int, height: Int) {
        displayWidth = width.coerceAtLeast(1)
        displayHeight = height.coerceAtLeast(1)
        if (!cursorInitialized) {
            cursorX = clampCursorX(displayWidth * 0.5f)
            cursorY = clampCursorY(displayHeight * 0.5f)
            cursorInitialized = true
        } else {
            cursorX = clampCursorX(cursorX)
            cursorY = clampCursorY(cursorY)
        }
    }

    fun setFloatingKeyboardBounds(bounds: PixelRect?) {
        floatingKeyboardBounds = bounds
    }

    fun setEdgeScrollStripPx(px: Float) {
        edgeScrollStripPx = if (px.isFinite()) px.coerceAtLeast(0f) else 0f
    }

    fun setTapSlopPx(px: Float) {
        tapSlopPx = if (px.isFinite()) px.coerceAtLeast(0f) else 0f
    }

    fun setSensitivity(v: Float) {
        physics.sensitivity = v
    }

    fun setAcceleration(v: Float) {
        physics.acceleration = v
    }

    fun setCursorPosition(x: Float, y: Float) {
        cursorInitialized = true
        cursorX = clampCursorX(x)
        cursorY = clampCursorY(y)
    }

    fun onPointerDown(
        x: Float,
        y: Float,
        nowMs: Long,
        hoverContext: HoverContext = HoverContext.DEFAULT
    ): List<TrackpadAction> {
        if (!x.isFinite() || !y.isFinite()) return emptyList()

        val cleanup = if (state != GestureState.IDLE) onPointerCancel() else emptyList()

        physics.resetRemainder()
        downX = x
        downY = y
        lastX = x
        lastY = y
        downMs = nowMs
        lastMoveMs = nowMs
        holdRingVisible = false
        pendingHoverContext = hoverContext

        val kbdBounds = floatingKeyboardBounds
        if (kbdBounds != null && kbdBounds.contains(x, y)) {
            state = GestureState.DELEGATED
            lastCompletedTapMs = null
            return cleanup + TrackpadAction.DelegateDirectTouch
        }

        if (edgeScrollStripPx > 0f && x >= displayWidth - edgeScrollStripPx) {
            state = GestureState.EDGE_SCROLLING
            lastCompletedTapMs = null
            return cleanup
        }

        val previousTapMs = lastCompletedTapMs
        if (previousTapMs != null && (nowMs - previousTapMs) in 0L..DOUBLE_TAP_DRAG_WINDOW_MS) {
            state = GestureState.PENDING_DRAG_HOLD
            dragDownMs = nowMs
            activeDragShape = resolveDragShape(hoverContext)
            return cleanup
        }

        state = GestureState.TOUCH_DOWN
        lastCompletedTapMs = null
        return cleanup
    }

    fun onPointerMove(
        x: Float,
        y: Float,
        nowMs: Long,
        hoverContext: HoverContext = HoverContext.DEFAULT
    ): List<TrackpadAction> {
        if (!x.isFinite() || !y.isFinite()) return emptyList()

        return when (state) {
            GestureState.IDLE -> emptyList()

            GestureState.DELEGATED -> listOf(TrackpadAction.DelegateDirectTouch)

            GestureState.EDGE_SCROLLING -> {
                val dy = y - lastY
                lastX = x
                lastY = y
                lastMoveMs = nowMs
                if (!dy.isFinite() || abs(dy) < MIN_EDGE_SCROLL_PX) {
                    emptyList()
                } else {
                    val vDelta = dy / EDGE_SCROLL_UNIT_PX
                    listOf(TrackpadAction.Scroll(cursorX, cursorY, vDelta))
                }
            }

            GestureState.PENDING_DRAG_HOLD -> {
                val dist = hypot(x - downX, y - downY)
                val microSlop = computeDragMicroSlop()
                if (dist > microSlop) {
                    val resolvedContext = if (hoverContext != HoverContext.DEFAULT) hoverContext else pendingHoverContext
                    activeDragShape = resolveDragShape(resolvedContext)
                    state = GestureState.DRAGGING
                    lastCompletedTapMs = null

                    val actions = mutableListOf<TrackpadAction>(
                        TrackpadAction.DragStart(cursorX, cursorY, dragDownMs, activeDragShape)
                    )
                    val (dx, dy) = physics.computeDelta(x - lastX, y - lastY, nowMs - lastMoveMs)
                    lastX = x
                    lastY = y
                    lastMoveMs = nowMs
                    if (dx != 0f || dy != 0f) {
                        advanceCursor(dx, dy)
                        actions.add(TrackpadAction.DragMove(cursorX, cursorY, dragDownMs, activeDragShape))
                    }
                    actions
                } else {
                    emptyList()
                }
            }

            GestureState.DRAGGING -> {
                val (dx, dy) = physics.computeDelta(x - lastX, y - lastY, nowMs - lastMoveMs)
                lastX = x
                lastY = y
                lastMoveMs = nowMs
                if (dx == 0f && dy == 0f) {
                    emptyList()
                } else {
                    advanceCursor(dx, dy)
                    listOf(TrackpadAction.DragMove(cursorX, cursorY, dragDownMs, activeDragShape))
                }
            }

            GestureState.TOUCH_DOWN -> {
                val dist = hypot(x - downX, y - downY)
                if (dist > tapSlopPx) {
                    state = GestureState.MOVING_CURSOR
                    holdRingVisible = false
                    val (dx, dy) = physics.computeDelta(x - lastX, y - lastY, nowMs - lastMoveMs)
                    lastX = x
                    lastY = y
                    lastMoveMs = nowMs
                    advanceCursor(dx, dy)
                    listOf(
                        TrackpadAction.CancelHold,
                        TrackpadAction.MoveCursor(cursorX, cursorY)
                    )
                } else {
                    emptyList()
                }
            }

            GestureState.MOVING_CURSOR -> {
                val (dx, dy) = physics.computeDelta(x - lastX, y - lastY, nowMs - lastMoveMs)
                lastX = x
                lastY = y
                lastMoveMs = nowMs
                if (dx == 0f && dy == 0f) {
                    emptyList()
                } else {
                    advanceCursor(dx, dy)
                    listOf(TrackpadAction.MoveCursor(cursorX, cursorY))
                }
            }

            GestureState.RIGHT_CLICK_FIRED -> emptyList()
        }
    }

    fun tick(nowMs: Long, hoverContext: HoverContext = HoverContext.DEFAULT): List<TrackpadAction> {
        return when (state) {
            GestureState.TOUCH_DOWN -> {
                val elapsed = (nowMs - downMs).coerceAtLeast(0L)
                when {
                    elapsed < HOLD_RING_DELAY_MS -> emptyList()
                    elapsed < RIGHT_CLICK_HOLD_MS -> {
                        holdRingVisible = true
                        val progress = ((elapsed - HOLD_RING_DELAY_MS).toFloat() /
                            (RIGHT_CLICK_HOLD_MS - HOLD_RING_DELAY_MS).toFloat()).coerceIn(0f, 1f)
                        listOf(TrackpadAction.HoldProgress(progress))
                    }
                    else -> {
                        state = GestureState.RIGHT_CLICK_FIRED
                        holdRingVisible = false
                        lastCompletedTapMs = null
                        listOf(
                            TrackpadAction.HoldProgress(1f),
                            TrackpadAction.CancelHold,
                            TrackpadAction.RightClick(cursorX, cursorY)
                        )
                    }
                }
            }

            GestureState.PENDING_DRAG_HOLD -> {
                val elapsed = (nowMs - downMs).coerceAtLeast(0L)
                if (elapsed >= PENDING_DRAG_HOLD_MS) {
                    val resolvedContext = if (hoverContext != HoverContext.DEFAULT) hoverContext else pendingHoverContext
                    activeDragShape = resolveDragShape(resolvedContext)
                    state = GestureState.DRAGGING
                    lastCompletedTapMs = null
                    listOf(TrackpadAction.DragStart(cursorX, cursorY, dragDownMs, activeDragShape))
                } else {
                    emptyList()
                }
            }

            else -> emptyList()
        }
    }

    fun onPointerUp(x: Float, y: Float, nowMs: Long): List<TrackpadAction> {
        val currentState = state
        state = GestureState.IDLE
        holdRingVisible = false
        physics.resetRemainder()

        return when (currentState) {
            GestureState.DRAGGING -> {
                lastCompletedTapMs = null
                listOf(TrackpadAction.DragEnd(cursorX, cursorY, dragDownMs))
            }

            GestureState.PENDING_DRAG_HOLD -> {
                lastCompletedTapMs = null
                listOf(TrackpadAction.LeftClick(cursorX, cursorY))
            }

            GestureState.TOUCH_DOWN -> {
                lastCompletedTapMs = nowMs
                listOf(
                    TrackpadAction.CancelHold,
                    TrackpadAction.LeftClick(cursorX, cursorY)
                )
            }

            GestureState.RIGHT_CLICK_FIRED,
            GestureState.EDGE_SCROLLING,
            GestureState.MOVING_CURSOR,
            GestureState.DELEGATED,
            GestureState.IDLE -> {
                lastCompletedTapMs = null
                emptyList()
            }
        }
    }

    fun onPointerCancel(): List<TrackpadAction> {
        val currentState = state
        state = GestureState.IDLE
        holdRingVisible = false
        lastCompletedTapMs = null
        physics.resetRemainder()

        return when (currentState) {
            GestureState.DRAGGING -> listOf(TrackpadAction.DragEnd(cursorX, cursorY, dragDownMs))
            GestureState.TOUCH_DOWN -> listOf(TrackpadAction.CancelHold)
            else -> emptyList()
        }
    }

    private fun resolveDragShape(hoverContext: HoverContext): CursorShape {
        return if (hoverContext == HoverContext.TRANSFORM_HANDLE) {
            CursorShape.FREE_TRANSFORM
        } else {
            CursorShape.HAND_GRAB
        }
    }

    private fun computeDragMicroSlop(): Float {
        return if (tapSlopPx <= 0f) 0f else (tapSlopPx * 0.35f).coerceIn(2f, 8f)
    }

    private fun advanceCursor(dx: Float, dy: Float) {
        cursorInitialized = true
        cursorX = clampCursorX(cursorX + dx)
        cursorY = clampCursorY(cursorY + dy)
    }

    private fun clampCursorX(x: Float): Float {
        val maxX = (displayWidth - 1).coerceAtLeast(0).toFloat()
        return if (x.isFinite()) x.coerceIn(0f, maxX) else cursorX
    }

    private fun clampCursorY(y: Float): Float {
        val maxY = (displayHeight - 1).coerceAtLeast(0).toFloat()
        return if (y.isFinite()) y.coerceIn(0f, maxY) else cursorY
    }

    companion object {
        const val RIGHT_CLICK_HOLD_MS = 500L
        const val HOLD_RING_DELAY_MS = 180L
        const val DOUBLE_TAP_DRAG_WINDOW_MS = 250L
        const val PENDING_DRAG_HOLD_MS = 120L

        private const val DEFAULT_DISPLAY_WIDTH = 1080
        private const val DEFAULT_DISPLAY_HEIGHT = 2400
        private const val DEFAULT_EDGE_SCROLL_STRIP_PX = 56f
        private const val DEFAULT_TAP_SLOP_PX = 18f
        private const val MIN_EDGE_SCROLL_PX = 0.01f
        private const val EDGE_SCROLL_UNIT_PX = 28f
    }
}
