package com.droiddesktop.launcher.input

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import com.droiddesktop.launcher.tiling.PixelRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Invisible fullscreen trackpad overlay powered solely by `SYSTEM_ALERT_WINDOW`
 * (`TYPE_APPLICATION_OVERLAY`) with zero AccessibilityService dependency.
 *
 * Attach this view FIRST (lowest overlay z-order) so floating keyboard, taskbar, titlebars,
 * genie effects, pairing card, and the dynamic cursor overlay always sit above it and receive direct touch.
 */
class OverlayTrackpadController(
    private val context: Context,
    private val inputBridge: InputInjectionBridge,
    private val scope: CoroutineScope,
    density: Float,
    val trackpadEngine: XfceTrackpadEngine = XfceTrackpadEngine()
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val baseDensity: Float = density.coerceAtLeast(1f)

    private var windowManager: WindowManager? = null
    private var captureView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var holdTickerJob: Job? = null
    private var restorePassThroughRunnable: Runnable? = null

    private var lastTwoFingerCx: Float = 0f
    private var lastTwoFingerCy: Float = 0f
    private var twoFingerTrackingActive: Boolean = false

    @Volatile
    private var captureDesired: Boolean = false

    @Volatile
    private var passThroughActive: Boolean = false

    @Volatile
    private var edgeScrollActive: Boolean = false

    @Volatile
    private var scrollBoundsShrunk: Boolean = false

    @Volatile
    private var displayWidthPx: Int = 1080

    @Volatile
    private var displayHeightPx: Int = 2400

    @Volatile
    private var edgeScrollStripPx: Float = DEFAULT_EDGE_SCROLL_DP * baseDensity

    @Volatile
    private var safeTopInsetPx: Int = 0

    @Volatile
    private var safeBottomInsetPx: Int = 0

    @Volatile
    private var safeLeftInsetPx: Int = (SIDE_GESTURE_INSET_DP * baseDensity).roundToInt()

    @Volatile
    private var safeRightInsetPx: Int = (SIDE_GESTURE_INSET_DP * baseDensity).roundToInt()

    val isAttached: Boolean
        get() = captureView != null

    val isCapturing: Boolean
        get() = isAttached && captureDesired && !passThroughActive

    init {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        trackpadEngine.setDensityAndTouchSlop(baseDensity, touchSlop)
        trackpadEngine.setEdgeScrollStripPx(edgeScrollStripPx)
        trackpadEngine.setEdgeScrollRightEdgePx((displayWidthPx - safeRightInsetPx).toFloat())
    }

    fun attach(windowManager: WindowManager) {
        runOnMain {
            if (this.windowManager === windowManager && captureView != null) {
                return@runOnMain
            }
            detachInternal()
            this.windowManager = windowManager

            val view = object : View(context) {
                override fun onTouchEvent(event: MotionEvent): Boolean {
                    return handleTouchEvent(event)
                }
            }.apply {
                isClickable = true
                isFocusable = false
                visibility = View.GONE
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }

            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

            val rect = currentSafeRect()
            val params = WindowManager.LayoutParams(
                rect.width.coerceAtLeast(1),
                rect.height.coerceAtLeast(1),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = rect.left
                y = rect.top
                alpha = 0f
                windowAnimations = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "DroidDesktopOverlayTrackpad"
            }

            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)

            if (added) {
                captureView = view
                layoutParams = params
                applyTouchableStateLocked()
            }
        }
    }

    fun detach() {
        runOnMain {
            detachInternal()
        }
    }

    private fun detachInternal() {
        cancelHoldTicker()
        cancelPassThroughRestore()
        passThroughActive = false
        edgeScrollActive = false
        scrollBoundsShrunk = false
        twoFingerTrackingActive = false
        trackpadEngine.onPointerCancel()
        val wm = windowManager
        val view = captureView
        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
        captureView = null
        layoutParams = null
        windowManager = null
    }

    fun setCaptureEnabled(enabled: Boolean) {
        captureDesired = enabled
        runOnMain {
            if (enabled) {
                inputBridge.syncCursorPosition(trackpadEngine.cursorX, trackpadEngine.cursorY)
            } else {
                cancelHoldTicker()
                twoFingerTrackingActive = false
                val actions = trackpadEngine.onPointerCancel()
                inputBridge.dispatchAll(actions)
                if (edgeScrollActive || scrollBoundsShrunk) {
                    restoreFullBounds()
                }
            }
            applyTouchableStateLocked()
        }
    }

    fun updateDisplaySize(widthPx: Int, heightPx: Int) {
        val safeW = widthPx.coerceAtLeast(320)
        val safeH = heightPx.coerceAtLeast(320)
        displayWidthPx = safeW
        displayHeightPx = safeH
        trackpadEngine.setDisplaySize(safeW, safeH)
        trackpadEngine.setEdgeScrollRightEdgePx((safeW - safeRightInsetPx).toFloat())
        inputBridge.syncCursorPosition(trackpadEngine.cursorX, trackpadEngine.cursorY)
        runOnMain {
            if (!edgeScrollActive && !scrollBoundsShrunk) {
                restoreFullBounds()
            }
        }
    }

    fun updateSafeInsets(
        topPx: Int,
        bottomPx: Int,
        sidePx: Int = (SIDE_GESTURE_INSET_DP * baseDensity).roundToInt(),
        leftPx: Int = sidePx,
        rightPx: Int = sidePx
    ) {
        safeTopInsetPx = topPx.coerceAtLeast(0)
        safeBottomInsetPx = bottomPx.coerceAtLeast(0)
        safeLeftInsetPx = leftPx.coerceAtLeast(0)
        safeRightInsetPx = rightPx.coerceAtLeast(0)
        trackpadEngine.setEdgeScrollRightEdgePx((displayWidthPx - safeRightInsetPx).toFloat())
        runOnMain {
            if (isAttached && !edgeScrollActive && !scrollBoundsShrunk) {
                restoreFullBounds()
            }
        }
    }

    fun setFloatingKeyboardBounds(bounds: PixelRect?) {
        trackpadEngine.setFloatingKeyboardBounds(bounds)
    }

    fun setSensitivity(sensitivity: Float) {
        trackpadEngine.setSensitivity(sensitivity)
    }

    fun setAcceleration(acceleration: Float) {
        trackpadEngine.setAcceleration(acceleration)
    }

    fun setEdgeScrollStripDp(dp: Float) {
        val px = (dp.coerceIn(12f, 80f) * baseDensity)
        edgeScrollStripPx = px
        trackpadEngine.setEdgeScrollStripPx(px)
    }

    /**
     * Temporarily switches the capture overlay to `FLAG_NOT_TOUCHABLE` so daemon-injected
     * pointer clicks/drags hit underlying 3rd-party apps instead of looping back into this overlay.
     *
     * Never call this mid-scroll; active scrolls shrink window bounds instead so Android keeps
     * delivering active touch pointers without cancelling the gesture.
     */
    fun withPassThrough(durationMs: Long, extraSettleMs: Long = 0L, action: () -> Unit) {
        runOnMain {
            cancelPassThroughRestore()
            passThroughActive = true
            val safeDuration = durationMs.coerceAtLeast(40L)
            val settleMs = PASS_THROUGH_SETTLE_MS + extraSettleMs.coerceAtLeast(0L)
            val restore = Runnable {
                try {
                    passThroughActive = false
                    restorePassThroughRunnable = null
                    applyTouchableStateLocked()
                } finally {
                    passThroughActive = false
                    restorePassThroughRunnable = null
                }
            }
            restorePassThroughRunnable = restore
            try {
                if (edgeScrollActive || scrollBoundsShrunk) {
                    restoreFullBounds()
                }
                applyTouchableStateLocked()

                mainHandler.postDelayed({
                    try {
                        action()
                    } catch (_: Throwable) {
                        // Guard against callback errors interrupting pass-through restore.
                    }
                }, settleMs)

                mainHandler.postDelayed(restore, settleMs + safeDuration)
            } catch (t: Throwable) {
                restore.run()
                throw t
            }
        }
    }

    private fun handleTouchEvent(event: MotionEvent): Boolean {
        if (!captureDesired || passThroughActive) return false

        val nowMs = SystemClock.uptimeMillis()
        val rawX = event.rawX
        val rawY = event.rawY
        val hoverContext = inputBridge.queryHoverContext(trackpadEngine.cursorX, trackpadEngine.cursorY)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                twoFingerTrackingActive = false
                val actions = trackpadEngine.onPointerDown(rawX, rawY, nowMs, hoverContext)
                if (actions.any { it === TrackpadAction.DelegateDirectTouch }) {
                    restoreFullBounds()
                    return false
                }
                if (trackpadEngine.isEdgeScrolling) {
                    val safeRect = currentSafeRect()
                    if (trackpadEngine.cursorX >= (safeRect.right - edgeScrollStripPx)) {
                        enterScrollPassThroughBounds()
                    } else {
                        enterEdgeScrollBounds()
                    }
                }
                dispatchWithHaptics(actions)
                syncHoldTicker()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val count = event.pointerCount
                if (count == 2) {
                    val actions = trackpadEngine.onSecondaryPointerDown(nowMs)
                    lastTwoFingerCx = (event.getRawX(0) + event.getRawX(1)) * 0.5f
                    lastTwoFingerCy = (event.getRawY(0) + event.getRawY(1)) * 0.5f
                    twoFingerTrackingActive = true
                    dispatchWithHaptics(actions)
                    syncHoldTicker()
                } else if (count >= 3) {
                    twoFingerTrackingActive = false
                    val actions = trackpadEngine.onThirdPointerDown(nowMs)
                    dispatchWithHaptics(actions)
                    syncHoldTicker()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    if (event.pointerCount == 2) {
                        val cx = (event.getRawX(0) + event.getRawX(1)) * 0.5f
                        val cy = (event.getRawY(0) + event.getRawY(1)) * 0.5f
                        if (!twoFingerTrackingActive) {
                            lastTwoFingerCx = cx
                            lastTwoFingerCy = cy
                            twoFingerTrackingActive = true
                        } else {
                            val dx = cx - lastTwoFingerCx
                            val dy = cy - lastTwoFingerCy
                            lastTwoFingerCx = cx
                            lastTwoFingerCy = cy
                            val actions = trackpadEngine.onTwoFingerMove(dx, dy)
                            if (trackpadEngine.isTwoFingerScrolling && !scrollBoundsShrunk) {
                                enterScrollPassThroughBounds()
                            }
                            dispatchWithHaptics(actions)
                        }
                    }
                    syncHoldTicker()
                    return true
                }

                val actions = trackpadEngine.onPointerMove(rawX, rawY, nowMs, hoverContext)
                if (actions.any { it === TrackpadAction.DelegateDirectTouch }) {
                    return false
                }
                dispatchWithHaptics(actions)
                syncHoldTicker()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val count = event.pointerCount
                if (count >= 3) {
                    if (count == 3) {
                        twoFingerTrackingActive = false
                    }
                    val actions = trackpadEngine.onThirdPointerUp(nowMs)
                    dispatchWithHaptics(actions)
                    syncHoldTicker()
                } else if (count == 2) {
                    twoFingerTrackingActive = false
                    val actions = trackpadEngine.onSecondaryPointerUp(nowMs)
                    dispatchWithHaptics(actions)
                    syncHoldTicker()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                twoFingerTrackingActive = false
                val actions = trackpadEngine.onPointerUp(rawX, rawY, nowMs)
                dispatchWithHaptics(actions)
                syncHoldTicker()
                if (edgeScrollActive || scrollBoundsShrunk) {
                    restoreFullBounds()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                twoFingerTrackingActive = false
                val actions = trackpadEngine.onPointerCancel()
                dispatchWithHaptics(actions)
                syncHoldTicker()
                if (edgeScrollActive || scrollBoundsShrunk) {
                    restoreFullBounds()
                }
                return true
            }
        }
        return false
    }

    private fun dispatchWithHaptics(actions: List<TrackpadAction>) {
        if (actions.isEmpty()) return
        for (action in actions) {
            when (action) {
                is TrackpadAction.DragStart -> {
                    captureView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                is TrackpadAction.RightClick -> {
                    if (trackpadEngine.lastRightClickWasHold) {
                        captureView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                }
                else -> Unit
            }
        }
        inputBridge.dispatchAll(actions)
    }

    private fun enterEdgeScrollBounds() {
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        val safeRect = currentSafeRect()
        val safeW = safeRect.width.coerceAtLeast(1)
        val stripW = edgeScrollStripPx.roundToInt().coerceIn(minOf(24, safeW), safeW)
        edgeScrollActive = true
        scrollBoundsShrunk = false
        params.x = (safeRect.right - stripW).coerceAtLeast(safeRect.left)
        params.y = safeRect.top
        params.width = stripW
        params.height = safeRect.height.coerceAtLeast(1)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun enterScrollPassThroughBounds() {
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        // Shrink to a 1x1 anchor away from the active cursor without setting FLAG_NOT_TOUCHABLE
        // so Android keeps delivering active touch pointers while injected ACTION_SCROLL hits the app.
        val cursorNearOrigin = trackpadEngine.cursorX < 16f && trackpadEngine.cursorY < 16f
        params.x = if (cursorNearOrigin) (displayWidthPx - 1).coerceAtLeast(0) else 0
        params.y = if (cursorNearOrigin) (displayHeightPx - 1).coerceAtLeast(0) else 0
        params.width = 1
        params.height = 1
        edgeScrollActive = false
        scrollBoundsShrunk = true
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun restoreFullBounds() {
        edgeScrollActive = false
        scrollBoundsShrunk = false
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        val rect = currentSafeRect()
        params.x = rect.left
        params.y = rect.top
        params.width = rect.width.coerceAtLeast(1)
        params.height = rect.height.coerceAtLeast(1)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun currentSafeRect(): PixelRect = OverlayTrackpadPolicy.computeSafeTrackpadRect(
        displayWidth = displayWidthPx,
        displayHeight = displayHeightPx,
        topInsetPx = safeTopInsetPx,
        bottomInsetPx = safeBottomInsetPx,
        leftInsetPx = safeLeftInsetPx,
        rightInsetPx = safeRightInsetPx
    )

    private fun applyTouchableStateLocked() {
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        val shouldBeTouchable = captureDesired && !passThroughActive
        val targetFlags = if (shouldBeTouchable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val targetVisibility = if (shouldBeTouchable) View.VISIBLE else View.GONE
        val targetAlpha = if (shouldBeTouchable) CAPTURE_ACTIVE_ALPHA else 0f

        val flagsChanged = params.flags != targetFlags
        val alphaChanged = params.alpha != targetAlpha
        val visibilityChanged = view.visibility != targetVisibility

        if (!flagsChanged && !alphaChanged && !visibilityChanged) {
            return
        }
        if (visibilityChanged) {
            view.visibility = targetVisibility
        }
        if (flagsChanged || alphaChanged || visibilityChanged) {
            params.flags = targetFlags
            params.alpha = targetAlpha
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun syncHoldTicker() {
        if (trackpadEngine.needsTick) {
            if (holdTickerJob?.isActive == true) return
            holdTickerJob = scope.launch(Dispatchers.Main.immediate) {
                while (isActive && trackpadEngine.needsTick && captureDesired && !passThroughActive) {
                    delay(HOLD_TICK_INTERVAL_MS)
                    if (!trackpadEngine.needsTick || !captureDesired || passThroughActive) break
                    val hover = inputBridge.queryHoverContext(trackpadEngine.cursorX, trackpadEngine.cursorY)
                    val actions = trackpadEngine.tick(SystemClock.uptimeMillis(), hover)
                    if (actions.isNotEmpty()) {
                        dispatchWithHaptics(actions)
                    }
                }
            }
        } else {
            cancelHoldTicker()
        }
    }

    private fun cancelHoldTicker() {
        holdTickerJob?.cancel()
        holdTickerJob = null
    }

    private fun cancelPassThroughRestore() {
        restorePassThroughRunnable?.let { mainHandler.removeCallbacks(it) }
        restorePassThroughRunnable = null
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        internal const val SIDE_GESTURE_INSET_DP = 20f
        private const val DEFAULT_EDGE_SCROLL_DP = 22f
        private const val HOLD_TICK_INTERVAL_MS = 16L
        private const val PASS_THROUGH_SETTLE_MS = 24L
        private const val CAPTURE_ACTIVE_ALPHA = 0.01f
    }
}
