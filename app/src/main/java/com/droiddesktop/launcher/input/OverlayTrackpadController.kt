package com.droiddesktop.launcher.input

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.droiddesktop.launcher.tiling.PixelRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 100% legal invisible fullscreen XFCE trackpad powered solely by `SYSTEM_ALERT_WINDOW`
 * (`TYPE_APPLICATION_OVERLAY`), used when Android's Restricted Settings blocks AccessibilityService
 * or when the user chooses not to enable Accessibility.
 *
 * Attach this view FIRST (lowest overlay z-order) so floating keyboard, taskbar, titlebars,
 * genie effects, and the dynamic cursor overlay always sit above it and receive direct touch.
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

    @Volatile
    private var captureDesired: Boolean = false

    @Volatile
    private var passThroughActive: Boolean = false

    @Volatile
    private var edgeScrollActive: Boolean = false

    @Volatile
    private var displayWidthPx: Int = 1080

    @Volatile
    private var displayHeightPx: Int = 2400

    @Volatile
    private var edgeScrollStripPx: Float = DEFAULT_EDGE_SCROLL_DP * baseDensity

    val isAttached: Boolean
        get() = captureView != null

    init {
        trackpadEngine.setEdgeScrollStripPx(edgeScrollStripPx)
        trackpadEngine.setTapSlopPx(DEFAULT_TAP_SLOP_DP * baseDensity)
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
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }

            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

            val params = WindowManager.LayoutParams(
                displayWidthPx.coerceAtLeast(1),
                displayHeightPx.coerceAtLeast(1),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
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
            if (!enabled) {
                cancelHoldTicker()
                val actions = trackpadEngine.onPointerCancel()
                inputBridge.dispatchAll(actions)
                if (edgeScrollActive) {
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
        runOnMain {
            if (!edgeScrollActive) {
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
     * Temporarily switches the capture overlay to `FLAG_NOT_TOUCHABLE` so Shizuku-injected
     * pointer events hit underlying 3rd-party apps instead of looping back into this overlay.
     */
    fun withPassThrough(durationMs: Long, action: () -> Unit) {
        runOnMain {
            cancelPassThroughRestore()
            passThroughActive = true
            if (edgeScrollActive) {
                restoreFullBounds()
            }
            applyTouchableStateLocked()

            val safeDuration = durationMs.coerceAtLeast(40L)
            mainHandler.postDelayed({
                runCatching { action() }
            }, PASS_THROUGH_SETTLE_MS)

            val restore = Runnable {
                passThroughActive = false
                applyTouchableStateLocked()
            }
            restorePassThroughRunnable = restore
            mainHandler.postDelayed(restore, PASS_THROUGH_SETTLE_MS + safeDuration)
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
                if (rawX >= displayWidthPx - edgeScrollStripPx) {
                    enterEdgeScrollBounds()
                }
                val actions = trackpadEngine.onPointerDown(rawX, rawY, nowMs, hoverContext)
                if (actions.any { it === TrackpadAction.DelegateDirectTouch }) {
                    // Yield briefly so the underlying target can receive direct finger input.
                    restoreFullBounds()
                    return false
                }
                inputBridge.dispatchAll(actions)
                syncHoldTicker()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val actions = trackpadEngine.onPointerMove(rawX, rawY, nowMs, hoverContext)
                if (actions.any { it === TrackpadAction.DelegateDirectTouch }) {
                    return false
                }
                inputBridge.dispatchAll(actions)
                syncHoldTicker()
                return true
            }

            MotionEvent.ACTION_UP -> {
                val actions = trackpadEngine.onPointerUp(rawX, rawY, nowMs)
                inputBridge.dispatchAll(actions)
                cancelHoldTicker()
                if (edgeScrollActive) {
                    restoreFullBounds()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val actions = trackpadEngine.onPointerCancel()
                inputBridge.dispatchAll(actions)
                cancelHoldTicker()
                if (edgeScrollActive) {
                    restoreFullBounds()
                }
                return true
            }
        }
        return false
    }

    private fun enterEdgeScrollBounds() {
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        val stripW = edgeScrollStripPx.roundToInt().coerceIn(24, displayWidthPx)
        edgeScrollActive = true
        params.x = (displayWidthPx - stripW).coerceAtLeast(0)
        params.y = 0
        params.width = stripW
        params.height = displayHeightPx.coerceAtLeast(1)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun restoreFullBounds() {
        edgeScrollActive = false
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        params.x = 0
        params.y = 0
        params.width = displayWidthPx.coerceAtLeast(1)
        params.height = displayHeightPx.coerceAtLeast(1)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun applyTouchableStateLocked() {
        val wm = windowManager ?: return
        val view = captureView ?: return
        val params = layoutParams ?: return
        val shouldBeTouchable = captureDesired && !passThroughActive
        val hasNotTouchable = (params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
        val targetFlags = if (shouldBeTouchable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if ((hasNotTouchable && !shouldBeTouchable) || (!hasNotTouchable && shouldBeTouchable)) {
            return
        }
        params.flags = targetFlags
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun syncHoldTicker() {
        if (trackpadEngine.needsTick) {
            if (holdTickerJob?.isActive == true) return
            holdTickerJob = scope.launch {
                while (isActive && trackpadEngine.needsTick && captureDesired && !passThroughActive) {
                    delay(HOLD_TICK_INTERVAL_MS)
                    val hover = inputBridge.queryHoverContext(trackpadEngine.cursorX, trackpadEngine.cursorY)
                    val actions = trackpadEngine.tick(SystemClock.uptimeMillis(), hover)
                    if (actions.isNotEmpty()) {
                        inputBridge.dispatchAll(actions)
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

    private companion object {
        const val DEFAULT_EDGE_SCROLL_DP = 32f
        const val DEFAULT_TAP_SLOP_DP = 10f
        const val HOLD_TICK_INTERVAL_MS = 16L
        const val PASS_THROUGH_SETTLE_MS = 15L
    }
}
