package com.droiddesktop.launcher.tiling

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.LiquidGlassMath
import com.droiddesktop.launcher.ui.OverlayLifecycleOwner
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Exact screen-space hit targets emitted for each visible custom Liquid Glass titlebar
 * so the XFCE trackpad cursor and drag-swap router can hit-test buttons without polling views.
 */
data class TitlebarHitTarget(
    val windowId: String,
    val titlebarRect: PixelRect,
    val minimizeRect: PixelRect,
    val maximizeRect: PixelRect,
    val closeRect: PixelRect,
    val dragRect: PixelRect
)

private data class TitlebarRenderState(
    val visible: Boolean = false,
    val windowId: String = "",
    val packageName: String = "",
    val label: String = "",
    val isFocused: Boolean = false,
    val isMaximized: Boolean = false,
    val isSwapPreviewTarget: Boolean = false,
    val titlebarRect: PixelRect = PixelRect(0, 0, 0, 0),
    val qualityPreset: GlassQualityPreset = GlassQualityPreset.BALANCED,
    val horizontalPadPx: Int = 0,
    val buttonWidthPx: Int = 0,
    val buttonGapPx: Int = 0,
    val uiScale: Float = 1f
)

/**
 * Fixed-size overlay pool (maximum [TilingLayoutEngine.MAX_VISIBLE_TILES] = 6 slots)
 * hosting reusable [OverlayLifecycleOwner] + [ComposeView] Liquid Glass titlebars.
 *
 * Recycling slots eliminates WindowManager add/remove churn and prevents view/context leaks.
 */
