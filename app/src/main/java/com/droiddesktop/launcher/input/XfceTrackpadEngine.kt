package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-Kotlin invisible fullscreen trackpad state machine porting CanvaLite's exact
 * multi-touch, double-tap, and tap-and-a-half drag gestures together with DroidDesktop's
 * 500ms stationary right-click hold and invisible right-edge vertical scroll strip.
 *
 * Uses an injectable [nowMs] clock on every transition so gesture timing is 100%
 * deterministically unit-testable with zero Android framework dependencies.
 */
class XfceTrackpadEngine(
    private val physics: XfcePointerPhysics = XfcePointerPhysics()
) {
    private enum class GestureState {
        IDLE,
        DELEGATED,
        EDGE_SCROLLING,
        SINGLE_TOUCH_DOWN,
        MOVING_CURSOR,
        DRAGGING,
        MULTI_TOUCH,
        RIGHT_CLICK_FIRED
    }

    var cursorX: Float = 0f
        private set

    var cursorY: Float = 0f
        private set

    val isDragging: Boolean
        get() = state == GestureState.DRAGGING

    val isEdgeScrolling: Boolean
        get() = state == GestureState.EDGE_SCROLLING

    val isTwoFingerScrolling: Boolean
        get() = state == GestureState.MULTI_TOUCH && twoFingerScrollActive

    /** True when the most recent [TrackpadAction.RightClick] originated from the 500ms hold timer. */
    var lastRightClickWasHold: Boolean = false
        private set

    /**
     * True whenever the caller should drive [tick] to advance the 500ms hold timer,
     * the 125ms pending single-tap window, or the 135ms tap-and-a-half hold engage timer.
     */
    val needsTick: Boolean
        get() = holdActive || waitingSecondTapForDoubleClick || tapAndHalfArmed

    private var state: GestureState = GestureState.IDLE
    private var displayWidth: Int = DEFAULT_DISPLAY_WIDTH
    private var displayHeight: Int = DEFAULT_DISPLAY_HEIGHT
    private var cursorInitialized: Boolean = false
    private var floatingKeyboardBounds: PixelRect? = null
    private var edgeScrollStripPx: Float = DEFAULT_EDGE_SCROLL_STRIP_PX
    private var edgeScrollRightEdgePx: Float? = null

    private var density: Float = DEFAULT_DENSITY
    private var touchSlopPx: Float = DEFAULT_TOUCH_SLOP_PX
    private var tapSlop: Float = maxOf(DEFAULT_TOUCH_SLOP_PX * 1.6f, 13f * DEFAULT_DENSITY)
    private var quickTapSlop: Float = maxOf(DEFAULT_TOUCH_SLOP_PX * 2.0f, 18f * DEFAULT_DENSITY)
    private var moveSlop: Float = DEFAULT_TOUCH_SLOP_PX * 0.7f
    private var tapAndHalfDragSlop: Float = DEFAULT_TOUCH_SLOP_PX * 0.45f
    private var scrollScale: Float = 1f / (12f * DEFAULT_DENSITY)
    private var twoFingerScrollSlop: Float = DEFAULT_TOUCH_SLOP_PX * TWO_FINGER_SCROLL_SLOP_FACTOR

    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var maxDistFromDown: Float = 0f
    private var downMs: Long = 0L
    private var lastMoveMs: Long = 0L
    private var dragDownMs: Long = 0L

    private var moved: Boolean = false
    private var tapExceededSlop: Boolean = false
    private var maxPointers: Int = 1
    private var activePointerCount: Int = 0

    private var twoFingerScrollActive: Boolean = false
    private var twoFingerAccumX: Float = 0f
    private var twoFingerAccumY: Float = 0f
    private var twoFingerStepX: Float = 0f
    private var twoFingerStepY: Float = 0f

    private var pendingSingleTapAtMs: Long? = null
    private var waitingSecondTapForDoubleClick: Boolean = false
    private var tapAndHalfArmed: Boolean = false
    private var tapAndHalfDragOnly: Boolean = false

    private var holdActive: Boolean = false
    private var holdRingVisible: Boolean = false
    private var rightClickFired: Boolean = false
    private var multiTapFired: Boolean = false

    private var pendingHoverContext: HoverContext = HoverContext.DEFAULT
    private var activeDragShape: CursorShape = CursorShape.HAND_GRAB

    fun setDensityAndTouchSlop(density: Float, touchSlopPx: Float) {
        val d = if (density.isFinite()) density.coerceAtLeast(0.5f) else 1f
        val slop = if (touchSlopPx.isFinite()) touchSlopPx.coerceAtLeast(0f) else 0f
        this.density = d
        this.touchSlopPx = slop
        tapSlop = maxOf(slop * 1.6f, 13f * d)
        quickTapSlop = maxOf(slop * 2.0f, 18f * d)
        moveSlop = slop * 0.7f
        tapAndHalfDragSlop = slop * 0.45f
        scrollScale = 1f / (12f * d)
        twoFingerScrollSlop = slop * TWO_FINGER_SCROLL_SLOP_FACTOR
    }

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

    fun setEdgeScrollRightEdgePx(x: Float?) {
        edgeScrollRightEdgePx = x?.takeIf { it.isFinite() && it >= 0f }
    }

    fun setTapSlopPx(px: Float) {
        val safePx = if (px.isFinite()) px.coerceAtLeast(0f) else 0f
        tapSlop = safePx
        quickTapSlop = maxOf(safePx, safePx * (1.85f / 1.45f))
        moveSlop = if (safePx <= 0f) 0f else safePx * 0.7f
        tapAndHalfDragSlop = if (safePx <= 0f) 0f else (safePx * 0.31f).coerceIn(2f, 10f)
        twoFingerScrollSlop = if (safePx <= 0f) 0f else safePx * 0.5f
    }

    fun setSensitivity(v: Float) {
        physics.sensitivity = v
    }

    fun setAcceleration(v: Float) {
        physics.setAcceleration(v)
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

        val preservedPendingTap = pendingSingleTapAtMs
        val preservedWaitingDouble = waitingSecondTapForDoubleClick
        val cleanup = if (state != GestureState.IDLE) {
            onPointerCancel()
        } else {
            emptyList()
        }

        physics.resetRemainder()
        downX = x
        downY = y
        lastX = x
        lastY = y
        maxDistFromDown = 0f
        downMs = nowMs
        lastMoveMs = nowMs
        moved = false
        tapExceededSlop = false
        maxPointers = 1
        activePointerCount = 1
        twoFingerScrollActive = false
        twoFingerAccumX = 0f
        twoFingerAccumY = 0f
        twoFingerStepX = 0f
        twoFingerStepY = 0f
        holdActive = false
        holdRingVisible = false
        rightClickFired = false
        multiTapFired = false
        lastRightClickWasHold = false
        pendingHoverContext = hoverContext

        val kbdBounds = floatingKeyboardBounds
        if (kbdBounds != null && kbdBounds.contains(x, y)) {
            clearTapTimers()
            state = GestureState.DELEGATED
            return cleanup + TrackpadAction.DelegateDirectTouch
        }

        val rightEdge = edgeScrollRightEdgePx ?: displayWidth.toFloat()
        if (edgeScrollStripPx > 0f && x >= rightEdge - edgeScrollStripPx) {
            clearTapTimers()
            state = GestureState.EDGE_SCROLLING
            return cleanup
        }

        // Only consider preserved single-tap window when previous state was IDLE.
        val previousTapMs = if (cleanup.isEmpty()) preservedPendingTap else null
        val wasWaitingDouble = if (cleanup.isEmpty()) preservedWaitingDouble else false
        if (previousTapMs != null && (nowMs - previousTapMs) in 0L until TAP_AND_HALF_ARM_WINDOW_MS) {
            val sinceLastTap = nowMs - previousTapMs
            waitingSecondTapForDoubleClick = false
            pendingSingleTapAtMs = null
            tapAndHalfArmed = true
            tapAndHalfDragOnly = !(wasWaitingDouble && sinceLastTap <= SINGLE_TAP_DOUBLE_WINDOW_MS)
            dragDownMs = nowMs
            activeDragShape = resolveDragShape(hoverContext)
            state = GestureState.SINGLE_TOUCH_DOWN
            return cleanup
        }

        clearTapTimers()
        state = GestureState.SINGLE_TOUCH_DOWN
        holdActive = true
        return cleanup
    }

    fun onSecondaryPointerDown(nowMs: Long): List<TrackpadAction> {
        if (state == GestureState.DELEGATED || rightClickFired || multiTapFired) {
            activePointerCount = maxOf(activePointerCount, 2)
            return emptyList()
        }

        val actions = mutableListOf<TrackpadAction>()
        if (state == GestureState.IDLE) {
            downMs = nowMs
            moved = false
            tapExceededSlop = false
        }
        if (holdRingVisible) {
            actions.add(TrackpadAction.CancelHold)
        }
        if (state == GestureState.DRAGGING) {
            actions.add(TrackpadAction.DragEnd(cursorX, cursorY, dragDownMs))
        }

        holdActive = false
        holdRingVisible = false
        clearTapTimers()
        physics.resetRemainder()
        maxPointers = maxOf(maxPointers, 2)
        activePointerCount = maxOf(activePointerCount, 2)
        twoFingerScrollActive = false
        twoFingerAccumX = 0f
        twoFingerAccumY = 0f
        twoFingerStepX = 0f
        twoFingerStepY = 0f
        state = GestureState.MULTI_TOUCH
        return actions
    }

    fun onThirdPointerDown(nowMs: Long): List<TrackpadAction> {
        if (state == GestureState.DELEGATED || rightClickFired || multiTapFired) {
            activePointerCount = maxOf(activePointerCount, 3)
            return emptyList()
        }

        val actions = mutableListOf<TrackpadAction>()
        if (state == GestureState.IDLE) {
            downMs = nowMs
            moved = false
            tapExceededSlop = false
        }
        if (holdRingVisible) {
            actions.add(TrackpadAction.CancelHold)
        }
        if (state == GestureState.DRAGGING) {
            actions.add(TrackpadAction.DragEnd(cursorX, cursorY, dragDownMs))
        }

        holdActive = false
        holdRingVisible = false
        clearTapTimers()
        physics.resetRemainder()
        maxPointers = maxOf(maxPointers, 3)
        activePointerCount = maxOf(activePointerCount, 3)
        twoFingerScrollActive = false
        state = GestureState.MULTI_TOUCH
        return actions
    }

    fun onTwoFingerMove(dx: Float, dy: Float): List<TrackpadAction> {
        if (!dx.isFinite() || !dy.isFinite()) return emptyList()
        if (state != GestureState.MULTI_TOUCH || activePointerCount != 2 || rightClickFired || multiTapFired) {
            return emptyList()
        }

        if (!twoFingerScrollActive) {
            twoFingerAccumX += dx
            twoFingerAccumY += dy
            val accumDist = hypot(twoFingerAccumX.toDouble(), twoFingerAccumY.toDouble()).toFloat()
            if (accumDist > twoFingerScrollSlop) {
                moved = true
                tapExceededSlop = true
                twoFingerScrollActive = true
                val hDelta = twoFingerAccumX * scrollScale
                val vDelta = twoFingerAccumY * scrollScale
                twoFingerAccumX = 0f
                twoFingerAccumY = 0f
                if (abs(vDelta) > 0f || abs(hDelta) > 0f) {
                    return listOf(TrackpadAction.Scroll(cursorX, cursorY, vDelta = vDelta, hDelta = hDelta))
                }
            }
            return emptyList()
        }

        twoFingerStepX += dx
        twoFingerStepY += dy
        val stepDist = hypot(twoFingerStepX.toDouble(), twoFingerStepY.toDouble()).toFloat()
        if (stepDist > MIN_TWO_FINGER_SCROLL_STEP_PX) {
            val hDelta = twoFingerStepX * scrollScale
            val vDelta = twoFingerStepY * scrollScale
            twoFingerStepX = 0f
            twoFingerStepY = 0f
            if (abs(vDelta) > 0f || abs(hDelta) > 0f) {
                return listOf(TrackpadAction.Scroll(cursorX, cursorY, vDelta = vDelta, hDelta = hDelta))
            }
        }
        return emptyList()
    }

    fun onSecondaryPointerUp(nowMs: Long): List<TrackpadAction> {
        activePointerCount = (activePointerCount - 1).coerceAtLeast(1)
        twoFingerScrollActive = false
        val elapsed = (nowMs - downMs).coerceAtLeast(0L)
        if (state == GestureState.MULTI_TOUCH &&
            maxPointers == 2 &&
            !multiTapFired &&
            !rightClickFired &&
            !moved &&
            !tapExceededSlop &&
            elapsed <= MULTI_TAP_MAX_DURATION_MS
        ) {
            multiTapFired = true
            lastRightClickWasHold = false
            return listOf(TrackpadAction.RightClick(cursorX, cursorY))
        }
        return emptyList()
    }

    fun onThirdPointerUp(nowMs: Long): List<TrackpadAction> {
        activePointerCount = (activePointerCount - 1).coerceAtLeast(2)
        val elapsed = (nowMs - downMs).coerceAtLeast(0L)
        if (state == GestureState.MULTI_TOUCH &&
            maxPointers >= 3 &&
            !multiTapFired &&
            !rightClickFired &&
            !moved &&
            !tapExceededSlop &&
            elapsed <= MULTI_TAP_MAX_DURATION_MS
        ) {
            multiTapFired = true
            return listOf(TrackpadAction.ThreeFingerTap)
        }
        return emptyList()
    }

    fun onPointerMove(
        x: Float,
        y: Float,
        nowMs: Long,
        hoverContext: HoverContext = HoverContext.DEFAULT
    ): List<TrackpadAction> {
        if (!x.isFinite() || !y.isFinite()) return emptyList()

        return when (state) {
            GestureState.IDLE,
            GestureState.MULTI_TOUCH,
            GestureState.RIGHT_CLICK_FIRED -> emptyList()

            GestureState.DELEGATED -> listOf(TrackpadAction.DelegateDirectTouch)

            GestureState.EDGE_SCROLLING -> {
                val dy = y - lastY
                lastX = x
                lastY = y
                lastMoveMs = nowMs
                if (!dy.isFinite() || abs(dy) < MIN_EDGE_SCROLL_PX) {
                    emptyList()
                } else {
                    listOf(TrackpadAction.Scroll(cursorX, cursorY, vDelta = dy * scrollScale, hDelta = 0f))
                }
            }

            GestureState.SINGLE_TOUCH_DOWN -> {
                val rawDx = x - lastX
                val rawDy = y - lastY
                val dtMs = nowMs - lastMoveMs
                lastX = x
                lastY = y
                lastMoveMs = nowMs

                val distFromDown = hypot((x - downX).toDouble(), (y - downY).toDouble()).toFloat()
                if (distFromDown > maxDistFromDown) {
                    maxDistFromDown = distFromDown
                }
                if (!tapExceededSlop && distFromDown > tapSlop) {
                    tapExceededSlop = true
                }

                if (tapAndHalfArmed) {
                    if (distFromDown > 0f && distFromDown >= tapAndHalfDragSlop) {
                        val resolvedContext =
                            if (hoverContext != HoverContext.DEFAULT) hoverContext else pendingHoverContext
                        activeDragShape = resolveDragShape(resolvedContext)
                        tapAndHalfArmed = false
                        tapAndHalfDragOnly = false
                        holdActive = false
                        holdRingVisible = false
                        moved = true
                        state = GestureState.DRAGGING

                        val actions = mutableListOf<TrackpadAction>(
                            TrackpadAction.DragStart(cursorX, cursorY, dragDownMs, activeDragShape)
                        )
                        val (dx, dy) = physics.computeDelta(rawDx, rawDy, dtMs)
                        if (dx != 0f || dy != 0f) {
                            advanceCursor(dx, dy)
                            actions.add(TrackpadAction.DragMove(cursorX, cursorY, dragDownMs, activeDragShape))
                        }
                        actions
                    } else {
                        emptyList()
                    }
                } else if (distFromDown > moveSlop) {
                    moved = true
                    holdActive = false
                    holdRingVisible = false
                    state = GestureState.MOVING_CURSOR
                    val (dx, dy) = physics.computeDelta(rawDx, rawDy, dtMs)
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
                val rawDx = x - lastX
                val rawDy = y - lastY
                val dtMs = nowMs - lastMoveMs
                lastX = x
                lastY = y
                lastMoveMs = nowMs

                val distFromDown = hypot((x - downX).toDouble(), (y - downY).toDouble()).toFloat()
                if (distFromDown > maxDistFromDown) {
                    maxDistFromDown = distFromDown
                }
                if (!tapExceededSlop && distFromDown > tapSlop) {
                    tapExceededSlop = true
                }

                val (dx, dy) = physics.computeDelta(rawDx, rawDy, dtMs)
                if (dx == 0f && dy == 0f) {
                    emptyList()
                } else {
                    advanceCursor(dx, dy)
                    listOf(TrackpadAction.MoveCursor(cursorX, cursorY))
                }
            }

            GestureState.DRAGGING -> {
                val rawDx = x - lastX
                val rawDy = y - lastY
                val dtMs = nowMs - lastMoveMs
                lastX = x
                lastY = y
                lastMoveMs = nowMs

                val (dx, dy) = physics.computeDelta(rawDx, rawDy, dtMs)
                if (dx == 0f && dy == 0f) {
                    emptyList()
                } else {
                    advanceCursor(dx, dy)
                    listOf(TrackpadAction.DragMove(cursorX, cursorY, dragDownMs, activeDragShape))
                }
            }
        }
    }

    fun tick(nowMs: Long, hoverContext: HoverContext = HoverContext.DEFAULT): List<TrackpadAction> {
        val pendingAt = pendingSingleTapAtMs
        if (waitingSecondTapForDoubleClick && pendingAt != null) {
            if (nowMs - pendingAt >= SINGLE_TAP_DOUBLE_WINDOW_MS) {
                waitingSecondTapForDoubleClick = false
                lastRightClickWasHold = false
                return listOf(TrackpadAction.LeftClick(cursorX, cursorY))
            }
            return emptyList()
        }

        if (tapAndHalfArmed && state == GestureState.SINGLE_TOUCH_DOWN && !rightClickFired && maxPointers == 1) {
            val elapsed = (nowMs - downMs).coerceAtLeast(0L)
            if (elapsed >= TAP_AND_HALF_HOLD_ENGAGE_MS) {
                val resolvedContext =
                    if (hoverContext != HoverContext.DEFAULT) hoverContext else pendingHoverContext
                activeDragShape = resolveDragShape(resolvedContext)
                tapAndHalfArmed = false
                tapAndHalfDragOnly = false
                holdActive = false
                holdRingVisible = false
                state = GestureState.DRAGGING
                return listOf(TrackpadAction.DragStart(cursorX, cursorY, dragDownMs, activeDragShape))
            }
            return emptyList()
        }

        if (holdActive && state == GestureState.SINGLE_TOUCH_DOWN && !moved && !tapAndHalfArmed && maxPointers == 1) {
            val elapsed = (nowMs - downMs).coerceAtLeast(0L)
            return when {
                elapsed < HOLD_VISUAL_DELAY_MS -> emptyList()
                elapsed < HOLD_RIGHT_CLICK_MS -> {
                    holdRingVisible = true
                    val progress = ((elapsed - HOLD_VISUAL_DELAY_MS).toFloat() /
                        (HOLD_RIGHT_CLICK_MS - HOLD_VISUAL_DELAY_MS).toFloat()).coerceIn(0f, 1f)
                    listOf(TrackpadAction.HoldProgress(progress))
                }
                else -> {
                    holdActive = false
                    holdRingVisible = false
                    rightClickFired = true
                    lastRightClickWasHold = true
                    clearTapTimers()
                    state = GestureState.RIGHT_CLICK_FIRED
                    listOf(
                        TrackpadAction.HoldProgress(1f),
                        TrackpadAction.CancelHold,
                        TrackpadAction.RightClick(cursorX, cursorY)
                    )
                }
            }
        }

        return emptyList()
    }

    fun onPointerUp(x: Float, y: Float, nowMs: Long): List<TrackpadAction> {
        val currentState = state
        val wasHoldRingVisible = holdRingVisible
        val wasRightClickFired = rightClickFired
        val wasMultiTapFired = multiTapFired
        val wasTapAndHalfArmed = tapAndHalfArmed
        val wasTapAndHalfDragOnly = tapAndHalfDragOnly
        val gestureMaxPointers = maxPointers

        state = GestureState.IDLE
        holdActive = false
        holdRingVisible = false
        rightClickFired = false
        multiTapFired = false
        twoFingerScrollActive = false
        activePointerCount = 0
        tapAndHalfArmed = false
        tapAndHalfDragOnly = false
        physics.resetRemainder()

        val cancelPrefix = if (wasHoldRingVisible) listOf(TrackpadAction.CancelHold) else emptyList()

        if (wasRightClickFired) {
            clearTapTimers()
            return cancelPrefix
        }

        return when (currentState) {
            GestureState.DRAGGING -> {
                clearTapTimers()
                listOf(TrackpadAction.DragEnd(cursorX, cursorY, dragDownMs))
            }

            GestureState.MULTI_TOUCH -> {
                clearTapTimers()
                val elapsed = (nowMs - downMs).coerceAtLeast(0L)
                if (!wasMultiTapFired && !moved && !tapExceededSlop && elapsed <= MULTI_TAP_MAX_DURATION_MS) {
                    when {
                        gestureMaxPointers >= 3 -> listOf(TrackpadAction.ThreeFingerTap)
                        gestureMaxPointers == 2 -> {
                            lastRightClickWasHold = false
                            listOf(TrackpadAction.RightClick(cursorX, cursorY))
                        }
                        else -> emptyList()
                    }
                } else {
                    emptyList()
                }
            }

            GestureState.SINGLE_TOUCH_DOWN,
            GestureState.MOVING_CURSOR -> {
                val elapsed = (nowMs - downMs).coerceAtLeast(0L)
                val upDist = if (x.isFinite() && y.isFinite()) {
                    hypot((x - downX).toDouble(), (y - downY).toDouble()).toFloat()
                } else {
                    0f
                }
                val finalMaxDist = maxOf(maxDistFromDown, upDist)
                val isNormalTap = elapsed <= SINGLE_TAP_MAX_DURATION_MS && finalMaxDist <= tapSlop
                val isQuickTap = elapsed <= QUICK_TAP_MAX_DURATION_MS && finalMaxDist <= quickTapSlop

                if (isNormalTap || isQuickTap) {
                    if (wasTapAndHalfArmed) {
                        clearTapTimers()
                        if (wasTapAndHalfDragOnly) {
                            cancelPrefix + TrackpadAction.LeftClick(cursorX, cursorY)
                        } else {
                            cancelPrefix + TrackpadAction.DoubleClick(cursorX, cursorY)
                        }
                    } else if (pendingHoverContext == HoverContext.CLICKABLE) {
                        pendingSingleTapAtMs = nowMs
                        waitingSecondTapForDoubleClick = false
                        cancelPrefix + TrackpadAction.LeftClick(cursorX, cursorY)
                    } else {
                        pendingSingleTapAtMs = nowMs
                        waitingSecondTapForDoubleClick = true
                        cancelPrefix
                    }
                } else {
                    clearTapTimers()
                    cancelPrefix
                }
            }

            GestureState.RIGHT_CLICK_FIRED,
            GestureState.EDGE_SCROLLING,
            GestureState.DELEGATED,
            GestureState.IDLE -> {
                clearTapTimers()
                cancelPrefix
            }
        }
    }

    fun onPointerCancel(): List<TrackpadAction> {
        val currentState = state
        val wasHoldRingVisible = holdRingVisible

        state = GestureState.IDLE
        holdActive = false
        holdRingVisible = false
        rightClickFired = false
        multiTapFired = false
        twoFingerScrollActive = false
        activePointerCount = 0
        clearTapTimers()
        physics.resetRemainder()

        return when {
            currentState == GestureState.DRAGGING -> listOf(TrackpadAction.DragEnd(cursorX, cursorY, dragDownMs))
            currentState == GestureState.SINGLE_TOUCH_DOWN || wasHoldRingVisible -> listOf(TrackpadAction.CancelHold)
            else -> emptyList()
        }
    }

    private fun clearTapTimers() {
        waitingSecondTapForDoubleClick = false
        tapAndHalfArmed = false
        tapAndHalfDragOnly = false
        pendingSingleTapAtMs = null
    }

    private fun resolveDragShape(hoverContext: HoverContext): CursorShape = when (hoverContext) {
        HoverContext.TRANSFORM_HANDLE -> CursorShape.FREE_TRANSFORM
        HoverContext.RESIZE_EW -> CursorShape.RESIZE_EW
        HoverContext.RESIZE_NS -> CursorShape.RESIZE_NS
        HoverContext.RESIZE_NWSE -> CursorShape.RESIZE_NWSE
        HoverContext.RESIZE_NESW -> CursorShape.RESIZE_NESW
        else -> CursorShape.HAND_GRAB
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
        const val SINGLE_TAP_DOUBLE_WINDOW_MS = 125L
        const val TAP_AND_HALF_ARM_WINDOW_MS = 440L
        const val SINGLE_TAP_MAX_DURATION_MS = 380L
        const val MULTI_TAP_MAX_DURATION_MS = 300L
        const val QUICK_TAP_MAX_DURATION_MS = 160L
        const val TAP_AND_HALF_HOLD_ENGAGE_MS = 135L
        const val HOLD_VISUAL_DELAY_MS = 180L
        const val HOLD_RIGHT_CLICK_MS = 500L

        private const val DEFAULT_DISPLAY_WIDTH = 1080
        private const val DEFAULT_DISPLAY_HEIGHT = 2400
        private const val DEFAULT_DENSITY = 2.75f
        private const val DEFAULT_EDGE_SCROLL_STRIP_PX = 88f
        private const val DEFAULT_TOUCH_SLOP_PX = 22f
        private const val MIN_EDGE_SCROLL_PX = 0.01f
        private const val MIN_TWO_FINGER_SCROLL_STEP_PX = 1.5f
        private const val TWO_FINGER_SCROLL_SLOP_FACTOR = 0.75f
    }
}
