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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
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
import com.droiddesktop.launcher.core.DisplayInsetsReader
import com.droiddesktop.launcher.tiling.GhostFrameOverlay
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.ResizeEdge
import com.droiddesktop.launcher.tiling.ResizeMath
import com.droiddesktop.launcher.tiling.SystemSafeInsets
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
 * Screen-space resize handle strip exposed for trackpad cursor hit-testing on the keyboard.
 */
data class KeyboardResizeHandle(
    val edge: ResizeEdge,
    val rect: PixelRect
)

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
 * Draggable, freeform-resizable Liquid Glass Full 100% ANSI + Multimedia floating keyboard overlay.
 *
 * Respects all four system bar / cutout edges via [KeyboardBoundsMath] so `WIDE` Full Keyboard
 * never overflows behind landscape navigation bars, drives move & resize via [GhostFrameOverlay]
 * with a single `updateViewLayout()` commit on release, and exposes corner/edge resize handles
 * for both direct touch and trackpad double-arrow cursor scaling.
 */
class FloatingFullKeyboardOverlay(
    private val context: Context,
    private val dispatcher: KeyboardKeyDispatcher,
    private val onBoundsChanged: (PixelRect?) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
    private val onScaleSelectedPersist: (KeyboardScale) -> Unit = {},
    private val ghostFrameOverlay: GhostFrameOverlay? = null,
    private val onResizeHandlesChanged: (List<KeyboardResizeHandle>, PixelRect?) -> Unit = { _, _ -> },
    private val onCustomSizeRatioPersisted: (Float?, Float?) -> Unit = { _, _ -> }
) {

    private companion object {
        const val INITIAL_REPEAT_DELAY_MS = 420L
        const val REPEAT_INTERVAL_MS = 55L
        const val BRIGHTNESS_STEP = 0.08f
        const val BOTTOM_TASKBAR_CLEARANCE_DP = 48f
        const val HEADER_DRAG_HEIGHT_DP = 30f
        const val HEADER_CONTROLS_FIXED_DP = 73f
        const val HEADER_CONTROLS_TEXT_DP = 102f
        const val HEADER_MIN_DRAG_ZONE_DP = 36f
        const val RESIZE_EDGE_DP = 12f
        const val RESIZE_CORNER_DP = 28f

        val SHELL_SHAPE = RoundedCornerShape(16.dp)
        val HEADER_SHAPE = RoundedCornerShape(8.dp)
        val SWITCHER_SHAPE = RoundedCornerShape(6.dp)
        val SWITCHER_PILL_SHAPE = RoundedCornerShape(4.5.dp)
        val MODIFIER_PILL_SHAPE = RoundedCornerShape(5.dp)
        val KEY_SHAPE_COMPACT = RoundedCornerShape(4.dp)
        val KEY_SHAPE_STANDARD = RoundedCornerShape(6.dp)

        val SHELL_BRUSH = Brush.verticalGradient(
            colors = listOf(
                Color(0xDC0A1729),
                Color(0xE8071120)
            )
        )
        val SHELL_BORDER_BRUSH = Brush.verticalGradient(
            colors = listOf(
                GlassPalette.GlassBorderHighlight,
                GlassPalette.GlassBorderSubtle,
                Color(0x2A72E8FF)
            )
        )
    }

    private inner class KeyboardDragHostLayout(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var dragStartRawX = 0f
        private var dragStartRawY = 0f
        private var initialBounds = PixelRect(0, 0, 0, 0)
        private var previewBounds = PixelRect(0, 0, 0, 0)
        private var isDragging = false
        private var inHeaderDragZone = false
        private var resizeEdge = ResizeEdge.NONE
        private var isResizing = false

        private fun resetGesture() {
            inHeaderDragZone = false
            isDragging = false
            resizeEdge = ResizeEdge.NONE
            isResizing = false
        }

        private fun computeHeaderControlsRect(winW: Int, winH: Int, density: Float): PixelRect {
            val fontFactor = context.resources.configuration.fontScale.coerceIn(1f, 1.5f)
            val controlsReservePx = (HEADER_CONTROLS_FIXED_DP * density +
                HEADER_CONTROLS_TEXT_DP * density * fontFactor).roundToInt()
            val headerBottom = (HEADER_DRAG_HEIGHT_DP * density).roundToInt().coerceAtMost(winH)
            val left = (winW - controlsReservePx).coerceAtLeast((HEADER_MIN_DRAG_ZONE_DP * density).roundToInt())
            return PixelRect(left, 0, winW, headerBottom)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            val density = context.resources.displayMetrics.density
            val params = this@FloatingFullKeyboardOverlay.layoutParams ?: return false
            val curW = if (lastWidthPx > 0) lastWidthPx else width.coerceAtLeast(params.width)
            val curH = if (lastHeightPx > 0) lastHeightPx else height.coerceAtLeast(params.height)
            val controlsRect = computeHeaderControlsRect(curW, curH, density)

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val localBounds = PixelRect(0, 0, curW, curH)
                    val edgePx = (RESIZE_EDGE_DP * density).roundToInt().coerceAtLeast(10)
                    val cornerPx = (RESIZE_CORNER_DP * density).roundToInt().coerceAtLeast(24)
                    val hitEdge = ResizeMath.hitTestResizeEdge(
                        x = ev.x,
                        y = ev.y,
                        bounds = localBounds,
                        edgeThicknessPx = edgePx,
                        cornerSizePx = cornerPx,
                        excludeRects = listOf(controlsRect)
                    )
                    if (hitEdge != ResizeEdge.NONE) {
                        dragStartRawX = ev.rawX
                        dragStartRawY = ev.rawY
                        initialBounds = PixelRect(params.x, params.y, params.x + curW, params.y + curH)
                        previewBounds = initialBounds
                        resizeEdge = hitEdge
                        isResizing = false
                        inHeaderDragZone = false
                        isDragging = false
                        return false
                    }

                    val headerDragBottomPx = HEADER_DRAG_HEIGHT_DP * density
                    val insideHeader = ev.y in 0f..headerDragBottomPx && ev.x in 0f..controlsRect.left.toFloat()
                    if (insideHeader) {
                        dragStartRawX = ev.rawX
                        dragStartRawY = ev.rawY
                        initialBounds = PixelRect(params.x, params.y, params.x + curW, params.y + curH)
                        previewBounds = initialBounds
                        inHeaderDragZone = true
                        isDragging = false
                        resizeEdge = ResizeEdge.NONE
                        isResizing = false
                    } else {
                        resetGesture()
                    }
                    return false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(ev.rawX - dragStartRawX, ev.rawY - dragStartRawY)
                    if (resizeEdge != ResizeEdge.NONE && !isResizing && dist > touchSlop * 0.5f) {
                        isResizing = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        ghostFrameOverlay?.show(
                            initialRect = initialBounds,
                            label = currentScale.displayName,
                            activeEdge = resizeEdge,
                            pointerX = ev.rawX,
                            pointerY = ev.rawY,
                            showTouchCursorBadge = true
                        )
                        return true
                    }
                    if (inHeaderDragZone && !isDragging && dist > touchSlop) {
                        isDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        ghostFrameOverlay?.show(
                            initialRect = initialBounds,
                            label = currentScale.displayName,
                            activeEdge = ResizeEdge.NONE,
                            pointerX = ev.rawX,
                            pointerY = ev.rawY,
                            showTouchCursorBadge = false
                        )
                        return true
                    }
                    return false
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isResizing || isDragging) {
                        commitGhostGesture(wasResize = isResizing)
                    }
                    resetGesture()
                    return false
                }

                else -> return false
            }
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    return inHeaderDragZone || resizeEdge != ResizeEdge.NONE
                }

                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(ev.rawX - dragStartRawX, ev.rawY - dragStartRawY)
                    if (resizeEdge != ResizeEdge.NONE && !isResizing && dist > touchSlop * 0.5f) {
                        isResizing = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        ghostFrameOverlay?.show(
                            initialRect = initialBounds,
                            label = currentScale.displayName,
                            activeEdge = resizeEdge,
                            pointerX = ev.rawX,
                            pointerY = ev.rawY,
                            showTouchCursorBadge = true
                        )
                    } else if (inHeaderDragZone && !isDragging && dist > touchSlop) {
                        isDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        ghostFrameOverlay?.show(
                            initialRect = initialBounds,
                            label = currentScale.displayName,
                            activeEdge = ResizeEdge.NONE,
                            pointerX = ev.rawX,
                            pointerY = ev.rawY,
                            showTouchCursorBadge = false
                        )
                    }

                    if (!isResizing && !isDragging) return super.onTouchEvent(ev)
                    val dx = (ev.rawX - dragStartRawX).roundToInt()
                    val dy = (ev.rawY - dragStartRawY).roundToInt()
                    val nextBounds = computeConstrainedDelta(initialBounds, resizeEdge, dx, dy)
                    previewBounds = nextBounds
                    if (ghostFrameOverlay != null) {
                        ghostFrameOverlay.update(
                            previewRect = nextBounds,
                            activeEdge = if (isResizing) resizeEdge else ResizeEdge.NONE,
                            pointerX = ev.rawX,
                            pointerY = ev.rawY
                        )
                    } else {
                        commitBoundsImmediate(nextBounds, persistRatio = isResizing)
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val active = isResizing || isDragging
                    val wasResize = isResizing
                    if (active) {
                        commitGhostGesture(wasResize)
                    }
                    val handled = active || inHeaderDragZone || resizeEdge != ResizeEdge.NONE
                    resetGesture()
                    return if (handled) true else super.onTouchEvent(ev)
                }

                else -> return if (isResizing || isDragging) true else super.onTouchEvent(ev)
            }
        }

        private fun commitGhostGesture(wasResize: Boolean) {
            ghostFrameOverlay?.hide()
            if (!previewBounds.isEmpty() && previewBounds != initialBounds) {
                commitBoundsImmediate(previewBounds, persistRatio = wasResize)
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
    private var cachedSafeInsets: SystemSafeInsets = DisplayInsetsReader.read(context, windowManager)

    private var customWidthRatio: Float? = null
    private var customHeightRatio: Float? = null

    private var hasCustomPosition = false
    private var savedX = 0
    private var savedY = 0

    // External trackpad cursor gesture state.
    private var extStartRawX = 0f
    private var extStartRawY = 0f
    private var extInitialBounds = PixelRect(0, 0, 0, 0)
    private var extPreviewBounds = PixelRect(0, 0, 0, 0)
    private var extResizeEdge = ResizeEdge.NONE
    private var extIsDragging = false

    private var currentScale by mutableStateOf(KeyboardScale.STANDARD)
    private var modifierState by mutableStateOf(KeyboardModifierState())

    // Tracks physically pressed modifier key IDs to support both one-shot taps and multi-touch chords.
    private val heldModifierIds = LinkedHashSet<String>()
    private val chordUsedModifiers = LinkedHashSet<String>()

    @Volatile
    private var visible = false

    val isVisible: Boolean
        get() = visible

    fun updateSafeInsets(insets: SystemSafeInsets) {
        runOnMain {
            if (cachedSafeInsets == insets) return@runOnMain
            cachedSafeInsets = insets
            val params = layoutParams ?: return@runOnMain
            val (screenW, screenH) = currentScreenSize()
            val density = context.resources.displayMetrics.density
            val cur = PixelRect(params.x, params.y, params.x + lastWidthPx, params.y + lastHeightPx)
            val clamped = KeyboardBoundsMath.clampBounds(cur, screenW, screenH, insets, currentScale, density)
            commitBoundsImmediate(clamped, persistRatio = false)
        }
    }

    fun setCustomSizeRatios(widthRatio: Float?, heightRatio: Float?) {
        runOnMain {
            val cleanW = widthRatio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.20f, 1.0f)
            val cleanH = heightRatio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.15f, KeyboardBoundsMath.MAX_HEIGHT_FRACTION)
            if (customWidthRatio == cleanW && customHeightRatio == cleanH) return@runOnMain
            customWidthRatio = cleanW
            customHeightRatio = cleanH
        }
    }

    fun beginExternalResize(edge: ResizeEdge, rawX: Float, rawY: Float) {
        runOnMain {
            val params = layoutParams ?: return@runOnMain
            extResizeEdge = edge
            extIsDragging = false
            extStartRawX = rawX
            extStartRawY = rawY
            extInitialBounds = PixelRect(params.x, params.y, params.x + lastWidthPx, params.y + lastHeightPx)
            extPreviewBounds = extInitialBounds
            ghostFrameOverlay?.show(
                initialRect = extInitialBounds,
                label = currentScale.displayName,
                activeEdge = edge,
                pointerX = rawX,
                pointerY = rawY,
                showTouchCursorBadge = false
            )
        }
    }

    fun updateExternalResize(edge: ResizeEdge, rawX: Float, rawY: Float) {
        runOnMain {
            if (extResizeEdge == ResizeEdge.NONE) return@runOnMain
            val dx = (rawX - extStartRawX).roundToInt()
            val dy = (rawY - extStartRawY).roundToInt()
            val next = computeConstrainedDelta(extInitialBounds, edge, dx, dy)
            extPreviewBounds = next
            if (ghostFrameOverlay != null) {
                ghostFrameOverlay.update(next, activeEdge = edge, pointerX = rawX, pointerY = rawY)
            } else {
                commitBoundsImmediate(next, persistRatio = true)
            }
        }
    }

    fun endExternalResize() {
        runOnMain {
            if (extResizeEdge == ResizeEdge.NONE) return@runOnMain
            ghostFrameOverlay?.hide()
            if (!extPreviewBounds.isEmpty() && extPreviewBounds != extInitialBounds) {
                commitBoundsImmediate(extPreviewBounds, persistRatio = true)
            }
            extResizeEdge = ResizeEdge.NONE
        }
    }

    fun beginExternalDrag(rawX: Float, rawY: Float) {
        runOnMain {
            val params = layoutParams ?: return@runOnMain
            extIsDragging = true
            extResizeEdge = ResizeEdge.NONE
            extStartRawX = rawX
            extStartRawY = rawY
            extInitialBounds = PixelRect(params.x, params.y, params.x + lastWidthPx, params.y + lastHeightPx)
            extPreviewBounds = extInitialBounds
            ghostFrameOverlay?.show(
                initialRect = extInitialBounds,
                label = currentScale.displayName,
                activeEdge = ResizeEdge.NONE,
                pointerX = rawX,
                pointerY = rawY,
                showTouchCursorBadge = false
            )
        }
    }

    fun updateExternalDrag(rawX: Float, rawY: Float) {
        runOnMain {
            if (!extIsDragging) return@runOnMain
            val dx = (rawX - extStartRawX).roundToInt()
            val dy = (rawY - extStartRawY).roundToInt()
            val next = computeConstrainedDelta(extInitialBounds, ResizeEdge.NONE, dx, dy)
            extPreviewBounds = next
            if (ghostFrameOverlay != null) {
                ghostFrameOverlay.update(next, activeEdge = ResizeEdge.NONE, pointerX = rawX, pointerY = rawY)
            } else {
                commitBoundsImmediate(next, persistRatio = false)
            }
        }
    }

    fun endExternalDrag() {
        runOnMain {
            if (!extIsDragging) return@runOnMain
            extIsDragging = false
            ghostFrameOverlay?.hide()
            if (!extPreviewBounds.isEmpty() && extPreviewBounds != extInitialBounds) {
                commitBoundsImmediate(extPreviewBounds, persistRatio = false)
            }
        }
    }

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

    fun updateScale(scale: KeyboardScale, clearCustomRatio: Boolean = false) {
        runOnMain {
            if (clearCustomRatio) {
                customWidthRatio = null
                customHeightRatio = null
                onCustomSizeRatioPersisted(null, null)
            }
            if (currentScale == scale && layoutParams == null) return@runOnMain
            currentScale = scale
            if (layoutParams == null || hostContainer == null) return@runOnMain
            val (screenW, screenH) = currentScreenSize()
            val insets = resolveSafeInsets()
            val density = context.resources.displayMetrics.density
            val clearance = (BOTTOM_TASKBAR_CLEARANCE_DP * density).roundToInt()
            val target = KeyboardBoundsMath.computeDefaultBounds(
                screenW = screenW,
                screenH = screenH,
                insets = insets,
                scale = scale,
                density = density,
                taskbarClearancePx = clearance,
                customWidthRatio = customWidthRatio,
                customHeightRatio = customHeightRatio
            )
            val prevParams = layoutParams!!
            val anchored = PixelRect(
                left = (prevParams.x + prevParams.width / 2) - target.width / 2,
                top = (prevParams.y + prevParams.height) - target.height,
                right = (prevParams.x + prevParams.width / 2) - target.width / 2 + target.width,
                bottom = prevParams.y + prevParams.height
            )
            val clamped = KeyboardBoundsMath.clampBounds(anchored, screenW, screenH, insets, scale, density)
            commitBoundsImmediate(clamped, persistRatio = false)
        }
    }

    fun destroy() {
        runOnMain {
            detachOverlay()
        }
    }

    private fun attachOverlay() {
        val (screenW, screenH) = currentScreenSize()
        val insets = resolveSafeInsets()
        val density = context.resources.displayMetrics.density
        val clearance = (BOTTOM_TASKBAR_CLEARANCE_DP * density).roundToInt()
        val defaults = KeyboardBoundsMath.computeDefaultBounds(
            screenW = screenW,
            screenH = screenH,
            insets = insets,
            scale = currentScale,
            density = density,
            taskbarClearancePx = clearance,
            customWidthRatio = customWidthRatio,
            customHeightRatio = customHeightRatio
        )
        val initial = if (hasCustomPosition) {
            KeyboardBoundsMath.clampBounds(
                PixelRect(savedX, savedY, savedX + defaults.width, savedY + defaults.height),
                screenW, screenH, insets, currentScale, density
            )
        } else {
            defaults
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        val params = WindowManager.LayoutParams(
            initial.width,
            initial.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = initial.left
            y = initial.top
            fitInsetsTypes = 0
            fitInsetsSides = 0
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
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
                            updateScale(preset, clearCustomRatio = true)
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
        lastWidthPx = initial.width
        lastHeightPx = initial.height
        savedX = initial.left
        savedY = initial.top
        visible = true
        emitBounds(initial.left, initial.top, initial.width, initial.height)
    }

    private fun detachOverlay() {
        visible = false
        ghostFrameOverlay?.hide()
        extResizeEdge = ResizeEdge.NONE
        extIsDragging = false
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

    private fun computeConstrainedDelta(
        initial: PixelRect,
        edge: ResizeEdge,
        dx: Int,
        dy: Int
    ): PixelRect {
        val (screenW, screenH) = currentScreenSize()
        val insets = resolveSafeInsets()
        val density = context.resources.displayMetrics.density
        val safeArea = KeyboardBoundsMath.computeSafeArea(screenW, screenH, insets)
        val (minW, minH) = KeyboardBoundsMath.minSizePx(safeArea, currentScale, density)
        val maxH = KeyboardBoundsMath.maxHeightPx(safeArea, minH)
        return ResizeMath.applyResizeDelta(
            initialBounds = initial,
            edge = edge,
            dx = dx,
            dy = dy,
            safeArea = safeArea,
            minWidth = minW,
            minHeight = minH,
            maxWidth = safeArea.width,
            maxHeight = maxH
        )
    }

    private fun commitBoundsImmediate(bounds: PixelRect, persistRatio: Boolean) {
        val params = layoutParams ?: return
        val host = hostContainer ?: return
        val (screenW, screenH) = currentScreenSize()
        val insets = resolveSafeInsets()
        val density = context.resources.displayMetrics.density
        val clamped = KeyboardBoundsMath.clampBounds(bounds, screenW, screenH, insets, currentScale, density)

        val changed = params.x != clamped.left ||
            params.y != clamped.top ||
            params.width != clamped.width ||
            params.height != clamped.height
        params.x = clamped.left
        params.y = clamped.top
        params.width = clamped.width
        params.height = clamped.height
        savedX = clamped.left
        savedY = clamped.top
        lastWidthPx = clamped.width
        lastHeightPx = clamped.height
        hasCustomPosition = true

        if (changed) {
            runCatching { windowManager.updateViewLayout(host, params) }
        }
        if (persistRatio) {
            val safeArea = KeyboardBoundsMath.computeSafeArea(screenW, screenH, insets)
            val wRatio = (clamped.width.toFloat() / safeArea.width.coerceAtLeast(1).toFloat()).coerceIn(0.20f, 1.0f)
            val hRatio = (clamped.height.toFloat() / safeArea.height.coerceAtLeast(1).toFloat())
                .coerceIn(0.15f, KeyboardBoundsMath.MAX_HEIGHT_FRACTION)
            customWidthRatio = wRatio
            customHeightRatio = hRatio
            onCustomSizeRatioPersisted(wRatio, hRatio)
        }
        emitBounds(clamped.left, clamped.top, clamped.width, clamped.height)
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
            val density = context.resources.displayMetrics.density
            val edgePx = (RESIZE_EDGE_DP * density).roundToInt().coerceAtLeast(10)
            val cornerPx = (RESIZE_CORNER_DP * density).roundToInt().coerceAtLeast(24)
            val fontFactor = context.resources.configuration.fontScale.coerceIn(1f, 1.5f)
            val controlsReservePx = (HEADER_CONTROLS_FIXED_DP * density +
                HEADER_CONTROLS_TEXT_DP * density * fontFactor).roundToInt()
            val headerBottom = (rect.top + (HEADER_DRAG_HEIGHT_DP * density).roundToInt()).coerceAtMost(rect.bottom)
            val dragRight = (rect.right - controlsReservePx)
                .coerceAtLeast(rect.left + (HEADER_MIN_DRAG_ZONE_DP * density).roundToInt())
                .coerceAtMost(rect.right)
            val dragRect = PixelRect(rect.left, rect.top, dragRight, headerBottom)
            val halfMin = minOf(width, height) / 2
            val e = edgePx.coerceIn(1, maxOf(1, halfMin))
            val c = cornerPx.coerceIn(e, maxOf(e, halfMin))
            val handles = listOf(
                KeyboardResizeHandle(ResizeEdge.TOP_LEFT, PixelRect(rect.left, rect.top, rect.left + c, rect.top + c)),
                KeyboardResizeHandle(ResizeEdge.TOP_RIGHT, PixelRect(rect.right - c, rect.top, rect.right, rect.top + c)),
                KeyboardResizeHandle(ResizeEdge.BOTTOM_LEFT, PixelRect(rect.left, rect.bottom - c, rect.left + c, rect.bottom)),
                KeyboardResizeHandle(ResizeEdge.BOTTOM_RIGHT, PixelRect(rect.right - c, rect.bottom - c, rect.right, rect.bottom)),
                KeyboardResizeHandle(ResizeEdge.LEFT, PixelRect(rect.left, rect.top + c, rect.left + e, rect.bottom - c)),
                KeyboardResizeHandle(ResizeEdge.RIGHT, PixelRect(rect.right - e, rect.top + c, rect.right, rect.bottom - c)),
                KeyboardResizeHandle(ResizeEdge.TOP, PixelRect(rect.left + c, rect.top, rect.right - c, rect.top + e)),
                KeyboardResizeHandle(ResizeEdge.BOTTOM, PixelRect(rect.left + c, rect.bottom - e, rect.right - c, rect.bottom))
            ).filterNot { it.rect.isEmpty() }
            onResizeHandlesChanged(handles, dragRect.takeUnless { it.isEmpty() })
        }
    }

    private fun emitNullBounds() {
        if (lastReportedBounds != null) {
            lastReportedBounds = null
            onBoundsChanged(null)
            onResizeHandlesChanged(emptyList(), null)
        }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        val bounds = windowManager.currentWindowMetrics.bounds
        return bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
    }

    private fun resolveSafeInsets(): SystemSafeInsets {
        val live = DisplayInsetsReader.read(context, windowManager)
        cachedSafeInsets = SystemSafeInsets(
            left = maxOf(live.left, 0),
            top = maxOf(live.top, 0),
            right = maxOf(live.right, 0),
            bottom = maxOf(live.bottom, 0)
        )
        return cachedSafeInsets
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coordinates ->
                    onLayoutSizeChanged(coordinates.size.width, coordinates.size.height)
                }
                .clip(SHELL_SHAPE)
                .background(SHELL_BRUSH)
                .border(width = 1.dp, brush = SHELL_BORDER_BRUSH, shape = SHELL_SHAPE)
                .drawWithContent {
                    drawContent()
                    // Subtle glowing L-shaped corner resize grips at bottom-left and bottom-right.
                    val len = 18.dp.toPx().coerceAtMost(minOf(size.width, size.height) * 0.25f)
                    val pad = 2.dp.toPx()
                    val stroke = 2.2.dp.toPx()
                    val glow = 4.4.dp.toPx()
                    val glowColor = Color(0x4472E8FF)
                    val gripColor = GlassPalette.PrismCyan
                    drawLine(glowColor, Offset(pad, size.height - pad), Offset(pad + len, size.height - pad), glow, StrokeCap.Round)
                    drawLine(glowColor, Offset(pad, size.height - pad - len), Offset(pad, size.height - pad), glow, StrokeCap.Round)
                    drawLine(glowColor, Offset(size.width - pad - len, size.height - pad), Offset(size.width - pad, size.height - pad), glow, StrokeCap.Round)
                    drawLine(glowColor, Offset(size.width - pad, size.height - pad - len), Offset(size.width - pad, size.height - pad), glow, StrokeCap.Round)
                    drawLine(gripColor, Offset(pad, size.height - pad), Offset(pad + len, size.height - pad), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(pad, size.height - pad - len), Offset(pad, size.height - pad), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(size.width - pad - len, size.height - pad), Offset(size.width - pad, size.height - pad), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(size.width - pad, size.height - pad - len), Offset(size.width - pad, size.height - pad), stroke, StrokeCap.Round)
                }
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
                .clip(HEADER_SHAPE)
                .background(Color(0x3D12263F))
                .border(0.65.dp, GlassPalette.GlassBorderSubtle, HEADER_SHAPE)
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
                    .clip(SWITCHER_SHAPE)
                    .background(Color(0x40070C17))
                    .border(0.5.dp, GlassPalette.GlassBorderSubtle, SWITCHER_SHAPE)
                    .padding(1.dp),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KeyboardScale.entries.forEach { preset ->
                    val selected = preset == scale
                    Box(
                        modifier = Modifier
                            .clip(SWITCHER_PILL_SHAPE)
                            .background(if (selected) Color(0x5572E8FF) else Color.Transparent)
                            .border(
                                width = if (selected) 0.6.dp else 0.dp,
                                color = if (selected) GlassPalette.PrismCyan else Color.Transparent,
                                shape = SWITCHER_PILL_SHAPE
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
                .clip(MODIFIER_PILL_SHAPE)
                .background(if (dim) Color(0x280B1828) else accent.copy(alpha = 0.24f))
                .border(
                    width = 0.65.dp,
                    color = if (dim) Color(0x44A7C0D8) else accent.copy(alpha = 0.85f),
                    shape = MODIFIER_PILL_SHAPE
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
        val shape = if (rowHeight < 26.dp) KEY_SHAPE_COMPACT else KEY_SHAPE_STANDARD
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