class WindowChromeOverlayManager(
    private val context: Context,
    private val onMinimize: (windowId: String) -> Unit,
    private val onToggleMaximize: (windowId: String) -> Unit,
    private val onClose: (windowId: String) -> Unit,
    private val onFocus: (windowId: String) -> Unit,
    private val onDragStart: (windowId: String, rawX: Float, rawY: Float) -> Unit = { _, _, _ -> },
    private val onDragMove: (windowId: String, rawX: Float, rawY: Float, dx: Float, dy: Float) -> Unit = { _, _, _, _, _ -> },
    private val onDragEnd: (windowId: String, rawX: Float, rawY: Float) -> Unit = { _, _, _ -> },
    private val iconProvider: (String) -> Bitmap? = { null },
    private val onHitTargetsUpdated: (targets: List<TitlebarHitTarget>) -> Unit = {},
    private val onOverlayShown: () -> Unit = {}
) {

    private class TitlebarOverlaySlot(
        val lifecycleOwner: OverlayLifecycleOwner,
        val hostView: FrameLayout,
        val composeView: ComposeView,
        val layoutParams: WindowManager.LayoutParams,
        val renderState: MutableState<TitlebarRenderState>,
        var isAttached: Boolean = false
    )

    private inner class TitlebarDragHostLayout(
        context: Context,
        private val renderState: MutableState<TitlebarRenderState>
    ) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var candidate = false
        private var dragging = false
        private var windowId = ""
        private var downRawX = 0f
        private var downRawY = 0f
        private var lastRawX = 0f
        private var lastRawY = 0f

        private fun resetDrag() {
            candidate = false
            dragging = false
            windowId = ""
        }

        private fun finishDrag(rawX: Float, rawY: Float) {
            val activeId = windowId
            resetDrag()
            if (activeId.isNotEmpty()) {
                onDragEnd(activeId, rawX, rawY)
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val state = renderState.value
                    val buttonsReserve = state.horizontalPadPx +
                        state.buttonWidthPx * 3 +
                        state.buttonGapPx * 2
                    val dragRightPx = (state.titlebarRect.width - buttonsReserve).coerceAtLeast(0)
                    if (state.visible && state.windowId.isNotEmpty() && ev.x < dragRightPx) {
                        candidate = true
                        dragging = false
                        windowId = state.windowId
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        lastRawX = ev.rawX
                        lastRawY = ev.rawY
                    } else {
                        resetDrag()
                    }
                    return false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (candidate && !dragging) {
                        val dist = hypot(ev.rawX - downRawX, ev.rawY - downRawY)
                        if (dist > touchSlop) {
                            dragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            onDragStart(windowId, downRawX, downRawY)
                            return true
                        }
                    }
                    return false
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        finishDrag(ev.rawX, ev.rawY)
                    } else {
                        resetDrag()
                    }
                    return false
                }

                else -> return false
            }
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Fallback if ComposeView did not claim ACTION_DOWN (e.g. outer padding).
                    return candidate
                }

                MotionEvent.ACTION_MOVE -> {
                    if (candidate && !dragging) {
                        val dist = hypot(ev.rawX - downRawX, ev.rawY - downRawY)
                        if (dist > touchSlop) {
                            dragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            onDragStart(windowId, downRawX, downRawY)
                        }
                    }
                    if (!dragging) return candidate
                    val dx = ev.rawX - lastRawX
                    val dy = ev.rawY - lastRawY
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    if (windowId.isNotEmpty()) {
                        onDragMove(windowId, ev.rawX, ev.rawY, dx, dy)
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        finishDrag(ev.rawX, ev.rawY)
                        return true
                    }
                    val hadCandidate = candidate
                    resetDrag()
                    return hadCandidate
                }

                else -> return dragging || candidate
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val slots = ArrayList<TitlebarOverlaySlot>(TilingLayoutEngine.MAX_VISIBLE_TILES)
    private var windowManager: WindowManager? = null
    private var suppressed: Boolean = false
    private var lastSlots: List<TileSlot> = emptyList()
    private var lastWindowsById: Map<String, ManagedWindow> = emptyMap()
    private var lastFocusedWindowId: String? = null
    private var lastSwapPreviewTargetId: String? = null
    private var lastQualityPreset: GlassQualityPreset = GlassQualityPreset.BALANCED
    private var lastUiScale: Float = 0.80f

    fun attach(windowManager: WindowManager) {
        runOnMain {
            if (this.windowManager === windowManager && slots.isNotEmpty()) {
                return@runOnMain
            }
            detachInternal()
            this.windowManager = windowManager

            val windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

            repeat(TilingLayoutEngine.MAX_VISIBLE_TILES) {
                val owner = OverlayLifecycleOwner()
                val renderState = mutableStateOf(TitlebarRenderState())
                val composeView = ComposeView(context).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                    setContent {
                        val st = renderState.value
                        DroidDesktopTheme(uiScale = st.uiScale) {
                            TitlebarContent(state = st)
                        }
                    }
                }
                val hostView = TitlebarDragHostLayout(context, renderState).apply {
                    visibility = View.GONE
                    addView(
                        composeView,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                }
                owner.attachTo(hostView)

                val params = createBaseLayoutParams(windowType)
                val slot = TitlebarOverlaySlot(
                    lifecycleOwner = owner,
                    hostView = hostView,
                    composeView = composeView,
                    layoutParams = params,
                    renderState = renderState
                )
                val added = runCatching {
                    windowManager.addView(hostView, params)
                    true
                }.getOrDefault(false)
                slot.isAttached = added
                slots.add(slot)
            }
        }
    }

    fun setSuppressed(suppressed: Boolean) {
        runOnMain {
            if (this.suppressed == suppressed) return@runOnMain
            this.suppressed = suppressed
            val wm = windowManager ?: return@runOnMain
            if (suppressed) {
                for (slot in this.slots) {
                    hideSlot(wm, slot)
                }
                onHitTargetsUpdated(emptyList())
            } else {
                applyChromeInternal(
                    wm = wm,
                    slots = lastSlots,
                    windowsById = lastWindowsById,
                    focusedWindowId = lastFocusedWindowId,
                    swapPreviewTargetId = lastSwapPreviewTargetId,
                    qualityPreset = lastQualityPreset,
                    uiScale = lastUiScale
                )
            }
        }
    }

    fun updateChrome(
        slots: List<TileSlot>,
        windowsById: Map<String, ManagedWindow>,
        focusedWindowId: String?,
        swapPreviewTargetId: String? = null,
        qualityPreset: GlassQualityPreset = GlassQualityPreset.BALANCED,
        uiScale: Float = lastUiScale
    ) {
        runOnMain {
            lastSlots = slots
            lastWindowsById = windowsById
            lastFocusedWindowId = focusedWindowId
            lastSwapPreviewTargetId = swapPreviewTargetId
            lastQualityPreset = qualityPreset
            lastUiScale = uiScale.coerceIn(0.50f, 1.25f)

            val wm = windowManager ?: return@runOnMain
            if (suppressed) {
                for (slot in this.slots) {
                    hideSlot(wm, slot)
                }
                onHitTargetsUpdated(emptyList())
                return@runOnMain
            }
            applyChromeInternal(
                wm = wm,
                slots = slots,
                windowsById = windowsById,
                focusedWindowId = focusedWindowId,
                swapPreviewTargetId = swapPreviewTargetId,
                qualityPreset = qualityPreset,
                uiScale = lastUiScale
            )
        }
    }

    /**
     * Moves a visible attached titlebar overlay directly without mutating Compose state,
     * avoiding recomposition during drag gestures.
     */
    fun moveSlotImmediate(windowId: String, left: Int, top: Int) {
        runOnMain {
            val wm = windowManager ?: return@runOnMain
            if (suppressed) return@runOnMain
            val slot = slots.firstOrNull {
                it.isAttached &&
                    it.renderState.value.visible &&
                    it.hostView.visibility == View.VISIBLE &&
                    it.renderState.value.windowId == windowId
            } ?: return@runOnMain
            val params = slot.layoutParams
            if (params.x == left && params.y == top) return@runOnMain
            params.x = left
            params.y = top
            runCatching { wm.updateViewLayout(slot.hostView, params) }
        }
    }

    private fun applyChromeInternal(
        wm: WindowManager,
        slots: List<TileSlot>,
        windowsById: Map<String, ManagedWindow>,
        focusedWindowId: String?,
        swapPreviewTargetId: String?,
        qualityPreset: GlassQualityPreset,
        uiScale: Float
    ) {
        val density = context.resources.displayMetrics.density
        val clampedScale = uiScale.coerceIn(0.50f, 1.25f)
        val capped = slots.take(TilingLayoutEngine.MAX_VISIBLE_TILES)
        val hitTargets = ArrayList<TitlebarHitTarget>(capped.size)
        var anyNewlyShown = false

        for (poolIndex in this.slots.indices) {
            val overlaySlot = this.slots[poolIndex]
            val tile = capped.getOrNull(poolIndex)
            val window = tile?.let { windowsById[it.windowId] }

            if (tile == null || window == null || tile.titlebarRect.isEmpty()) {
                hideSlot(wm, overlaySlot)
                continue
            }

            val wasHidden = !overlaySlot.renderState.value.visible ||
                overlaySlot.hostView.visibility != View.VISIBLE
            val metrics = computeButtonMetrics(tile.titlebarRect, density * clampedScale)
            val rect = tile.titlebarRect
            overlaySlot.renderState.value = TitlebarRenderState(
                visible = true,
                windowId = window.id,
                packageName = window.packageName,
                label = window.label,
                isFocused = window.id == focusedWindowId,
                isMaximized = window.isMaximized,
                isSwapPreviewTarget = window.id == swapPreviewTargetId,
                titlebarRect = rect,
                qualityPreset = qualityPreset,
                horizontalPadPx = metrics.padX,
                buttonWidthPx = metrics.buttonWidth,
                buttonGapPx = metrics.buttonGap,
                uiScale = clampedScale
            )

            val params = overlaySlot.layoutParams
            val prevX = params.x
            val prevY = params.y
            val prevW = params.width
            val prevH = params.height
            val prevFlags = params.flags
            params.x = rect.left
            params.y = rect.top
            params.width = rect.width.coerceAtLeast(1)
            params.height = rect.height.coerceAtLeast(1)
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            val layoutChanged = wasHidden ||
                prevX != params.x ||
                prevY != params.y ||
                prevW != params.width ||
                prevH != params.height ||
                prevFlags != params.flags

            if (overlaySlot.isAttached) {
                overlaySlot.hostView.visibility = View.VISIBLE
                overlaySlot.lifecycleOwner.onResume()
                if (layoutChanged) {
                    runCatching { wm.updateViewLayout(overlaySlot.hostView, params) }
                }
            } else {
                overlaySlot.hostView.visibility = View.VISIBLE
                val added = runCatching {
                    wm.addView(overlaySlot.hostView, params)
                    true
                }.getOrDefault(false)
                overlaySlot.isAttached = added
            }

            if (wasHidden && overlaySlot.isAttached) {
                anyNewlyShown = true
            }
            hitTargets.add(buildHitTarget(window.id, rect, metrics))
        }

        onHitTargetsUpdated(hitTargets)
        if (anyNewlyShown) {
            onOverlayShown()
        }
    }

    fun detach() {
        runOnMain { detachInternal() }
    }

    private fun detachInternal() {
        val wm = windowManager
        for (slot in slots) {
            slot.renderState.value = TitlebarRenderState(visible = false)
            if (wm != null && slot.isAttached) {
                runCatching { wm.removeViewImmediate(slot.hostView) }
            }
            slot.isAttached = false
            slot.lifecycleOwner.destroy()
        }
        slots.clear()
        windowManager = null
        suppressed = false
        lastSlots = emptyList()
        lastWindowsById = emptyMap()
        lastFocusedWindowId = null
        lastSwapPreviewTargetId = null
        lastQualityPreset = GlassQualityPreset.BALANCED
        lastUiScale = 0.80f
        onHitTargetsUpdated(emptyList())
    }

    private fun hideSlot(wm: WindowManager, slot: TitlebarOverlaySlot) {
        if (!slot.renderState.value.visible && slot.hostView.visibility == View.GONE) return
        slot.renderState.value = TitlebarRenderState(visible = false)
        slot.hostView.visibility = View.GONE
        slot.lifecycleOwner.onPause()
        val params = slot.layoutParams
        params.width = 1
        params.height = 1
        params.x = -10000
        params.y = -10000
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (slot.isAttached) {
            runCatching { wm.updateViewLayout(slot.hostView, params) }
        }
    }

    private fun createBaseLayoutParams(windowType: Int): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }

        return WindowManager.LayoutParams(
            1,
            1,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = -10000
            y = -10000
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = TITLEBAR_BLUR_RADIUS_PX
            }
            title = "DroidDesktopTitlebarSlot"
        }
    }

    @Composable
    private fun TitlebarContent(state: TitlebarRenderState) {
        if (!state.visible) return

        val density = LocalDensity.current
        val padXDp = with(density) { state.horizontalPadPx.toDp() }
        val btnWidthDp = with(density) { state.buttonWidthPx.toDp() }
        val btnGapDp = with(density) { state.buttonGapPx.toDp() }
        val shape = RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp, bottomStart = 3.dp, bottomEnd = 3.dp)

        val optical = LiquidGlassMath.opticalParamsFor(state.qualityPreset)
        val surfaceBrush = when {
            state.isSwapPreviewTarget -> Brush.horizontalGradient(
                listOf(
                    GlassPalette.PrismEmerald.copy(alpha = 0.34f),
                    GlassPalette.PrismCyan.copy(alpha = 0.28f),
                    GlassPalette.PrismBlue.copy(alpha = 0.32f)
                )
            )
            state.isFocused -> Brush.verticalGradient(
                listOf(
                    Color(0xFF1A3554).copy(alpha = (optical.tintAlpha + 0.56f).coerceIn(0f, 0.88f)),
                    Color(0xFF0C1C30).copy(alpha = (optical.tintAlpha + 0.52f).coerceIn(0f, 0.85f))
                )
            )
            else -> Brush.verticalGradient(
                listOf(
                    Color(0xFF122338).copy(alpha = (optical.tintAlpha + 0.44f).coerceIn(0f, 0.80f)),
                    Color(0xFF091322).copy(alpha = (optical.tintAlpha + 0.40f).coerceIn(0f, 0.78f))
                )
            )
        }

        val borderBrush = when {
            state.isSwapPreviewTarget -> Brush.horizontalGradient(
                listOf(GlassPalette.PrismEmerald, GlassPalette.PrismCyan, GlassPalette.PrismEmerald)
            )
            state.isFocused -> Brush.horizontalGradient(
                listOf(
                    GlassPalette.PrismCyan.copy(alpha = 0.92f),
                    GlassPalette.GlassBorderHighlight,
                    GlassPalette.PrismBlue.copy(alpha = 0.85f)
                )
            )
            else -> Brush.horizontalGradient(
                listOf(GlassPalette.GlassBorderSubtle, GlassPalette.GlassBorderSubtle)
            )
        }

        val appIcon = remember(state.packageName) {
            runCatching { iconProvider(state.packageName) }.getOrNull()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(surfaceBrush)
                .border(
                    width = if (state.isFocused || state.isSwapPreviewTarget) 1.dp else 0.65.dp,
                    brush = borderBrush,
                    shape = shape
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = padXDp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Drag / focus area covering grip dots, app icon, and title.
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(state.windowId) {
                            detectTapGestures(
                                onTap = { onFocus(state.windowId) },
                                onDoubleTap = { onToggleMaximize(state.windowId) }
                            )
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    GripDots(active = state.isFocused || state.isSwapPreviewTarget)

                    if (appIcon != null && !appIcon.isRecycled) {
                        Image(
                            bitmap = appIcon.asImageBitmap(),
                            contentDescription = state.label,
                            modifier = Modifier
                                .size(13.dp)
                                .clip(RoundedCornerShape(3.5.dp)),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.isFocused) GlassPalette.PrismCyan.copy(alpha = 0.25f)
                                    else GlassPalette.GlassSurfaceElevated
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = state.label.firstOrNull()?.uppercaseChar()?.toString() ?: "A",
                                fontSize = 7.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (state.isFocused) GlassPalette.PrismCyan else GlassPalette.TextSecondary,
                                maxLines = 1
                            )
                        }
                    }

                    Text(
                        text = state.label,
                        fontSize = 9.5.sp,
                        fontWeight = if (state.isFocused) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (state.isFocused) GlassPalette.TextPrimary else GlassPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(btnGapDp)
                ) {
                    ChromeControlButton(
                        icon = Icons.Rounded.Remove,
                        contentDescription = "Minimize",
                        tint = GlassPalette.TextPrimary,
                        accentBg = GlassPalette.PrismAmber.copy(alpha = 0.14f),
                        widthDp = btnWidthDp,
                        iconSizeDp = 10.dp,
                        onClick = { onMinimize(state.windowId) }
                    )
                    ChromeControlButton(
                        icon = if (state.isMaximized) Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                        contentDescription = if (state.isMaximized) "Restore" else "Maximize",
                        tint = GlassPalette.TextPrimary,
                        accentBg = GlassPalette.PrismCyan.copy(alpha = 0.14f),
                        widthDp = btnWidthDp,
                        iconSizeDp = if (state.isMaximized) 9.dp else 10.dp,
                        onClick = { onToggleMaximize(state.windowId) }
                    )
                    ChromeControlButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = GlassPalette.PrismRose,
                        accentBg = GlassPalette.PrismRose.copy(alpha = 0.16f),
                        widthDp = btnWidthDp,
                        iconSizeDp = 10.dp,
                        onClick = { onClose(state.windowId) }
                    )
                }
            }
        }
    }

    @Composable
    private fun GripDots(active: Boolean) {
        val dotColor = if (active) {
            GlassPalette.PrismCyan.copy(alpha = 0.78f)
        } else {
            GlassPalette.TextMuted.copy(alpha = 0.65f)
        }
        Canvas(modifier = Modifier.size(width = 6.dp, height = 10.dp)) {
            val radius = 0.95.dp.toPx()
            val xs = listOf(size.width * 0.28f, size.width * 0.72f)
            val ys = listOf(size.height * 0.20f, size.height * 0.50f, size.height * 0.80f)
            for (x in xs) {
                for (y in ys) {
                    drawCircle(color = dotColor, radius = radius, center = Offset(x, y))
                }
            }
        }
    }

    @Composable
    private fun ChromeControlButton(
        icon: ImageVector,
        contentDescription: String,
        tint: Color,
        accentBg: Color,
        widthDp: androidx.compose.ui.unit.Dp,
        iconSizeDp: androidx.compose.ui.unit.Dp = 10.dp,
        onClick: () -> Unit
    ) {
        val interaction = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .width(widthDp)
                .fillMaxHeight()
                .padding(vertical = 3.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(accentBg)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(iconSizeDp)
            )
        }
    }

    private data class ButtonMetrics(
        val padX: Int,
        val buttonWidth: Int,
        val buttonGap: Int
    )

    private fun computeButtonMetrics(titlebarRect: PixelRect, density: Float): ButtonMetrics {
        val padX = (6f * density).roundToInt().coerceAtMost((titlebarRect.width / 12).coerceAtLeast(0))
        val buttonGap = (3f * density).roundToInt().coerceAtLeast(1)
        val maxButtonsTotal = (titlebarRect.width - padX * 2 - buttonGap * 2).coerceAtLeast(0)
        val preferredBtnWidth = (20f * density).roundToInt()
        val buttonWidth = preferredBtnWidth
            .coerceAtMost((maxButtonsTotal / 3).coerceAtLeast(0))
            .coerceAtLeast(if (maxButtonsTotal >= 24) 8 else 0)
        return ButtonMetrics(padX = padX, buttonWidth = buttonWidth, buttonGap = buttonGap)
    }

    private fun buildHitTarget(
        windowId: String,
        rect: PixelRect,
        metrics: ButtonMetrics
    ): TitlebarHitTarget {
        val closeRight = (rect.right - metrics.padX).coerceIn(rect.left, rect.right)
        val closeLeft = (closeRight - metrics.buttonWidth).coerceIn(rect.left, closeRight)
        val maxRight = (closeLeft - metrics.buttonGap).coerceIn(rect.left, closeLeft)
        val maxLeft = (maxRight - metrics.buttonWidth).coerceIn(rect.left, maxRight)
        val minRight = (maxLeft - metrics.buttonGap).coerceIn(rect.left, maxLeft)
        val minLeft = (minRight - metrics.buttonWidth).coerceIn(rect.left, minRight)

        val closeRect = PixelRect(closeLeft, rect.top, closeRight, rect.bottom)
        val maximizeRect = PixelRect(maxLeft, rect.top, maxRight, rect.bottom)
        val minimizeRect = PixelRect(minLeft, rect.top, minRight, rect.bottom)
        val dragRect = PixelRect(rect.left, rect.top, minLeft, rect.bottom)

        return TitlebarHitTarget(
            windowId = windowId,
            titlebarRect = rect,
            minimizeRect = minimizeRect,
            maximizeRect = maximizeRect,
            closeRect = closeRect,
            dragRect = dragRect
        )
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    companion object {
        private const val TITLEBAR_BLUR_RADIUS_PX = 24
    }
}
