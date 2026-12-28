package com.canvalite.desktop.mouse

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Termux:X11-inspired invisible fullscreen pointer layer.
 * - TOUCH mode: cancels any hold timer and returns false immediately so native touches go straight to WebView.
 * - OTG mode: cancels any hold timer and returns false immediately so physical USB/Bluetooth OTG mouse & touch events go straight to WebView.
 * - TRACKPAD (X11 Pad) mode: entire screen acts as a precision trackpad:
 *   1-finger slide = move cursor; tap = left click; double-tap = double click;
 *   tap-and-a-half drag = desktop mouse select-drag;
 *   stationary 1-finger hold (~950ms) = right click with visual charge ring;
 *   2-finger tap = right click; 2-finger slide = 2D scroll; 2-finger pinch = canvas zoom;
 *   3-finger tap = toggle shortcut bar.
 */
class FullCursorTouchLayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val SINGLE_TAP_DOUBLE_WINDOW_MS = 145L
        private const val TAP_AND_HALF_ARM_WINDOW_MS = 440L
        private const val SINGLE_TAP_MAX_DURATION_MS = 380L
        private const val MULTI_TAP_MAX_DURATION_MS = 300L
        private const val TAP_AND_HALF_HOLD_ENGAGE_MS = 135L
        private const val HOLD_VISUAL_DELAY_MS = 220L
        private const val HOLD_RIGHT_CLICK_MS = 950L
    }

    var mouseController: VirtualMouseController? = null
    var onThreeFingerTap: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val tapSlop = maxOf(touchSlop * 1.45f, 11f * dp)
    private val quickTapSlop = maxOf(touchSlop * 1.85f, 16f * dp)
    private val moveSlop = touchSlop * 0.7f
    private val tapAndHalfDragSlop = touchSlop * 0.45f
    private val handler = Handler(Looper.getMainLooper())

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var maxDistFromDown = 0f
    private var moved = false
    private var tapExceededSlop = false
    private var maxPointers = 1
    private var downTime = 0L

    private var twoFingerDownX = 0f
    private var twoFingerDownY = 0f
    private var twoFingerLastX = 0f
    private var twoFingerLastY = 0f
    private var twoFingerInitDist = 0f

    private var pendingSingleTapAt = 0L
    private var gestureDragActive = false
    private var waitingSecondTapForDoubleClick = false
    private var tapAndHalfArmed = false
    private var tapAndHalfDragOnly = false
    private var holdActive = false
    private var rightClickTriggered = false

    private val singleTapTimeoutRunnable = Runnable {
        if (waitingSecondTapForDoubleClick) {
            waitingSecondTapForDoubleClick = false
            val ctrl = mouseController
            if (ctrl != null && ctrl.inputMode == InputMode.TRACKPAD) {
                ctrl.leftClick()
            }
        }
    }

    private val tapAndHalfEngageRunnable = Runnable {
        val ctrl = mouseController ?: return@Runnable
        if (tapAndHalfArmed && !gestureDragActive && !rightClickTriggered &&
            maxPointers == 1 && !ctrl.dragLocked && ctrl.inputMode == InputMode.TRACKPAD
        ) {
            tapAndHalfArmed = false
            tapAndHalfDragOnly = false
            cancelRightClickHold()
            gestureDragActive = true
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            ctrl.startDragLock()
        }
    }

    private val holdStartRunnable = Runnable {
        val ctrl = mouseController ?: return@Runnable
        if (holdActive && !moved && !tapAndHalfArmed && !gestureDragActive &&
            maxPointers == 1 && !ctrl.dragLocked && ctrl.inputMode == InputMode.TRACKPAD
        ) {
            postOnAnimation(holdTickRunnable)
        }
    }

    private val holdTickRunnable: Runnable = object : Runnable {
        override fun run() {
            val ctrl = mouseController ?: run {
                cancelRightClickHold()
                return
            }
            if (!holdActive || moved || tapAndHalfArmed || gestureDragActive ||
                maxPointers != 1 || ctrl.dragLocked || ctrl.inputMode != InputMode.TRACKPAD
            ) {
                cancelRightClickHold()
                return
            }
            val elapsed = SystemClock.uptimeMillis() - downTime
            if (elapsed >= HOLD_RIGHT_CLICK_MS) {
                holdActive = false
                rightClickTriggered = true
                tapAndHalfArmed = false
                tapAndHalfDragOnly = false
                waitingSecondTapForDoubleClick = false
                pendingSingleTapAt = 0L
                handler.removeCallbacks(singleTapTimeoutRunnable)
                handler.removeCallbacks(tapAndHalfEngageRunnable)
                ctrl.setHoldProgress(0f)
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                ctrl.rightClick()
                return
            }
            if (elapsed >= HOLD_VISUAL_DELAY_MS) {
                val progress = ((elapsed - HOLD_VISUAL_DELAY_MS).toFloat() /
                    (HOLD_RIGHT_CLICK_MS - HOLD_VISUAL_DELAY_MS).toFloat()).coerceIn(0f, 1f)
                ctrl.setHoldProgress(progress)
            }
            postOnAnimation(this)
        }
    }

    private fun cancelRightClickHold() {
        holdActive = false
        handler.removeCallbacks(holdStartRunnable)
        removeCallbacks(holdTickRunnable)
        mouseController?.setHoldProgress(0f)
    }

    override fun onDetachedFromWindow() {
        cancelRightClickHold()
        handler.removeCallbacks(singleTapTimeoutRunnable)
        handler.removeCallbacks(tapAndHalfEngageRunnable)
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val controller = mouseController ?: return false
        val mode = controller.inputMode
        if (mode == InputMode.TOUCH || mode == InputMode.OTG) {
            cancelRightClickHold()
            handler.removeCallbacks(singleTapTimeoutRunnable)
            handler.removeCallbacks(tapAndHalfEngageRunnable)
            waitingSecondTapForDoubleClick = false
            tapAndHalfArmed = false
            tapAndHalfDragOnly = false
            pendingSingleTapAt = 0L
            rightClickTriggered = false
            if (gestureDragActive) {
                gestureDragActive = false
                controller.releaseDragLock()
            }
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                cancelRightClickHold()
                handler.removeCallbacks(tapAndHalfEngageRunnable)
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                maxDistFromDown = 0f
                moved = false
                tapExceededSlop = false
                maxPointers = 1
                gestureDragActive = false
                rightClickTriggered = false
                downTime = SystemClock.uptimeMillis()

                val sinceLastTap = downTime - pendingSingleTapAt
                if (pendingSingleTapAt > 0L && sinceLastTap < TAP_AND_HALF_ARM_WINDOW_MS && !controller.dragLocked) {
                    val wasWaitingDouble = waitingSecondTapForDoubleClick
                    handler.removeCallbacks(singleTapTimeoutRunnable)
                    waitingSecondTapForDoubleClick = false
                    pendingSingleTapAt = 0L
                    // Tap-and-a-half ready: slide or >=135ms hold engages Select-Drag; quick lift fires double-click.
                    tapAndHalfArmed = true
                    tapAndHalfDragOnly = !wasWaitingDouble
                    handler.postDelayed(tapAndHalfEngageRunnable, TAP_AND_HALF_HOLD_ENGAGE_MS)
                } else {
                    tapAndHalfArmed = false
                    tapAndHalfDragOnly = false
                }

                if (!controller.dragLocked && !tapAndHalfArmed) {
                    holdActive = true
                    handler.postDelayed(holdStartRunnable, HOLD_VISUAL_DELAY_MS)
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelRightClickHold()
                handler.removeCallbacks(tapAndHalfEngageRunnable)
                tapAndHalfArmed = false
                tapAndHalfDragOnly = false
                waitingSecondTapForDoubleClick = false
                pendingSingleTapAt = 0L
                handler.removeCallbacks(singleTapTimeoutRunnable)
                maxPointers = maxOf(maxPointers, event.pointerCount)
                if (event.pointerCount >= 2) {
                    val cx = (event.getX(0) + event.getX(1)) / 2f
                    val cy = (event.getY(0) + event.getY(1)) / 2f
                    twoFingerDownX = cx
                    twoFingerDownY = cy
                    twoFingerLastX = cx
                    twoFingerLastY = cy
                    twoFingerInitDist = hypot(
                        (event.getX(0) - event.getX(1)).toDouble(),
                        (event.getY(0) - event.getY(1)).toDouble()
                    ).toFloat()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    cancelRightClickHold()
                    handler.removeCallbacks(tapAndHalfEngageRunnable)
                    maxPointers = maxOf(maxPointers, event.pointerCount)
                    if (event.pointerCount >= 3) {
                        val cx3 = (event.getX(0) + event.getX(1)) / 2f
                        val cy3 = (event.getY(0) + event.getY(1)) / 2f
                        if (!moved && hypot((cx3 - twoFingerDownX).toDouble(), (cy3 - twoFingerDownY).toDouble()) > touchSlop) {
                            moved = true
                            tapExceededSlop = true
                        }
                        return true
                    }

                    val cx = (event.getX(0) + event.getX(1)) / 2f
                    val cy = (event.getY(0) + event.getY(1)) / 2f
                    val dist = hypot(
                        (event.getX(0) - event.getX(1)).toDouble(),
                        (event.getY(0) - event.getY(1)).toDouble()
                    ).toFloat()

                    val distDelta = dist - twoFingerInitDist
                    if (kotlin.math.abs(distDelta) > 16f * dp && twoFingerInitDist > 10f) {
                        moved = true
                        tapExceededSlop = true
                        controller.zoomCanvas((distDelta / (28f * dp)).coerceIn(-1.5f, 1.5f))
                        twoFingerInitDist = dist
                        twoFingerLastX = cx
                        twoFingerLastY = cy
                    } else if (!moved) {
                        if (hypot((cx - twoFingerDownX).toDouble(), (cy - twoFingerDownY).toDouble()) > touchSlop * 0.75f) {
                            moved = true
                            tapExceededSlop = true
                            val dx = cx - twoFingerLastX
                            val dy = cy - twoFingerLastY
                            val scrollScale = 1f / (12f * dp)
                            controller.scroll(-dx * scrollScale, dy * scrollScale)
                            twoFingerLastX = cx
                            twoFingerLastY = cy
                        }
                    } else {
                        val dx = cx - twoFingerLastX
                        val dy = cy - twoFingerLastY
                        if (hypot(dx.toDouble(), dy.toDouble()) > 1.5f) {
                            val scrollScale = 1f / (12f * dp)
                            controller.scroll(-dx * scrollScale, dy * scrollScale)
                            twoFingerLastX = cx
                            twoFingerLastY = cy
                        }
                    }
                    return true
                }

                if (maxPointers == 1) {
                    if (rightClickTriggered) {
                        return true
                    }
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y

                    val distFromDown = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()).toFloat()
                    if (distFromDown > maxDistFromDown) {
                        maxDistFromDown = distFromDown
                    }
                    if (!tapExceededSlop && distFromDown > tapSlop) {
                        tapExceededSlop = true
                    }

                    val activeMoveSlop = if (tapAndHalfArmed || controller.dragLocked) tapAndHalfDragSlop else moveSlop
                    if (!moved && distFromDown > activeMoveSlop) {
                        moved = true
                        cancelRightClickHold()
                        // Tap-and-a-half drag: user tapped once, then touched & immediately started sliding -> start select-drag!
                        if (tapAndHalfArmed && !controller.dragLocked) {
                            handler.removeCallbacks(tapAndHalfEngageRunnable)
                            tapAndHalfArmed = false
                            tapAndHalfDragOnly = false
                            gestureDragActive = true
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            controller.startDragLock()
                        }
                    }

                    if (moved || gestureDragActive) {
                        controller.moveBy(dx, dy)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                cancelRightClickHold()
                handler.removeCallbacks(tapAndHalfEngageRunnable)
                val now = SystemClock.uptimeMillis()

                if (rightClickTriggered) {
                    rightClickTriggered = false
                    tapAndHalfArmed = false
                    tapAndHalfDragOnly = false
                    waitingSecondTapForDoubleClick = false
                    pendingSingleTapAt = 0L
                    return true
                }

                if (gestureDragActive) {
                    gestureDragActive = false
                    tapAndHalfArmed = false
                    tapAndHalfDragOnly = false
                    pendingSingleTapAt = 0L
                    controller.releaseDragLock()
                    return true
                }

                val elapsed = now - downTime
                val tapMaxDuration = if (maxPointers >= 2) MULTI_TAP_MAX_DURATION_MS else SINGLE_TAP_MAX_DURATION_MS
                val finalMaxDist = if (maxPointers == 1) {
                    val upDist = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()).toFloat()
                    maxOf(maxDistFromDown, upDist)
                } else {
                    maxDistFromDown
                }
                val activeTapSlop = if (elapsed < 220L) quickTapSlop else tapSlop
                val withinTapSlop = if (maxPointers >= 2) (!moved && !tapExceededSlop) else (finalMaxDist <= activeTapSlop)
                if (withinTapSlop && elapsed < tapMaxDuration) {
                    when {
                        maxPointers >= 3 -> {
                            tapAndHalfArmed = false
                            tapAndHalfDragOnly = false
                            waitingSecondTapForDoubleClick = false
                            pendingSingleTapAt = 0L
                            handler.removeCallbacks(singleTapTimeoutRunnable)
                            onThreeFingerTap?.invoke()
                        }
                        maxPointers == 2 -> {
                            tapAndHalfArmed = false
                            tapAndHalfDragOnly = false
                            waitingSecondTapForDoubleClick = false
                            pendingSingleTapAt = 0L
                            handler.removeCallbacks(singleTapTimeoutRunnable)
                            controller.rightClick()
                        }
                        else -> {
                            if (controller.dragLocked) {
                                // Single tap releases manual sticky Drag-Lock
                                tapAndHalfArmed = false
                                tapAndHalfDragOnly = false
                                waitingSecondTapForDoubleClick = false
                                pendingSingleTapAt = 0L
                                controller.releaseDragLock()
                            } else if (tapAndHalfArmed) {
                                val dragOnly = tapAndHalfDragOnly
                                tapAndHalfArmed = false
                                tapAndHalfDragOnly = false
                                waitingSecondTapForDoubleClick = false
                                pendingSingleTapAt = 0L
                                handler.removeCallbacks(singleTapTimeoutRunnable)
                                if (dragOnly) {
                                    controller.leftClick()
                                } else {
                                    controller.doubleClick()
                                }
                            } else {
                                pendingSingleTapAt = now
                                waitingSecondTapForDoubleClick = true
                                handler.removeCallbacks(singleTapTimeoutRunnable)
                                handler.postDelayed(singleTapTimeoutRunnable, SINGLE_TAP_DOUBLE_WINDOW_MS)
                            }
                        }
                    }
                } else {
                    tapAndHalfArmed = false
                    tapAndHalfDragOnly = false
                    waitingSecondTapForDoubleClick = false
                    pendingSingleTapAt = 0L
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelRightClickHold()
                handler.removeCallbacks(singleTapTimeoutRunnable)
                handler.removeCallbacks(tapAndHalfEngageRunnable)
                waitingSecondTapForDoubleClick = false
                tapAndHalfArmed = false
                tapAndHalfDragOnly = false
                pendingSingleTapAt = 0L
                rightClickTriggered = false
                if (gestureDragActive) {
                    gestureDragActive = false
                    controller.releaseDragLock()
                }
                return true
            }
        }
        return false
    }
}
