package com.droiddesktop.launcher.ime

import android.content.Context
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.KeyboardTab
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.OverlayLifecycleOwner
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Decoupled key/hardware dispatch callback implemented by the host shell so the IME overlay
 * has no direct dependency on the local shell daemon or system controller internals.
 */
interface KeyboardKeyDispatcher {
    fun injectKeyEvent(keyCode: Int, action: Int, metaState: Int)
    fun adjustVolume(direction: Int) // -1, +1, or 0 for mute toggle
    fun adjustBrightness(delta: Float)
}

/**
 * Draggable, resizable Liquid Glass Full 100% ANSI + Multimedia floating keyboard overlay.
 *
 * Shown strictly on demand via [setVisible]. While visible, reports its live screen [PixelRect]
 * via [onBoundsChanged] so the full-screen trackpad delegates direct finger touches natively
 * inside the keyboard; reports `null` whenever hidden or destroyed.
 */
class FloatingFullKeyboardOverlay(
    private val context: Context,
    private val dispatcher: KeyboardKeyDispatcher,
    private val onBoundsChanged: (PixelRect?) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
    private val onScaleSelectedPersist: (KeyboardScale) -> Unit = {}
) {

    private companion object {
        const val INITIAL_REPEAT_DELAY_MS = 420L
        const val REPEAT_INTERVAL_MS = 55L
        const val BRIGHTNESS_STEP = 0.08f
        const val BLUR_BEHIND_RADIUS_PX = 26
        const val BOTTOM_TASKBAR_CLEARANCE_DP = 48f
        const val MIN_HEIGHT_SIMPLE_DP = 168f
        const val MIN_HEIGHT_DP = 186f
        const val MIN_WIDTH_DP = 280f
        const val MAX_HEIGHT_FRACTION = 0.62f
        const val HEADER_DRAG_HEIGHT_DP = 30f
        const val HEADER_CONTROLS_FIXED_DP = 73f
        const val HEADER_CONTROLS_TEXT_DP = 102f
        const val HEADER_MIN_DRAG_ZONE_DP = 36f
    }

    private inner class KeyboardDragHostLayout(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var dragStartRawX = 0f
        private var dragStartRawY = 0f
        private var dragStartWinX = 0
        private var dragStartWinY = 0
        private var isDragging = false
        private var inHeaderDragZone = false

        private fun resetDragState() {
            inHeaderDragZone = false
            isDragging = false
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            val density = context.resources.displayMetrics.density
            val headerDragBottomPx = HEADER_DRAG_HEIGHT_DP * density
            val fontFactor = context.resources.configuration.fontScale.coerceIn(1f, 1.5f)
            val controlsReservePx = HEADER_CONTROLS_FIXED_DP * density +
                HEADER_CONTROLS_TEXT_DP * density * fontFactor
            val maxDragX = (width - controlsReservePx).coerceAtLeast(HEADER_MIN_DRAG_ZONE_DP * density)

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val insideHeader = ev.y in 0f..headerDragBottomPx && ev.x in 0f..maxDragX
                    if (insideHeader) {
                        val params = this@FloatingFullKeyboardOverlay.layoutParams
                        dragStartRawX = ev.rawX
                        dragStartRawY = ev.rawY
                        dragStartWinX = params?.x ?: 0
                        dragStartWinY = params?.y ?: 0
                        inHeaderDragZone = true
                        isDragging = false
                    } else {
                        resetDragState()
                    }
                    return false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (inHeaderDragZone && !isDragging) {
                        val dist = hypot(ev.rawX - dragStartRawX, ev.rawY - dragStartRawY)
                        if (dist > touchSlop) {
                            isDragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            return true
                        }
                    }
                    return false
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resetDragState()
                    return false
                }

                else -> return false
            }
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Claim non-clickable header touches so subsequent ACTION_MOVE events reach us.
                    return inHeaderDragZone
                }

                MotionEvent.ACTION_MOVE -> {
                    if (inHeaderDragZone && !isDragging) {
                        val dist = hypot(ev.rawX - dragStartRawX, ev.rawY - dragStartRawY)
                        if (dist > touchSlop) {
                            isDragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    if (!isDragging) return super.onTouchEvent(ev)
                    val targetX = dragStartWinX + (ev.rawX - dragStartRawX).roundToInt()
                    val targetY = dragStartWinY + (ev.rawY - dragStartRawY).roundToInt()
                    moveTo(targetX, targetY)
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val handled = isDragging || inHeaderDragZone
                    resetDragState()
                    return if (handled) true else super.onTouchEvent(ev)
                }

                else -> return if (isDragging) true else super.onTouchEvent(ev)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var hostContainer: FrameLayout? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastReportedBounds: PixelRect? = null
    private var lastWidthPx: Int = 0
    private var lastHeightPx: Int = 0

    private var hasCustomPosition = false
    private var savedX = 0
    private var savedY = 0

    private var currentScale by mutableStateOf(KeyboardScale.STANDARD)
    private var modifierState by mutableStateOf(KeyboardModifierState())

    // Tracks physically pressed modifier key IDs to support both one-shot taps and multi-touch chords.
    private val heldModifierIds = LinkedHashSet<String>()
    private val chordUsedModifiers = LinkedHashSet<String>()

    @Volatile
    private var visible = false

    val isVisible: Boolean
        get() = visible

    fun setVisible(visible: Boolean) {
        runOnMain {
            if (visible == this.visible) return@runOnMain
            if (visible) {
                attachOverlay()
                if (this.visible) {
                    onVisibilityChanged(true)
                }
            } else {
                detachOverlay()
                onVisibilityChanged(false)
            }
        }
    }

    fun updateScale(scale: KeyboardScale) {
        runOnMain {
            if (currentScale == scale && layoutParams == null) return@runOnMain
            currentScale = scale
            val params = layoutParams ?: return@runOnMain
            val host = hostContainer ?: return@runOnMain
            val (screenW, screenH) = currentScreenSize()
            val prevBottom = params.y + params.height
            val prevCenterX = params.x + params.width / 2
            val (newW, newH) = computeWindowSize(screenW, screenH, scale)
            params.width = newW
            params.height = newH
            val clamped = clampPosition(
                x = prevCenterX - newW / 2,
                y = prevBottom - newH,
                width = newW,
                height = newH,
                screenW = screenW,
                screenH = screenH
            )
            params.x = clamped.first
            params.y = clamped.second
            savedX = params.x
            savedY = params.y
            lastWidthPx = newW
            lastHeightPx = newH
            runCatching { windowManager.updateViewLayout(host, params) }
            emitBounds(params.x, params.y, newW, newH)
        }
    }

    fun destroy() {
        runOnMain {
            detachOverlay()
        }
    }

    private fun attachOverlay() {
        val (screenW, screenH) = currentScreenSize()
        val (winW, winH) = computeWindowSize(screenW, screenH, currentScale)
        val density = context.resources.displayMetrics.density
        val navBarBottomPx = readNavBarBottomPx()
        val statusBarTopPx = readStatusBarInsetPx()
        val defaultX = ((screenW - winW) / 2).coerceAtLeast(0)
        val defaultY = (screenH - winH - navBarBottomPx - (BOTTOM_TASKBAR_CLEARANCE_DP * density).roundToInt())
            .coerceAtLeast(statusBarTopPx)
        val (startX, startY) = if (hasCustomPosition) {
            clampPosition(savedX, savedY, winW, winH, screenW, screenH)
        } else {
            defaultX to defaultY
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            } else {
                0
            }

        val params = WindowManager.LayoutParams(
            winW,
            winH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
            fitInsetsTypes = 0
            fitInsetsSides = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = BLUR_BEHIND_RADIUS_PX
            }
            title = "DroidDesktopFullKeyboard"
        }

        val owner = OverlayLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                DroidDesktopTheme {
                    FullKeyboardOverlayContent(
                        scale = currentScale,
                        modifierState = modifierState,
                        onScaleSelected = { preset ->
                            updateScale(preset)
                            onScaleSelectedPersist(preset)
                        },
                        onClose = { setVisible(false) },
                        onKeyDown = ::handleKeyDown,
                        onKeyRepeat = ::handleKeyRepeat,
                        onKeyUp = ::handleKeyUp,
                        onLayoutSizeChanged = { widthPx, heightPx ->
                            val currentParams = this@FloatingFullKeyboardOverlay.layoutParams ?: return@FullKeyboardOverlayContent
                            lastWidthPx = widthPx
                            lastHeightPx = heightPx
                            emitBounds(currentParams.x, currentParams.y, widthPx, heightPx)
                        }
                    )
                }
            }
        }
        val host = KeyboardDragHostLayout(context).apply {
            addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }

        owner.attachTo(host)
        val added = runCatching {
            windowManager.addView(host, params)
            true
        }.getOrDefault(false)

        if (!added) {
            owner.destroy()
            emitNullBounds()
            return
        }

        lifecycleOwner = owner
        hostContainer = host
        composeView = view
        layoutParams = params
        lastWidthPx = winW
        lastHeightPx = winH
        savedX = startX
        savedY = startY
        visible = true
        emitBounds(startX, startY, winW, winH)
    }

    private fun detachOverlay() {
        visible = false
        heldModifierIds.clear()
        chordUsedModifiers.clear()
        modifierState = modifierState.consumeOneShotModifiers()

        val host = hostContainer
        val owner = lifecycleOwner
        hostContainer = null
        composeView = null
        lifecycleOwner = null
        layoutParams = null

        emitNullBounds()

        if (host != null) {
            runCatching { windowManager.removeViewImmediate(host) }
        }
        owner?.destroy()
    }

    private fun moveTo(targetX: Int, targetY: Int) {
        val params = layoutParams ?: return
        val host = hostContainer ?: return
        val (screenW, screenH) = currentScreenSize()
        val width = if (lastWidthPx > 0) lastWidthPx else params.width
        val height = if (lastHeightPx > 0) lastHeightPx else params.height
        val (clampedX, clampedY) = clampPosition(
            x = targetX,
            y = targetY,
            width = width,
            height = height,
            screenW = screenW,
            screenH = screenH
        )
        if (clampedX == params.x && clampedY == params.y) return
        params.x = clampedX
        params.y = clampedY
        savedX = clampedX
        savedY = clampedY
        hasCustomPosition = true
        runCatching { windowManager.updateViewLayout(host, params) }
        emitBounds(clampedX, clampedY, width, height)
    }

    private fun handleKeyDown(spec: KeySpec) {
        if (spec.isModifier) {
            handleModifierDown(spec)
            return
        }
        dispatchNonModifierKey(spec, consumeOneShot = false)
        if (heldModifierIds.isNotEmpty()) {
            chordUsedModifiers.addAll(heldModifierIds)
        }
    }

    private fun handleKeyRepeat(spec: KeySpec) {
        if (spec.isModifier) return
        dispatchNonModifierKey(spec, consumeOneShot = false)
    }

    private fun handleKeyUp(spec: KeySpec) {
        if (spec.isModifier) {
            handleModifierUp(spec)
            return
        }
        if (spec.category != KeyCategory.MULTIMEDIA && heldModifierIds.isEmpty()) {
            modifierState = modifierState.consumeOneShotModifiers()
        }
    }

    private fun handleModifierDown(spec: KeySpec) {
        when (spec.keyCode) {
            KeyEvent.KEYCODE_CAPS_LOCK -> {
                modifierState = modifierState.copy(capsLock = !modifierState.capsLock)
            }
            KeyEvent.KEYCODE_NUM_LOCK -> {
                modifierState = modifierState.copy(numLock = !modifierState.numLock)
            }
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                heldModifierIds.add(spec.id)
                chordUsedModifiers.remove(spec.id)
                modifierState = modifierState.copy(shiftActive = !modifierState.shiftActive)
            }
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> {
                heldModifierIds.add(spec.id)
                chordUsedModifiers.remove(spec.id)
                modifierState = modifierState.copy(ctrlActive = !modifierState.ctrlActive)
            }
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> {
                heldModifierIds.add(spec.id)
                chordUsedModifiers.remove(spec.id)
                modifierState = modifierState.copy(altActive = !modifierState.altActive)
            }
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> {
                heldModifierIds.add(spec.id)
                chordUsedModifiers.remove(spec.id)
                modifierState = modifierState.copy(metaActive = !modifierState.metaActive)
            }
        }
    }

    private fun handleModifierUp(spec: KeySpec) {
        val wasHeld = heldModifierIds.remove(spec.id)
        val usedInChord = chordUsedModifiers.remove(spec.id)
        if (!wasHeld || !usedInChord) return

        // Release chorded modifier when finger lifts if no sibling key of the same type remains held.
        val hasSiblingShift = heldModifierIds.any { it == "lshift" || it == "rshift" }
        val hasSiblingCtrl = heldModifierIds.any { it == "lctrl" || it == "rctrl" }
        val hasSiblingAlt = heldModifierIds.any { it == "lalt" || it == "ralt" }
        val hasSiblingMeta = heldModifierIds.any { it == "lwin" || it == "rwin" }
        modifierState = when (spec.keyCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT ->
                modifierState.copy(shiftActive = hasSiblingShift)
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT ->
                modifierState.copy(ctrlActive = hasSiblingCtrl)
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT ->
                modifierState.copy(altActive = hasSiblingAlt)
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT ->
                modifierState.copy(metaActive = hasSiblingMeta)
            else -> modifierState
        }
    }

    private fun dispatchNonModifierKey(spec: KeySpec, consumeOneShot: Boolean) {
        val state = modifierState
        val metaState = state.metaStateMask()
        val resolvedKeyCode = state.resolveKeyCode(spec)

        when {
            spec.category == KeyCategory.MULTIMEDIA -> dispatchMultimediaKey(spec.keyCode)
            !state.hasCommandModifier && resolvedKeyCode == KeyEvent.KEYCODE_DEL -> {
                if (!ActiveInputConnectionBridge.deleteBackward()) {
                    injectKeyDownUp(resolvedKeyCode, metaState)
                }
            }
            !state.hasCommandModifier && resolvedKeyCode == KeyEvent.KEYCODE_FORWARD_DEL -> {
                if (!ActiveInputConnectionBridge.deleteForward()) {
                    injectKeyDownUp(resolvedKeyCode, metaState)
                }
            }
            !state.hasCommandModifier && !state.shiftActive && resolvedKeyCode == KeyEvent.KEYCODE_ENTER -> {
                if (!ActiveInputConnectionBridge.performEnter()) {
                    injectKeyDownUp(resolvedKeyCode, metaState)
                }
            }
            !state.hasCommandModifier -> {
                val text = state.resolveText(spec)
                if (text != null) {
                    if (!ActiveInputConnectionBridge.commitText(text)) {
                        injectKeyDownUp(resolvedKeyCode, metaState)
                    }
                } else {
                    injectKeyDownUp(resolvedKeyCode, metaState)
                }
            }
            else -> injectKeyDownUp(resolvedKeyCode, metaState)
        }

        if (consumeOneShot && heldModifierIds.isEmpty()) {
            modifierState = state.consumeOneShotModifiers()
        }
    }

    private fun dispatchMultimediaKey(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_MUTE -> runCatching { dispatcher.adjustVolume(0) }
                .onFailure { sendMediaKeyViaAudioManager(keyCode) }
            KeyEvent.KEYCODE_VOLUME_DOWN -> runCatching { dispatcher.adjustVolume(-1) }
                .onFailure { sendMediaKeyViaAudioManager(keyCode) }
            KeyEvent.KEYCODE_VOLUME_UP -> runCatching { dispatcher.adjustVolume(1) }
                .onFailure { sendMediaKeyViaAudioManager(keyCode) }
            KeyEvent.KEYCODE_BRIGHTNESS_DOWN -> runCatching { dispatcher.adjustBrightness(-BRIGHTNESS_STEP) }
                .onFailure { injectKeyDownUp(keyCode, 0) }
            KeyEvent.KEYCODE_BRIGHTNESS_UP -> runCatching { dispatcher.adjustBrightness(BRIGHTNESS_STEP) }
                .onFailure { injectKeyDownUp(keyCode, 0) }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (!sendMediaKeyViaAudioManager(keyCode)) {
                    injectKeyDownUp(keyCode, 0)
                }
            }
            else -> injectKeyDownUp(keyCode, 0)
        }
    }

    private fun sendMediaKeyViaAudioManager(keyCode: Int): Boolean {
        val manager = audioManager ?: return false
        return runCatching {
            val now = SystemClock.uptimeMillis()
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            true
        }.getOrDefault(false)
    }

    private fun injectKeyDownUp(keyCode: Int, metaState: Int) {
        val dispatched = runCatching {
            dispatcher.injectKeyEvent(keyCode, KeyEvent.ACTION_DOWN, metaState)
            dispatcher.injectKeyEvent(keyCode, KeyEvent.ACTION_UP, metaState)
            true
        }.getOrDefault(false)
        if (!dispatched) {
            val now = SystemClock.uptimeMillis()
            ActiveInputConnectionBridge.sendKeyEvent(
                KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
            )
            ActiveInputConnectionBridge.sendKeyEvent(
                KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState)
            )
        }
    }

    private fun emitBounds(x: Int, y: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val rect = PixelRect(x, y, x + width, y + height)
        if (rect != lastReportedBounds) {
            lastReportedBounds = rect
            onBoundsChanged(rect)
        }
    }

    private fun emitNullBounds() {
        if (lastReportedBounds != null) {
            lastReportedBounds = null
            onBoundsChanged(null)
        }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        val bounds = windowManager.currentWindowMetrics.bounds
        return bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
    }

    private fun computeWindowSize(screenW: Int, screenH: Int, scale: KeyboardScale): Pair<Int, Int> {
        val density = context.resources.displayMetrics.density
        val minW = (MIN_WIDTH_DP * density).roundToInt().coerceAtMost(screenW)
        val minHeightDp = if (scale == KeyboardScale.COMPACT) MIN_HEIGHT_SIMPLE_DP else MIN_HEIGHT_DP
        val minH = (minHeightDp * density).roundToInt().coerceAtMost(screenH)
        val maxH = (screenH * MAX_HEIGHT_FRACTION).roundToInt().coerceAtLeast(minH)
        val widthFraction = scale.widthFraction.coerceIn(0.75f, 0.98f)
        val heightFraction = (scale.heightFraction * 0.88f).coerceIn(0.22f, 0.40f)
        val width = (screenW * widthFraction).roundToInt().coerceIn(minW, screenW)
        val height = (screenH * heightFraction).roundToInt().coerceIn(minH, maxH)
        return width to height
    }

    private fun readStatusBarInsetPx(): Int {
        val inset = runCatching {
            windowManager.currentWindowMetrics.windowInsets
                .getInsets(WindowInsets.Type.statusBars())
                .top
        }.getOrDefault(0)
        if (inset > 0) return inset
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) {
            runCatching { context.resources.getDimensionPixelSize(resId) }.getOrDefault(0)
        } else {
            0
        }
    }

    private fun readNavBarBottomPx(): Int =
        com.droiddesktop.launcher.ui.FloatingTaskbarOverlay
            .readSystemNavBarBottomPx(context, windowManager)

    private fun clampPosition(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        screenW: Int,
        screenH: Int
    ): Pair<Int, Int> {
        val minY = readStatusBarInsetPx().coerceIn(0, (screenH - height).coerceAtLeast(0))
        val maxX = (screenW - width).coerceAtLeast(0)
        val maxY = (screenH - height - readNavBarBottomPx()).coerceAtLeast(minY)
        return x.coerceIn(0, maxX) to y.coerceIn(minY, maxY)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    @Composable
    private fun FullKeyboardOverlayContent(
        scale: KeyboardScale,
        modifierState: KeyboardModifierState,
        onScaleSelected: (KeyboardScale) -> Unit,
        onClose: () -> Unit,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit,
        onLayoutSizeChanged: (Int, Int) -> Unit
    ) {
        val shape = RoundedCornerShape(16.dp)
        val shellBrush = Brush.verticalGradient(
            colors = listOf(
                Color(0xD80A1729),
                Color(0xE0071120)
            )
        )
        val borderBrush = Brush.verticalGradient(
            colors = listOf(
                GlassPalette.GlassBorderHighlight,
                GlassPalette.GlassBorderSubtle,
                Color(0x2272E8FF)
            )
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coordinates ->
                    onLayoutSizeChanged(coordinates.size.width, coordinates.size.height)
                }
                .clip(shape)
                .background(shellBrush)
                .border(width = 1.dp, brush = borderBrush, shape = shape)
                .padding(horizontal = 5.dp, vertical = 4.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                KeyboardHeaderBar(
                    scale = scale,
                    modifierState = modifierState,
                    onScaleSelected = onScaleSelected,
                    onClose = onClose
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val constraintsMaxWidth = maxWidth
                    val constraintsMaxHeight = maxHeight

                    when (scale) {
                        KeyboardScale.COMPACT -> {
                            val keyGapDp = if (constraintsMaxWidth < 520.dp) 2.5.dp else 3.5.dp
                            val rowGapDp = if (constraintsMaxHeight < 180.dp) 2.5.dp else 3.5.dp
                            val approxUnitDp = constraintsMaxWidth / FullKeyboardLayoutModel.SIMPLE_BLOCK_UNITS
                            val rowHeight = ((constraintsMaxHeight - rowGapDp * 4) / 5f).coerceAtLeast(18.dp)
                            val baseFontSp = (approxUnitDp.value * 0.34f).coerceIn(8.0f, 14.5f).sp
                            val smallFontSp = (approxUnitDp.value * 0.24f).coerceIn(6.5f, 11.0f).sp

                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(rowGapDp)
                            ) {
                                FullKeyboardLayoutModel.simpleRows.forEach { row ->
                                    KeyRow(
                                        row = row,
                                        modifierState = modifierState,
                                        keyGapDp = keyGapDp,
                                        baseFontSp = baseFontSp,
                                        smallFontSp = smallFontSp,
                                        approxUnitDp = approxUnitDp,
                                        rowHeight = rowHeight,
                                        onKeyDown = onKeyDown,
                                        onKeyRepeat = onKeyRepeat,
                                        onKeyUp = onKeyUp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                    )
                                }
                            }
                        }

                        KeyboardScale.STANDARD -> {
                            val keyGapDp = if (constraintsMaxWidth < 520.dp) 1.5.dp else 2.25.dp
                            val clusterGapDp = if (constraintsMaxWidth < 520.dp) 3.dp else 5.5.dp
                            val rowGapDp = if (constraintsMaxHeight < 190.dp) 1.5.dp else 2.5.dp
                            val approxUnitDp =
                                (constraintsMaxWidth - clusterGapDp) / FullKeyboardLayoutModel.STANDARD_TOTAL_UNITS
                            val topRowHeight = ((constraintsMaxHeight - rowGapDp * 5) * 0.145f).coerceIn(15.dp, 32.dp)
                            val baseFontSp = (approxUnitDp.value * 0.32f).coerceIn(6.5f, 12.0f).sp
                            val smallFontSp = (approxUnitDp.value * 0.24f).coerceIn(5.4f, 9.5f).sp
                            val bodyHeight = (constraintsMaxHeight - topRowHeight - rowGapDp).coerceAtLeast(70.dp)
                            val bodyRowHeight = ((bodyHeight - rowGapDp * 4) / 5f).coerceAtLeast(13.dp)

                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(rowGapDp)
                            ) {
                                TopUtilityRow(
                                    keys = FullKeyboardLayoutModel.standardTopRow,
                                    modifierState = modifierState,
                                    keyGapDp = keyGapDp,
                                    fontSp = smallFontSp,
                                    approxUnitDp = approxUnitDp,
                                    rowHeight = topRowHeight,
                                    onKeyDown = onKeyDown,
                                    onKeyRepeat = onKeyRepeat,
                                    onKeyUp = onKeyUp
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(clusterGapDp)
                                ) {
                                    MainAnsiBlock(
                                        modifierState = modifierState,
                                        keyGapDp = keyGapDp,
                                        rowGapDp = rowGapDp,
                                        baseFontSp = baseFontSp,
                                        smallFontSp = smallFontSp,
                                        approxUnitDp = approxUnitDp,
                                        bodyRowHeight = bodyRowHeight,
                                        onKeyDown = onKeyDown,
                                        onKeyRepeat = onKeyRepeat,
                                        onKeyUp = onKeyUp,
                                        modifier = Modifier
                                            .weight(FullKeyboardLayoutModel.MAIN_BLOCK_UNITS)
                                            .fillMaxHeight()
                                    )
                                    NavClusterBlock(
                                        modifierState = modifierState,
                                        keyGapDp = keyGapDp,
                                        rowGapDp = rowGapDp,
                                        baseFontSp = baseFontSp,
                                        smallFontSp = smallFontSp,
                                        approxUnitDp = approxUnitDp,
                                        bodyRowHeight = bodyRowHeight,
                                        onKeyDown = onKeyDown,
                                        onKeyRepeat = onKeyRepeat,
                                        onKeyUp = onKeyUp,
                                        modifier = Modifier
                                            .weight(FullKeyboardLayoutModel.NAV_CLUSTER_UNITS)
                                            .fillMaxHeight()
                                    )
                                }
                            }
                        }

                        KeyboardScale.WIDE -> {
                            val keyGapDp = if (constraintsMaxWidth < 520.dp) 1.5.dp else 2.dp
                            val clusterGapDp = if (constraintsMaxWidth < 520.dp) 2.5.dp else 5.dp
                            val rowGapDp = if (constraintsMaxHeight < 190.dp) 1.5.dp else 2.5.dp
                            val approxUnitDp =
                                (constraintsMaxWidth - clusterGapDp * 2) / FullKeyboardLayoutModel.TOTAL_KEYBOARD_UNITS
                            val topRowHeight = ((constraintsMaxHeight - rowGapDp * 5) * 0.145f).coerceIn(15.dp, 32.dp)
                            val baseFontSp = (approxUnitDp.value * 0.32f).coerceIn(5.8f, 10.5f).sp
                            val smallFontSp = (approxUnitDp.value * 0.24f).coerceIn(5.0f, 8.2f).sp
                            val bodyHeight = (constraintsMaxHeight - topRowHeight - rowGapDp).coerceAtLeast(70.dp)
                            val bodyRowHeight = ((bodyHeight - rowGapDp * 4) / 5f).coerceAtLeast(13.dp)

                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(rowGapDp)
                            ) {
                                // Row 0: Function + System + 8 Multimedia keys
                                TopUtilityRow(
                                    keys = FullKeyboardLayoutModel.functionAndMediaRow,
                                    modifierState = modifierState,
                                    keyGapDp = keyGapDp,
                                    fontSp = smallFontSp,
                                    approxUnitDp = approxUnitDp,
                                    rowHeight = topRowHeight,
                                    onKeyDown = onKeyDown,
                                    onKeyRepeat = onKeyRepeat,
                                    onKeyUp = onKeyUp
                                )

                                // Lower 5 rows: Main ANSI block + Navigation Cluster + Full Numpad
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(clusterGapDp)
                                ) {
                                    MainAnsiBlock(
                                        modifierState = modifierState,
                                        keyGapDp = keyGapDp,
                                        rowGapDp = rowGapDp,
                                        baseFontSp = baseFontSp,
                                        smallFontSp = smallFontSp,
                                        approxUnitDp = approxUnitDp,
                                        bodyRowHeight = bodyRowHeight,
                                        onKeyDown = onKeyDown,
                                        onKeyRepeat = onKeyRepeat,
                                        onKeyUp = onKeyUp,
                                        modifier = Modifier
                                            .weight(FullKeyboardLayoutModel.MAIN_BLOCK_UNITS)
                                            .fillMaxHeight()
                                    )
                                    NavClusterBlock(
                                        modifierState = modifierState,
                                        keyGapDp = keyGapDp,
                                        rowGapDp = rowGapDp,
                                        baseFontSp = baseFontSp,
                                        smallFontSp = smallFontSp,
                                        approxUnitDp = approxUnitDp,
                                        bodyRowHeight = bodyRowHeight,
                                        onKeyDown = onKeyDown,
                                        onKeyRepeat = onKeyRepeat,
                                        onKeyUp = onKeyUp,
                                        modifier = Modifier
                                            .weight(FullKeyboardLayoutModel.NAV_CLUSTER_UNITS)
                                            .fillMaxHeight()
                                    )
                                    NumpadBlock(
                                        modifierState = modifierState,
                                        keyGapDp = keyGapDp,
                                        rowGapDp = rowGapDp,
                                        baseFontSp = baseFontSp,
                                        smallFontSp = smallFontSp,
                                        approxUnitDp = approxUnitDp,
                                        bodyRowHeight = bodyRowHeight,
                                        onKeyDown = onKeyDown,
                                        onKeyRepeat = onKeyRepeat,
                                        onKeyUp = onKeyUp,
                                        modifier = Modifier
                                            .weight(FullKeyboardLayoutModel.NUMPAD_UNITS)
                                            .fillMaxHeight()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TopUtilityRow(
        keys: List<KeySpec>,
        modifierState: KeyboardModifierState,
        keyGapDp: Dp,
        fontSp: TextUnit,
        approxUnitDp: Dp,
        rowHeight: Dp,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit
    ) {
        KeyRow(
            row = keys,
            modifierState = modifierState,
            keyGapDp = keyGapDp,
            baseFontSp = fontSp,
            smallFontSp = fontSp,
            approxUnitDp = approxUnitDp,
            rowHeight = rowHeight,
            onKeyDown = onKeyDown,
            onKeyRepeat = onKeyRepeat,
            onKeyUp = onKeyUp,
            modifier = Modifier
                .fillMaxWidth()
                .height(rowHeight)
        )
    }

    @Composable
    private fun KeyRow(
        row: List<KeySpec>,
        modifierState: KeyboardModifierState,
        keyGapDp: Dp,
        baseFontSp: TextUnit,
        smallFontSp: TextUnit,
        approxUnitDp: Dp,
        rowHeight: Dp,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit,
        modifier: Modifier = Modifier
    ) {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(keyGapDp)
        ) {
            row.forEach { spec ->
                KeyboardKeyCap(
                    spec = spec,
                    modifierState = modifierState,
                    keyGap = keyGapDp,
                    baseFontSize = baseFontSp,
                    smallFontSize = smallFontSp,
                    unitWidth = approxUnitDp * spec.weight,
                    rowHeight = rowHeight,
                    onKeyDown = onKeyDown,
                    onKeyRepeat = onKeyRepeat,
                    onKeyUp = onKeyUp,
                    modifier = Modifier
                        .weight(spec.weight)
                        .fillMaxHeight()
                )
            }
        }
    }

    @Composable
    private fun MainAnsiBlock(
        modifierState: KeyboardModifierState,
        keyGapDp: Dp,
        rowGapDp: Dp,
        baseFontSp: TextUnit,
        smallFontSp: TextUnit,
        approxUnitDp: Dp,
        bodyRowHeight: Dp,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit,
        modifier: Modifier = Modifier
    ) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(rowGapDp)
        ) {
            FullKeyboardLayoutModel.mainRows.forEach { row ->
                KeyRow(
                    row = row,
                    modifierState = modifierState,
                    keyGapDp = keyGapDp,
                    baseFontSp = baseFontSp,
                    smallFontSp = smallFontSp,
                    approxUnitDp = approxUnitDp,
                    rowHeight = bodyRowHeight,
                    onKeyDown = onKeyDown,
                    onKeyRepeat = onKeyRepeat,
                    onKeyUp = onKeyUp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }
        }
    }

    @Composable
    private fun NavClusterBlock(
        modifierState: KeyboardModifierState,
        keyGapDp: Dp,
        rowGapDp: Dp,
        baseFontSp: TextUnit,
        smallFontSp: TextUnit,
        approxUnitDp: Dp,
        bodyRowHeight: Dp,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit,
        modifier: Modifier = Modifier
    ) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(rowGapDp)
        ) {
            FullKeyboardLayoutModel.navClusterRows.forEach { row ->
                KeyRow(
                    row = row,
                    modifierState = modifierState,
                    keyGapDp = keyGapDp,
                    baseFontSp = smallFontSp,
                    smallFontSp = smallFontSp,
                    approxUnitDp = approxUnitDp,
                    rowHeight = bodyRowHeight,
                    onKeyDown = onKeyDown,
                    onKeyRepeat = onKeyRepeat,
                    onKeyUp = onKeyUp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }
            // Row 3 spacer matching physical 100% / TKL keyboard
            Spacer(modifier = Modifier.weight(1f))
            // Row 4: Arrow Up centered
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(keyGapDp)
            ) {
                Spacer(modifier = Modifier.weight(1f))
                KeyboardKeyCap(
                    spec = FullKeyboardLayoutModel.arrowUp,
                    modifierState = modifierState,
                    keyGap = keyGapDp,
                    baseFontSize = baseFontSp,
                    smallFontSize = smallFontSp,
                    unitWidth = approxUnitDp,
                    rowHeight = bodyRowHeight,
                    onKeyDown = onKeyDown,
                    onKeyRepeat = onKeyRepeat,
                    onKeyUp = onKeyUp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                Spacer(modifier = Modifier.weight(1f))
            }
            // Row 5: Left / Down / Right
            KeyRow(
                row = FullKeyboardLayoutModel.arrowRow,
                modifierState = modifierState,
                keyGapDp = keyGapDp,
                baseFontSp = baseFontSp,
                smallFontSp = smallFontSp,
                approxUnitDp = approxUnitDp,
                rowHeight = bodyRowHeight,
                onKeyDown = onKeyDown,
                onKeyRepeat = onKeyRepeat,
                onKeyUp = onKeyUp,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }

    @Composable
    private fun NumpadBlock(
        modifierState: KeyboardModifierState,
        keyGapDp: Dp,
        rowGapDp: Dp,
        baseFontSp: TextUnit,
        smallFontSp: TextUnit,
        approxUnitDp: Dp,
        bodyRowHeight: Dp,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit,
        modifier: Modifier = Modifier
    ) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(rowGapDp)
        ) {
            // Row 1: Num, /, *, -
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(keyGapDp)
            ) {
                FullKeyboardLayoutModel.numpadRow1.forEach { spec ->
                    KeyboardKeyCap(
                        spec = spec,
                        modifierState = modifierState,
                        keyGap = keyGapDp,
                        baseFontSize = if (spec.id == "num_lock") smallFontSp else baseFontSp,
                        smallFontSize = smallFontSp,
                        unitWidth = approxUnitDp,
                        rowHeight = bodyRowHeight,
                        onKeyDown = onKeyDown,
                        onKeyRepeat = onKeyRepeat,
                        onKeyUp = onKeyUp,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
            // Rows 2-3: 7 8 9 / 4 5 6 + tall +
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(2f),
                horizontalArrangement = Arrangement.spacedBy(keyGapDp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(3f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(rowGapDp)
                ) {
                    listOf(
                        FullKeyboardLayoutModel.numpadRow2,
                        FullKeyboardLayoutModel.numpadRow3
                    ).forEach { row ->
                        KeyRow(
                            row = row,
                            modifierState = modifierState,
                            keyGapDp = keyGapDp,
                            baseFontSp = baseFontSp,
                            smallFontSp = smallFontSp,
                            approxUnitDp = approxUnitDp,
                            rowHeight = bodyRowHeight,
                            onKeyDown = onKeyDown,
                            onKeyRepeat = onKeyRepeat,
                            onKeyUp = onKeyUp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
                KeyboardKeyCap(
                    spec = FullKeyboardLayoutModel.numpadPlus,
                    modifierState = modifierState,
                    keyGap = keyGapDp,
                    baseFontSize = baseFontSp,
                    smallFontSize = smallFontSp,
                    unitWidth = approxUnitDp,
                    rowHeight = bodyRowHeight * 2,
                    onKeyDown = onKeyDown,
                    onKeyRepeat = onKeyRepeat,
                    onKeyUp = onKeyUp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
            // Rows 4-5: 1 2 3 / 0 . + tall Enter
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(2f),
                horizontalArrangement = Arrangement.spacedBy(keyGapDp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(3f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(rowGapDp)
                ) {
                    KeyRow(
                        row = FullKeyboardLayoutModel.numpadRow4,
                        modifierState = modifierState,
                        keyGapDp = keyGapDp,
                        baseFontSp = baseFontSp,
                        smallFontSp = smallFontSp,
                        approxUnitDp = approxUnitDp,
                        rowHeight = bodyRowHeight,
                        onKeyDown = onKeyDown,
                        onKeyRepeat = onKeyRepeat,
                        onKeyUp = onKeyUp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    KeyRow(
                        row = FullKeyboardLayoutModel.numpadRow5,
                        modifierState = modifierState,
                        keyGapDp = keyGapDp,
                        baseFontSp = baseFontSp,
                        smallFontSp = smallFontSp,
                        approxUnitDp = approxUnitDp,
                        rowHeight = bodyRowHeight,
                        onKeyDown = onKeyDown,
                        onKeyRepeat = onKeyRepeat,
                        onKeyUp = onKeyUp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }
                KeyboardKeyCap(
                    spec = FullKeyboardLayoutModel.numpadEnter,
                    modifierState = modifierState,
                    keyGap = keyGapDp,
                    baseFontSize = smallFontSp,
                    smallFontSize = smallFontSp,
                    unitWidth = approxUnitDp,
                    rowHeight = bodyRowHeight * 2,
                    onKeyDown = onKeyDown,
                    onKeyRepeat = onKeyRepeat,
                    onKeyUp = onKeyUp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }

    @Composable
    private fun KeyboardHeaderBar(
        scale: KeyboardScale,
        modifierState: KeyboardModifierState,
        onScaleSelected: (KeyboardScale) -> Unit,
        onClose: () -> Unit
    ) {
        val headerTitle = when (scale) {
            KeyboardScale.COMPACT -> "Simple Keyboard"
            KeyboardScale.STANDARD -> "Standar Keyboard"
            KeyboardScale.WIDE -> "Full Keyboard"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x3D12263F))
                .border(0.65.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(8.dp))
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.DragIndicator,
                contentDescription = "Drag keyboard",
                tint = GlassPalette.TextMuted,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = headerTitle,
                color = GlassPalette.TextPrimary,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            // Active modifier indicator pills
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (modifierState.shiftActive) ModifierPill("SHIFT", GlassPalette.PrismCyan)
                if (modifierState.capsLock) ModifierPill("CAPS", GlassPalette.PrismEmerald)
                if (modifierState.ctrlActive) ModifierPill("CTRL", GlassPalette.PrismViolet)
                if (modifierState.altActive) ModifierPill("ALT", GlassPalette.PrismAmber)
                if (modifierState.metaActive) ModifierPill("WIN", GlassPalette.PrismBlue)
                if (scale == KeyboardScale.WIDE) {
                    ModifierPill(
                        label = "NUM",
                        accent = if (modifierState.numLock) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
                        dim = !modifierState.numLock
                    )
                }
            }

            // Scale switcher pills
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0x40070C17))
                    .border(0.5.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(6.dp))
                    .padding(1.dp),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KeyboardScale.entries.forEach { preset ->
                    val selected = preset == scale
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.5.dp))
                            .background(if (selected) Color(0x5572E8FF) else Color.Transparent)
                            .border(
                                width = if (selected) 0.6.dp else 0.dp,
                                color = if (selected) GlassPalette.PrismCyan else Color.Transparent,
                                shape = RoundedCornerShape(4.5.dp)
                            )
                            .clickable { onScaleSelected(preset) }
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = preset.displayName,
                            color = if (selected) GlassPalette.TextPrimary else GlassPalette.TextSecondary,
                            fontSize = 8.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Close button
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Color(0x44FF6B8A))
                    .border(0.65.dp, Color(0x88FF6B8A), CircleShape)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close keyboard",
                    tint = GlassPalette.TextPrimary,
                    modifier = Modifier.size(11.dp)
                )
            }
        }
    }

    @Composable
    private fun ModifierPill(label: String, accent: Color, dim: Boolean = false) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(if (dim) Color(0x280B1828) else accent.copy(alpha = 0.24f))
                .border(
                    width = 0.65.dp,
                    color = if (dim) Color(0x44A7C0D8) else accent.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(5.dp)
                )
                .padding(horizontal = 4.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (dim) GlassPalette.TextMuted else GlassPalette.TextPrimary,
                fontSize = 7.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    @Composable
    private fun KeyboardKeyCap(
        spec: KeySpec,
        modifierState: KeyboardModifierState,
        keyGap: Dp,
        baseFontSize: TextUnit,
        smallFontSize: TextUnit,
        unitWidth: Dp,
        rowHeight: Dp,
        onKeyDown: (KeySpec) -> Unit,
        onKeyRepeat: (KeySpec) -> Unit,
        onKeyUp: (KeySpec) -> Unit,
        modifier: Modifier = Modifier
    ) {
        val coroutineScope = rememberCoroutineScope()
        var isPressed by remember(spec.id) { mutableStateOf(false) }

        val currentOnKeyDown by rememberUpdatedState(onKeyDown)
        val currentOnKeyRepeat by rememberUpdatedState(onKeyRepeat)
        val currentOnKeyUp by rememberUpdatedState(onKeyUp)
        val repeatable = remember(spec.id) { FullKeyboardLayoutModel.isRepeatable(spec) }

        val isActiveModifier = isModifierKeyActive(spec, modifierState)
        val accentColor = when {
            spec.keyCode == KeyEvent.KEYCODE_CAPS_LOCK || spec.keyCode == KeyEvent.KEYCODE_NUM_LOCK ->
                GlassPalette.PrismEmerald
            spec.keyCode == KeyEvent.KEYCODE_CTRL_LEFT || spec.keyCode == KeyEvent.KEYCODE_CTRL_RIGHT ->
                GlassPalette.PrismViolet
            spec.keyCode == KeyEvent.KEYCODE_ALT_LEFT || spec.keyCode == KeyEvent.KEYCODE_ALT_RIGHT ->
                GlassPalette.PrismAmber
            spec.keyCode == KeyEvent.KEYCODE_META_LEFT || spec.keyCode == KeyEvent.KEYCODE_META_RIGHT ->
                GlassPalette.PrismBlue
            else -> GlassPalette.PrismCyan
        }

        val bgColor = when {
            isPressed -> accentColor.copy(alpha = 0.42f)
            isActiveModifier -> accentColor.copy(alpha = 0.28f)
            spec.category == KeyCategory.MULTIMEDIA -> Color(0x521C2545)
            spec.category == KeyCategory.MODIFIER -> Color(0x62152E4D)
            spec.category == KeyCategory.FUNCTION -> Color(0x4F0F233A)
            spec.category == KeyCategory.NAVIGATION -> Color(0x58112842)
            spec.category == KeyCategory.SYSTEM -> Color(0x5C142B47)
            else -> Color(0x5412263F)
        }
        val borderColor = when {
            isPressed -> GlassPalette.TextPrimary.copy(alpha = 0.9f)
            isActiveModifier -> accentColor.copy(alpha = 0.92f)
            spec.category == KeyCategory.MULTIMEDIA -> Color(0x55A78BFA)
            else -> GlassPalette.GlassBorderSubtle
        }
        val cornerRadius = if (rowHeight < 26.dp) 4.dp else 6.dp
        val shape = RoundedCornerShape(cornerRadius)
        val icon = keyIconFor(spec.keyCode)

        val resolvedPrimaryLabel = resolvePrimaryLabel(spec, modifierState)
        val resolvedSecondaryLabel = resolveSecondaryLabel(spec, modifierState)
        val showSecondary = resolvedSecondaryLabel != null && rowHeight >= 28.dp && unitWidth >= 22.dp

        Box(
            modifier = modifier
                .graphicsLayer {
                    scaleX = if (isPressed) 0.94f else 1f
                    scaleY = if (isPressed) 0.94f else 1f
                }
                .clip(shape)
                .background(bgColor)
                .border(
                    width = if (isPressed || isActiveModifier) 1.dp else 0.6.dp,
                    color = borderColor,
                    shape = shape
                )
                .pointerInput(spec.id, repeatable) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        isPressed = true
                        currentOnKeyDown(spec)
                        var repeatJob: Job? = null
                        if (repeatable) {
                            repeatJob = coroutineScope.launch {
                                delay(INITIAL_REPEAT_DELAY_MS)
                                while (isActive) {
                                    currentOnKeyRepeat(spec)
                                    delay(REPEAT_INTERVAL_MS)
                                }
                            }
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed) break
                            }
                        } finally {
                            repeatJob?.cancel()
                            isPressed = false
                            currentOnKeyUp(spec)
                        }
                    }
                }
                .padding(horizontal = if (keyGap < 2.dp) 1.dp else 2.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center
        ) {
            if (icon != null && shouldUseIconOnly(spec, unitWidth)) {
                Icon(
                    imageVector = icon,
                    contentDescription = spec.label,
                    tint = if (spec.category == KeyCategory.MULTIMEDIA) {
                        GlassPalette.PrismCyan
                    } else {
                        GlassPalette.TextPrimary
                    },
                    modifier = Modifier.size((minOf(unitWidth, rowHeight) * 0.56f).coerceIn(9.dp, 16.dp))
                )
            } else if (showSecondary) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = resolvedSecondaryLabel.orEmpty(),
                        color = GlassPalette.TextMuted,
                        fontSize = (smallFontSize.value * 0.85f).coerceAtLeast(5.2f).sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = resolvedPrimaryLabel,
                        color = GlassPalette.TextPrimary,
                        fontSize = baseFontSize,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                Text(
                    text = resolvedPrimaryLabel,
                    color = if (isActiveModifier) accentColor else GlassPalette.TextPrimary,
                    fontSize = compactFontFor(spec, unitWidth, baseFontSize, smallFontSize),
                    fontWeight = if (spec.isModifier || isActiveModifier) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    private fun isModifierKeyActive(spec: KeySpec, state: KeyboardModifierState): Boolean =
        when (spec.keyCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> state.shiftActive
            KeyEvent.KEYCODE_CAPS_LOCK -> state.capsLock
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> state.ctrlActive
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> state.altActive
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> state.metaActive
            KeyEvent.KEYCODE_NUM_LOCK -> state.numLock
            else -> false
        }

    private fun resolvePrimaryLabel(spec: KeySpec, state: KeyboardModifierState): String {
        if (spec.category == KeyCategory.NUMPAD && !state.numLock && spec.shiftedLabel != null) {
            return spec.shiftedLabel
        }
        val commit = spec.commitText
        if (spec.category == KeyCategory.ALPHA && commit != null && commit.length == 1 && commit[0].isLetter()) {
            return if (state.shiftActive xor state.capsLock) spec.label.uppercase() else spec.label.lowercase()
        }
        if (spec.category == KeyCategory.ALPHA && state.shiftActive && spec.shiftedLabel != null) {
            return spec.shiftedLabel
        }
        return when (spec.id) {
            "lshift", "rshift" -> "Shift"
            "lctrl", "rctrl" -> "Ctrl"
            "lalt", "ralt" -> "Alt"
            "media_play_pause" -> "Play"
            "media_bright_down" -> "Br-"
            "media_bright_up" -> "Br+"
            else -> spec.label
        }
    }

    private fun resolveSecondaryLabel(spec: KeySpec, state: KeyboardModifierState): String? {
        if (spec.category == KeyCategory.NUMPAD && spec.shiftedLabel != null) {
            return if (state.numLock) spec.shiftedLabel else spec.label
        }
        if (spec.category == KeyCategory.ALPHA && spec.shiftedLabel != null) {
            return if (state.shiftActive) spec.label else spec.shiftedLabel
        }
        return null
    }

    private fun compactFontFor(
        spec: KeySpec,
        unitWidth: Dp,
        baseFontSize: TextUnit,
        smallFontSize: TextUnit
    ): TextUnit {
        val labelLen = spec.label.length
        return when {
            labelLen >= 5 || spec.category == KeyCategory.FUNCTION || spec.category == KeyCategory.SYSTEM ->
                smallFontSize
            unitWidth < 20.dp && labelLen >= 3 ->
                (smallFontSize.value * 0.88f).coerceAtLeast(5.2f).sp
            else -> baseFontSize
        }
    }

    private fun shouldUseIconOnly(spec: KeySpec, unitWidth: Dp): Boolean = when (spec.keyCode) {
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
        KeyEvent.KEYCODE_BRIGHTNESS_UP,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT -> true
        KeyEvent.KEYCODE_DEL,
        KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER -> unitWidth < 34.dp
        else -> false
    }

    private fun keyIconFor(keyCode: Int): ImageVector? = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_MUTE -> Icons.AutoMirrored.Rounded.VolumeOff
        KeyEvent.KEYCODE_VOLUME_DOWN -> Icons.AutoMirrored.Rounded.VolumeDown
        KeyEvent.KEYCODE_VOLUME_UP -> Icons.AutoMirrored.Rounded.VolumeUp
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Icons.Rounded.SkipPrevious
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> Icons.Rounded.PlayArrow
        KeyEvent.KEYCODE_MEDIA_NEXT -> Icons.Rounded.SkipNext
        KeyEvent.KEYCODE_BRIGHTNESS_DOWN -> Icons.Rounded.BrightnessLow
        KeyEvent.KEYCODE_BRIGHTNESS_UP -> Icons.Rounded.BrightnessHigh
        KeyEvent.KEYCODE_DPAD_UP -> Icons.Rounded.KeyboardArrowUp
        KeyEvent.KEYCODE_DPAD_DOWN -> Icons.Rounded.KeyboardArrowDown
        KeyEvent.KEYCODE_DPAD_LEFT -> Icons.AutoMirrored.Rounded.KeyboardArrowLeft
        KeyEvent.KEYCODE_DPAD_RIGHT -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
        KeyEvent.KEYCODE_DEL -> Icons.AutoMirrored.Rounded.Backspace
        KeyEvent.KEYCODE_TAB -> Icons.AutoMirrored.Rounded.KeyboardTab
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Icons.AutoMirrored.Rounded.KeyboardReturn
        else -> null
    }
}
