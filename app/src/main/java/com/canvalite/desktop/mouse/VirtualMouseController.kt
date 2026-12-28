package com.canvalite.desktop.mouse

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import com.canvalite.desktop.tabs.ActivePane
import com.canvalite.desktop.ui.SplitWorkspaceLayout
import com.canvalite.desktop.webview.CanvaWebView
import java.util.Locale

class VirtualMouseController(
    private val splitWorkspace: SplitWorkspaceLayout,
    private val cursorOverlay: CursorOverlayView
) {
    private val handler = Handler(Looper.getMainLooper())

    var cursorX: Float = 360f
        private set
    var cursorY: Float = 260f
        private set

    var inputMode: InputMode = InputMode.TRACKPAD
        set(value) {
            if (value == InputMode.TOUCH || value == InputMode.OTG) {
                flushPendingNativeClicks()
                if (dragLocked) {
                    releaseDragLock()
                }
                cursorOverlay.setHoldProgress(0f)
                if (hasEnteredHover) {
                    lastHoverWebView?.let { prevWv ->
                        if (prevWv.isAttachedToWindow) {
                            val prevLocal = mapWorkspaceToWebView(cursorX, cursorY, prevWv)
                            dispatchHoverToWebView(
                                webView = prevWv,
                                eventTime = SystemClock.uptimeMillis(),
                                action = MotionEvent.ACTION_HOVER_EXIT,
                                x = prevLocal.x,
                                y = prevLocal.y
                            )
                        }
                    }
                }
                lastHoverWebView = null
                hasEnteredHover = false
            }
            field = value
            syncOverlay()
        }

    var sensitivity: Float = 1.45f
    var dragLocked: Boolean = false
        private set
    var modifiers: ModifierState = ModifierState()
        set(value) {
            field = value
            syncOverlay()
        }
    var externalCtrlDown: Boolean = false

    var onStateChanged: (() -> Unit)? = null
    var onActivePaneAutoSwitched: ((ActivePane) -> Unit)? = null

    private var dragTargetWebView: CanvaWebView? = null
    private var dragDownTime: Long = 0L
    private var lastJsDragDispatchMs: Long = 0L
    private var lastHoverWebView: CanvaWebView? = null
    private var lastJsHoverDispatchMs: Long = 0L
    private var hasEnteredHover: Boolean = false
    private var activeDownTime: Long = 0L
    private var activeDownWebView: CanvaWebView? = null
    private var activeDownX: Float = 0f
    private var activeDownY: Float = 0f
    private val pendingClickRunnables = mutableListOf<Runnable>()

    fun setHoldProgress(progress: Float) {
        if (inputMode == InputMode.TOUCH || inputMode == InputMode.OTG) {
            cursorOverlay.setHoldProgress(0f)
            return
        }
        cursorOverlay.setHoldProgress(progress)
    }

    fun centerCursorIfUnset(w: Int, h: Int, forceCenter: Boolean = false) {
        if (w > 0 && h > 0) {
            if (forceCenter) {
                cursorX = w / 2f
                cursorY = h / 2f
            } else {
                cursorX = VirtualMouseMath.clampCoordinate(cursorX, w.toFloat())
                cursorY = VirtualMouseMath.clampCoordinate(cursorY, h.toFloat())
            }
            syncOverlay()
        }
    }

    fun moveBy(rawDx: Float, rawDy: Float) {
        val (dx, dy) = VirtualMouseMath.applyPointerAcceleration(rawDx, rawDy, sensitivity)
        moveTo(cursorX + dx, cursorY + dy)
    }

    fun moveTo(targetX: Float, targetY: Float) {
        val w = splitWorkspace.width.toFloat().coerceAtLeast(1f)
        val h = splitWorkspace.height.toFloat().coerceAtLeast(1f)
        cursorX = VirtualMouseMath.clampCoordinate(targetX, w)
        cursorY = VirtualMouseMath.clampCoordinate(targetY, h)
        syncOverlay()

        val target = splitWorkspace.resolvePaneAt(cursorX, cursorY)
        val now = SystemClock.uptimeMillis()

        if (dragLocked) {
            val activeDragWv = dragTargetWebView ?: target?.webView ?: return
            if (dragTargetWebView == null) {
                dragTargetWebView = activeDragWv
            }
            val localPt = if (target != null && activeDragWv === target.webView) {
                target.localPoint
            } else {
                mapWorkspaceToWebView(cursorX, cursorY, activeDragWv)
            }
            if (activeDragWv.isAttachedToWindow && now - lastJsDragDispatchMs >= 16L) {
                lastJsDragDispatchMs = now
                val (nx, ny) = normalizePoint(activeDragWv, localPt.x, localPt.y)
                val ctrl = modifiers.ctrl || externalCtrlDown
                val shift = modifiers.shift
                val alt = modifiers.alt
                activeDragWv.evaluateJavascript(
                    String.format(
                        Locale.US,
                        "window.__canvaliteMouseDragMove && window.__canvaliteMouseDragMove(%.5f, %.5f, %b, %b, %b);",
                        nx, ny, ctrl, shift, alt
                    ),
                    null
                )
            }
            return
        }

        if (target == null) return
        val prevHoverWv = lastHoverWebView
        if (!hasEnteredHover || prevHoverWv !== target.webView) {
            if (hasEnteredHover && prevHoverWv != null) {
                val prevLocal = mapWorkspaceToWebView(cursorX, cursorY, prevHoverWv)
                dispatchHoverToWebView(
                    webView = prevHoverWv,
                    eventTime = now,
                    action = MotionEvent.ACTION_HOVER_EXIT,
                    x = prevLocal.x,
                    y = prevLocal.y
                )
            }
            hasEnteredHover = true
            lastHoverWebView = target.webView
            lastJsHoverDispatchMs = 0L
            dispatchHoverToWebView(
                webView = target.webView,
                eventTime = now,
                action = MotionEvent.ACTION_HOVER_ENTER,
                x = target.localPoint.x,
                y = target.localPoint.y
            )
        }
        dispatchHoverToWebView(
            webView = target.webView,
            eventTime = now,
            action = MotionEvent.ACTION_HOVER_MOVE,
            x = target.localPoint.x,
            y = target.localPoint.y
        )
        if (now - lastJsHoverDispatchMs >= 24L) {
            lastJsHoverDispatchMs = now
            val (nx, ny) = normalizePoint(target.webView, target.localPoint.x, target.localPoint.y)
            target.webView.evaluateJavascript(
                String.format(
                    Locale.US,
                    "window.__canvaliteMouseHover && window.__canvaliteMouseHover(%.5f, %.5f);",
                    nx, ny
                ),
                null
            )
        }
    }

    fun leftClick() {
        cursorOverlay.setHoldProgress(0f)
        if (dragLocked) {
            releaseDragLock()
            return
        }
        flushPendingNativeClicks()
        val target = resolveAndFocusTarget() ?: return
        cursorOverlay.triggerClickPulse(isRightClick = false)

        val wv = target.webView
        val x = target.localPoint.x
        val y = target.localPoint.y
        val (nx, ny) = normalizePoint(wv, x, y)
        val ctrlHeld = modifiers.ctrl || externalCtrlDown
        val shiftHeld = modifiers.shift
        val altHeld = modifiers.alt
        val hasMods = ctrlHeld || shiftHeld || altHeld
        val downTime = SystemClock.uptimeMillis()

        exitOtherPaneHover(wv, downTime)
        dispatchFingerTouchEvent(
            webView = wv,
            downTime = downTime,
            eventTime = downTime,
            action = MotionEvent.ACTION_DOWN,
            x = x,
            y = y,
            pressure = 1f
        )
        activeDownTime = downTime
        activeDownWebView = wv
        activeDownX = x
        activeDownY = y

        val upRunnable = object : Runnable {
            override fun run() {
                pendingClickRunnables.remove(this)
                val upTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L)
                if (activeDownWebView === wv) {
                    activeDownWebView = null
                    activeDownTime = 0L
                }
                if (wv.isAttachedToWindow) {
                    dispatchFingerTouchEvent(
                        webView = wv,
                        downTime = downTime,
                        eventTime = upTime,
                        action = MotionEvent.ACTION_UP,
                        x = x,
                        y = y,
                        pressure = 0f
                    )
                    enterHoverAfterTouch(wv, x, y, upTime)
                    if (hasMods) {
                        scheduleModifierClickFallback(wv, nx, ny, 1, ctrlHeld, shiftHeld, altHeld)
                    }
                }
            }
        }
        pendingClickRunnables.add(upRunnable)
        handler.postDelayed(upRunnable, 32L)
    }

    fun doubleClick() {
        cursorOverlay.setHoldProgress(0f)
        if (dragLocked) {
            releaseDragLock()
        }
        flushPendingNativeClicks()
        val target = resolveAndFocusTarget() ?: return
        cursorOverlay.triggerClickPulse(isRightClick = false)

        val wv = target.webView
        val x = target.localPoint.x
        val y = target.localPoint.y
        val (nx, ny) = normalizePoint(wv, x, y)
        val ctrlHeld = modifiers.ctrl || externalCtrlDown
        val shiftHeld = modifiers.shift
        val altHeld = modifiers.alt
        val hasMods = ctrlHeld || shiftHeld || altHeld
        val downTime1 = SystemClock.uptimeMillis()

        exitOtherPaneHover(wv, downTime1)
        dispatchFingerTouchEvent(
            webView = wv,
            downTime = downTime1,
            eventTime = downTime1,
            action = MotionEvent.ACTION_DOWN,
            x = x,
            y = y,
            pressure = 1f
        )
        activeDownTime = downTime1
        activeDownWebView = wv
        activeDownX = x
        activeDownY = y

        val tap1UpRunnable = object : Runnable {
            override fun run() {
                pendingClickRunnables.remove(this)
                val upTime1 = SystemClock.uptimeMillis().coerceAtLeast(downTime1 + 1L)
                if (activeDownWebView === wv) {
                    activeDownWebView = null
                    activeDownTime = 0L
                }
                if (wv.isAttachedToWindow) {
                    dispatchFingerTouchEvent(
                        webView = wv,
                        downTime = downTime1,
                        eventTime = upTime1,
                        action = MotionEvent.ACTION_UP,
                        x = x,
                        y = y,
                        pressure = 0f
                    )
                }
            }
        }
        val tap2DownRunnable = object : Runnable {
            override fun run() {
                pendingClickRunnables.remove(this)
                if (!wv.isAttachedToWindow) return
                val downTime2 = SystemClock.uptimeMillis()
                dispatchFingerTouchEvent(
                    webView = wv,
                    downTime = downTime2,
                    eventTime = downTime2,
                    action = MotionEvent.ACTION_DOWN,
                    x = x,
                    y = y,
                    pressure = 1f
                )
                activeDownTime = downTime2
                activeDownWebView = wv
                activeDownX = x
                activeDownY = y

                val tap2UpRunnable = object : Runnable {
                    override fun run() {
                        pendingClickRunnables.remove(this)
                        val upTime2 = SystemClock.uptimeMillis().coerceAtLeast(downTime2 + 1L)
                        if (activeDownWebView === wv) {
                            activeDownWebView = null
                            activeDownTime = 0L
                        }
                        if (wv.isAttachedToWindow) {
                            dispatchFingerTouchEvent(
                                webView = wv,
                                downTime = downTime2,
                                eventTime = upTime2,
                                action = MotionEvent.ACTION_UP,
                                x = x,
                                y = y,
                                pressure = 0f
                            )
                            enterHoverAfterTouch(wv, x, y, upTime2)
                            if (hasMods) {
                                scheduleModifierClickFallback(wv, nx, ny, 2, ctrlHeld, shiftHeld, altHeld)
                            }
                        }
                    }
                }
                pendingClickRunnables.add(tap2UpRunnable)
                handler.postDelayed(tap2UpRunnable, 32L)
            }
        }
        pendingClickRunnables.add(tap1UpRunnable)
        pendingClickRunnables.add(tap2DownRunnable)
        handler.postDelayed(tap1UpRunnable, 28L)
        handler.postDelayed(tap2DownRunnable, 56L)
    }

    fun rightClick() {
        cursorOverlay.setHoldProgress(0f)
        if (dragLocked) {
            releaseDragLock()
        }
        flushPendingNativeClicks()
        val target = resolveAndFocusTarget() ?: return
        cursorOverlay.triggerClickPulse(isRightClick = true)
        val (nx, ny) = normalizePoint(target.webView, target.localPoint.x, target.localPoint.y)
        target.webView.evaluateJavascript(
            String.format(
                Locale.US,
                "(function(){if(window.__canvaliteMouseHover)window.__canvaliteMouseHover(%.5f,%.5f);if(window.__canvaliteRightClick)window.__canvaliteRightClick(%.5f,%.5f);})();",
                nx, ny, nx, ny
            ),
            null
        )
    }

    fun toggleDragLock(): Boolean {
        if (dragLocked) {
            releaseDragLock()
        } else {
            startDragLock()
        }
        return dragLocked
    }

    fun startDragLock() {
        cursorOverlay.setHoldProgress(0f)
        if (dragLocked) return
        flushPendingNativeClicks()
        val target = resolveAndFocusTarget() ?: return
        val wv = target.webView
        val now = SystemClock.uptimeMillis()

        dragTargetWebView = wv
        dragDownTime = now
        lastJsDragDispatchMs = 0L
        dragLocked = true

        if (wv.isAttachedToWindow) {
            val (nx, ny) = normalizePoint(wv, target.localPoint.x, target.localPoint.y)
            val ctrl = modifiers.ctrl || externalCtrlDown
            val shift = modifiers.shift
            val alt = modifiers.alt
            wv.evaluateJavascript(
                String.format(
                    Locale.US,
                    "(function(){if(window.__canvaliteMouseHover)window.__canvaliteMouseHover(%.5f,%.5f);if(window.__canvaliteMouseDragStart)window.__canvaliteMouseDragStart(%.5f,%.5f,%b,%b,%b);})();",
                    nx, ny, nx, ny, ctrl, shift, alt
                ),
                null
            )
        }
        cursorOverlay.triggerClickPulse(isRightClick = false)
        syncOverlay()
        onStateChanged?.invoke()
    }

    fun releaseDragLock() {
        cursorOverlay.setHoldProgress(0f)
        if (!dragLocked) return
        val target = splitWorkspace.resolvePaneAt(cursorX, cursorY)
        val wv = dragTargetWebView ?: target?.webView
        if (wv != null && wv.isAttachedToWindow) {
            val localPt = if (target != null && wv === target.webView) {
                target.localPoint
            } else {
                mapWorkspaceToWebView(cursorX, cursorY, wv)
            }
            val (nx, ny) = normalizePoint(wv, localPt.x, localPt.y)
            val ctrl = modifiers.ctrl || externalCtrlDown
            val shift = modifiers.shift
            val alt = modifiers.alt
            wv.evaluateJavascript(
                String.format(
                    Locale.US,
                    "(function(){if(window.__canvaliteMouseDragMove)window.__canvaliteMouseDragMove(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseDragEnd)window.__canvaliteMouseDragEnd(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseHover)window.__canvaliteMouseHover(%.5f,%.5f);})();",
                    nx, ny, ctrl, shift, alt,
                    nx, ny, ctrl, shift, alt,
                    nx, ny
                ),
                null
            )
        }
        dragLocked = false
        dragTargetWebView = null
        dragDownTime = 0L
        lastJsDragDispatchMs = 0L
        syncOverlay()
        onStateChanged?.invoke()
    }

    fun scroll(horizontalSteps: Float, verticalSteps: Float, forceCtrl: Boolean = false) {
        val target = splitWorkspace.resolvePaneAt(cursorX, cursorY) ?: return
        val now = SystemClock.uptimeMillis()
        var meta = effectiveMetaState()
        val isCtrl = forceCtrl || modifiers.ctrl || externalCtrlDown
        if (isCtrl) {
            meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }

        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = target.localPoint.x
                y = target.localPoint.y
                setAxisValue(MotionEvent.AXIS_VSCROLL, verticalSteps)
                setAxisValue(MotionEvent.AXIS_HSCROLL, horizontalSteps)
            }
        )
        val ev = MotionEvent.obtain(
            now,
            now,
            MotionEvent.ACTION_SCROLL,
            1,
            props,
            coords,
            meta,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_MOUSE,
            0
        )
        try {
            target.webView.onGenericMotionEvent(ev)
        } finally {
            ev.recycle()
        }

        if (target.webView.otgModeActive) {
            return
        }

        val (nx, ny) = normalizePoint(target.webView, target.localPoint.x, target.localPoint.y)
        val deltaY = -verticalSteps * 85f
        val deltaX = horizontalSteps * 85f
        if (isCtrl && kotlin.math.abs(verticalSteps) > 0.001f) {
            val zoomIn = verticalSteps > 0f
            handler.postDelayed({
                target.webView.handleCtrlWheelZoomFallback(nx, ny, deltaX, deltaY, zoomIn)
            }, 22L)
        } else {
            target.webView.evaluateJavascript(
                String.format(
                    Locale.US,
                    "window.__canvaliteWheelFallback && window.__canvaliteWheelFallback(%.5f, %.5f, %.2f, %.2f, %b);",
                    nx, ny, deltaX, deltaY, isCtrl
                ),
                null
            )
        }
    }

    fun zoomCanvas(steps: Float) {
        scroll(horizontalSteps = 0f, verticalSteps = steps, forceCtrl = true)
    }

    private fun effectiveMetaState(): Int {
        var meta = modifiers.toAndroidMetaState()
        if (externalCtrlDown) {
            meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        return meta
    }

    private fun resolveAndFocusTarget(): SplitWorkspaceLayout.PaneTarget? {
        val target = splitWorkspace.resolvePaneAt(cursorX, cursorY) ?: return null
        if (splitWorkspace.activePane != target.pane) {
            splitWorkspace.activePane = target.pane
            onActivePaneAutoSwitched?.invoke(target.pane)
        }
        if (!target.webView.hasFocus()) {
            target.webView.onFirstMouseTapFocus?.invoke()
            target.webView.requestFocus()
        }
        return target
    }

    private fun normalizePoint(webView: WebView, localX: Float, localY: Float): Pair<Float, Float> {
        val nx = (localX / webView.width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val ny = (localY / webView.height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        return nx to ny
    }

    private fun mapWorkspaceToWebView(wsX: Float, wsY: Float, webView: WebView): android.graphics.PointF {
        val wsLoc = IntArray(2)
        val wvLoc = IntArray(2)
        splitWorkspace.getLocationOnScreen(wsLoc)
        webView.getLocationOnScreen(wvLoc)
        val localX = wsX + wsLoc[0] - wvLoc[0]
        val localY = wsY + wsLoc[1] - wvLoc[1]
        return android.graphics.PointF(localX, localY)
    }

    private fun flushPendingNativeClicks() {
        if (pendingClickRunnables.isNotEmpty()) {
            for (r in pendingClickRunnables) {
                handler.removeCallbacks(r)
            }
            pendingClickRunnables.clear()
        }
        val downWv = activeDownWebView
        if (downWv != null) {
            activeDownWebView = null
            val downTime = activeDownTime
            activeDownTime = 0L
            if (downWv.isAttachedToWindow) {
                val upTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L)
                dispatchFingerTouchEvent(
                    webView = downWv,
                    downTime = downTime,
                    eventTime = upTime,
                    action = MotionEvent.ACTION_UP,
                    x = activeDownX,
                    y = activeDownY,
                    pressure = 0f
                )
            }
        }
    }

    private fun exitOtherPaneHover(webView: CanvaWebView, eventTime: Long) {
        val prev = lastHoverWebView
        if (hasEnteredHover && prev != null && prev !== webView && prev.isAttachedToWindow) {
            val prevLocal = mapWorkspaceToWebView(cursorX, cursorY, prev)
            dispatchHoverToWebView(prev, eventTime, MotionEvent.ACTION_HOVER_EXIT, prevLocal.x, prevLocal.y)
            hasEnteredHover = false
            lastHoverWebView = null
        }
    }

    private fun enterHoverAfterTouch(webView: CanvaWebView, x: Float, y: Float, eventTime: Long) {
        dispatchHoverToWebView(webView, eventTime, MotionEvent.ACTION_HOVER_ENTER, x, y)
        hasEnteredHover = true
        lastHoverWebView = webView
    }

    private fun scheduleModifierClickFallback(
        webView: CanvaWebView,
        nx: Float,
        ny: Float,
        clickCount: Int,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean
    ) {
        webView.postDelayed({
            if (!webView.isAttachedToWindow) return@postDelayed
            val js = String.format(
                Locale.US,
                "(function(){var now=Date.now(),t=window.__canvaliteLastTrustedClickWithModTs||0;if(t>now-100)return 'trusted';if(window.__canvaliteMouseLeftClick)return window.__canvaliteMouseLeftClick(%.5f,%.5f,%d,%b,%b,%b);return 'nohook';})();",
                nx, ny, clickCount, ctrl, shift, alt
            )
            webView.evaluateJavascript(js, null)
        }, 24L)
    }

    private fun dispatchFingerTouchEvent(
        webView: CanvaWebView,
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        pressure: Float
    ): Boolean {
        if (!webView.isAttachedToWindow) return false
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                this.pressure = pressure
                this.size = if (pressure > 0f) 1f else 0f
            }
        )
        val ev = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            effectiveMetaState(),
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        return try {
            webView.dispatchTouchEvent(ev)
        } finally {
            ev.recycle()
        }
    }

    private fun dispatchHoverToWebView(
        webView: CanvaWebView,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ) {
        if (!webView.isAttachedToWindow) return
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x; this.y = y; pressure = 0f; size = 1f
            }
        )
        val ev = MotionEvent.obtain(
            eventTime, eventTime, action, 1, props, coords,
            effectiveMetaState(), 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        try {
            webView.onHoverEvent(ev)
        } finally {
            ev.recycle()
        }
    }

    private fun syncOverlay() {
        cursorOverlay.updateState(
            x = cursorX,
            y = cursorY,
            visible = inputMode != InputMode.TOUCH && inputMode != InputMode.OTG,
            isDragLocked = dragLocked,
            modifiers = modifiers.activeLabels()
        )
    }
}
