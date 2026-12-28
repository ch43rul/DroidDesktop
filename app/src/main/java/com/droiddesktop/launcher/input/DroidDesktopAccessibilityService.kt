package com.droiddesktop.launcher.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.TouchInteractionController
import android.content.res.Configuration
import android.graphics.Path
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.droiddesktop.launcher.tiling.PixelRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * AccessibilityService providing:
 * 1. Android 13+ [TouchInteractionController] fullscreen invisible XFCE trackpad capture.
 * 2. Immediate native touch delegation (`requestDelegating()`) over Floating 100% Keyboard bounds.
 * 3. Fallback gesture injection (`dispatchGesture`) when Shizuku is unavailable.
 * 4. Foreground window package monitoring via [AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED].
 */
class DroidDesktopAccessibilityService : AccessibilityService() {

    /**
     * Decoupled hook implemented by Wave 2 `AppContainer` to attach overlays, toggle capture,
     * and receive foreground package updates without circular dependencies.
     */
    interface ServiceHook {
        fun onServiceConnected(service: DroidDesktopAccessibilityService) {}
        fun onServiceDisconnected(service: DroidDesktopAccessibilityService) {}
        fun onForegroundPackageChanged(packageName: String) {}
        fun onDisplayConfigurationChanged(widthPx: Int, heightPx: Int) {}
    }

    val trackpadEngine: XfceTrackpadEngine = XfceTrackpadEngine()

    @Volatile
    private var inputBridge: InputInjectionBridge? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var holdTickerJob: Job? = null

    private var touchController: TouchInteractionController? = null
    private var touchCallbackRegistered: Boolean = false
    private var trackpadCaptureEnabled: Boolean = false
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    private var displayWidth: Int = 1080
    private var displayHeight: Int = 2400

    private val touchCallback = object : TouchInteractionController.Callback {
        override fun onMotionEvent(event: MotionEvent) {
            handleRawMotionEvent(event)
        }

        override fun onStateChanged(state: Int) {
            if (state == TouchInteractionController.STATE_DELEGATING) {
                stopHoldTicker()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        updateDisplayMetrics()
        if (trackpadCaptureEnabled) {
            applyTrackpadCaptureFlags(true)
        }
        instance.value = this
        serviceHook?.onServiceConnected(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateDisplayMetrics()
        serviceHook?.onDisplayConfigurationChanged(displayWidth, displayHeight)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
            serviceHook?.onForegroundPackageChanged(pkg)
        }
    }

    override fun onInterrupt() {
        stopHoldTicker()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        val actions = trackpadEngine.onPointerCancel()
        dispatchActions(actions)
    }

    override fun onDestroy() {
        stopHoldTicker()
        unregisterTouchCallback()
        if (instance.value === this) {
            instance.value = null
        }
        serviceHook?.onServiceDisconnected(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    fun attachInputBridge(bridge: InputInjectionBridge?) {
        inputBridge = bridge
    }

    fun setTrackpadCaptureEnabled(enabled: Boolean) {
        trackpadCaptureEnabled = enabled
        applyTrackpadCaptureFlags(enabled)
        if (!enabled) {
            stopHoldTicker()
            activePointerId = MotionEvent.INVALID_POINTER_ID
            val actions = trackpadEngine.onPointerCancel()
            dispatchActions(actions)
            inputBridge?.setCursorVisible(false)
        } else {
            inputBridge?.setCursorVisible(true)
        }
    }

    fun setFloatingKeyboardBounds(bounds: PixelRect?) {
        trackpadEngine.setFloatingKeyboardBounds(bounds)
    }

    fun setTrackpadSensitivity(sensitivity: Float) {
        trackpadEngine.setSensitivity(sensitivity)
    }

    fun setTrackpadAcceleration(acceleration: Float) {
        trackpadEngine.setAcceleration(acceleration)
    }

    fun updateDisplaySize(width: Int, height: Int) {
        displayWidth = width.coerceAtLeast(1)
        displayHeight = height.coerceAtLeast(1)
        trackpadEngine.setDisplaySize(displayWidth, displayHeight)
    }

    fun performFallbackTap(x: Float, y: Float) {
        val path = Path().apply {
            moveTo(clampX(x), clampY(y))
        }
        dispatchSingleStroke(path, FALLBACK_TAP_DURATION_MS)
    }

    fun performFallbackLongPress(x: Float, y: Float) {
        val path = Path().apply {
            moveTo(clampX(x), clampY(y))
        }
        dispatchSingleStroke(path, FALLBACK_LONG_PRESS_DURATION_MS)
    }

    fun performFallbackSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(clampX(x1), clampY(y1))
            lineTo(clampX(x2), clampY(y2))
        }
        dispatchSingleStroke(path, durationMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS))
    }

    private fun handleRawMotionEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                val x = event.getX(0)
                val y = event.getY(0)
                val hoverContext = currentHoverContext()
                val actions = trackpadEngine.onPointerDown(x, y, event.eventTime, hoverContext)
                dispatchActions(actions)
                syncHoldTicker()
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    event.findPointerIndex(activePointerId)
                } else {
                    0
                }
                if (pointerIndex < 0) return
                val x = event.getX(pointerIndex)
                val y = event.getY(pointerIndex)
                val hoverContext = currentHoverContext()
                val actions = trackpadEngine.onPointerMove(x, y, event.eventTime, hoverContext)
                dispatchActions(actions)
                syncHoldTicker()
            }

            MotionEvent.ACTION_UP -> {
                val pointerIndex = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                val x = event.getX(pointerIndex)
                val y = event.getY(pointerIndex)
                activePointerId = MotionEvent.INVALID_POINTER_ID
                val actions = trackpadEngine.onPointerUp(x, y, event.eventTime)
                dispatchActions(actions)
                stopHoldTicker()
            }

            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                val actions = trackpadEngine.onPointerCancel()
                dispatchActions(actions)
                stopHoldTicker()
            }
        }
    }

    private fun dispatchActions(actions: List<TrackpadAction>) {
        if (actions.isEmpty()) return
        if (actions.any { it is TrackpadAction.DelegateDirectTouch }) {
            stopHoldTicker()
            val controller = touchController
            if (controller != null && controller.state != TouchInteractionController.STATE_DELEGATING) {
                runCatching { controller.requestDelegating() }
            }
            return
        }
        inputBridge?.dispatchAll(actions)
    }

    private fun syncHoldTicker() {
        if (trackpadEngine.needsTick) {
            if (holdTickerJob?.isActive == true) return
            holdTickerJob = serviceScope.launch {
                while (isActive && trackpadEngine.needsTick) {
                    delay(HOLD_TICK_INTERVAL_MS)
                    val actions = trackpadEngine.tick(SystemClock.uptimeMillis(), currentHoverContext())
                    if (actions.isNotEmpty()) {
                        dispatchActions(actions)
                    }
                }
            }
        } else {
            stopHoldTicker()
        }
    }

    private fun stopHoldTicker() {
        holdTickerJob?.cancel()
        holdTickerJob = null
    }

    private fun currentHoverContext(): HoverContext {
        return inputBridge?.queryHoverContext(trackpadEngine.cursorX, trackpadEngine.cursorY)
            ?: HoverContext.DEFAULT
    }

    private fun applyTrackpadCaptureFlags(enabled: Boolean) {
        val info = serviceInfo ?: return
        if (enabled) {
            info.flags = info.flags or TRACKPAD_CAPTURE_FLAGS
            runCatching { serviceInfo = info }
            registerTouchCallback()
        } else {
            unregisterTouchCallback()
            info.flags = info.flags and TRACKPAD_CAPTURE_FLAGS.inv()
            runCatching { serviceInfo = info }
        }
    }

    private fun registerTouchCallback() {
        if (touchCallbackRegistered) return
        runCatching {
            val controller = getTouchInteractionController(Display.DEFAULT_DISPLAY)
            touchController = controller
            controller.registerCallback(mainExecutor, touchCallback)
            touchCallbackRegistered = true
        }
    }

    private fun unregisterTouchCallback() {
        if (!touchCallbackRegistered) return
        runCatching { touchController?.unregisterCallback(touchCallback) }
        touchCallbackRegistered = false
        touchController = null
    }

    private fun updateDisplayMetrics() {
        val dm = resources.displayMetrics
        val windowBounds = getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
        val width = windowBounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels
        val height = windowBounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels
        displayWidth = width.coerceAtLeast(1)
        displayHeight = height.coerceAtLeast(1)
        trackpadEngine.setDisplaySize(displayWidth, displayHeight)
        trackpadEngine.setEdgeScrollStripPx(EDGE_SCROLL_STRIP_DP * dm.density)
        trackpadEngine.setTapSlopPx(ViewConfiguration.get(this).scaledTouchSlop.toFloat())
    }

    private fun dispatchSingleStroke(path: Path, durationMs: Long) {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        runCatching { dispatchGesture(gesture, null, null) }
    }

    private fun clampX(x: Float): Float {
        val max = (displayWidth - 1).coerceAtLeast(0).toFloat()
        return if (x.isFinite()) x.coerceIn(0f, max) else 0f
    }

    private fun clampY(y: Float): Float {
        val max = (displayHeight - 1).coerceAtLeast(0).toFloat()
        return if (y.isFinite()) y.coerceIn(0f, max) else 0f
    }

    companion object {
        val instance: MutableStateFlow<DroidDesktopAccessibilityService?> = MutableStateFlow(null)

        @Volatile
        var serviceHook: ServiceHook? = null

        private const val TRACKPAD_CAPTURE_FLAGS =
            AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE or
                AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS or
                AccessibilityServiceInfo.FLAG_REQUEST_MULTI_FINGER_GESTURES

        private const val EDGE_SCROLL_STRIP_DP = 28f
        private const val HOLD_TICK_INTERVAL_MS = 16L
        private const val FALLBACK_TAP_DURATION_MS = 40L
        private const val FALLBACK_LONG_PRESS_DURATION_MS = 550L
        private const val MIN_SWIPE_DURATION_MS = 50L
        private const val MAX_SWIPE_DURATION_MS = 2000L
    }
}
