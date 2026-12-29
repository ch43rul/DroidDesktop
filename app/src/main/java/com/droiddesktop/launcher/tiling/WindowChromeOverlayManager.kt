package com.droiddesktop.launcher.tiling

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.LiquidGlassMath
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Clipped screen-space resize handle belonging to a window edge or corner.
 */
data class ResizeHandleHitTarget(
    val windowId: String,
    val edge: ResizeEdge,
    val rect: PixelRect,
    val zRank: Int
)

/**
 * Exact screen-space hit targets emitted for each visible custom Liquid Glass titlebar
 * and its unoccluded freeform resize handles.
 */
data class TitlebarHitTarget(
    val windowId: String,
    val titlebarRect: PixelRect,
    val minimizeRect: PixelRect,
    val maximizeRect: PixelRect,
    val closeRect: PixelRect,
    val dragRect: PixelRect,
    val zRank: Int = 0,
    val clippedDragRects: List<PixelRect> = if (dragRect.isEmpty()) emptyList() else listOf(dragRect),
    val clippedMinimizeRects: List<PixelRect> = if (minimizeRect.isEmpty()) emptyList() else listOf(minimizeRect),
    val clippedMaximizeRects: List<PixelRect> = if (maximizeRect.isEmpty()) emptyList() else listOf(maximizeRect),
    val clippedCloseRects: List<PixelRect> = if (closeRect.isEmpty()) emptyList() else listOf(closeRect),
    val resizeHandles: List<ResizeHandleHitTarget> = emptyList(),
    val fullSlotRect: PixelRect = titlebarRect
)

private class CachedTitlebarDrawEntry(
    val windowId: String,
    val zRank: Int,
    val fullSlotRect: PixelRect,
    val titlebarRect: PixelRect,
    val minimizeRect: PixelRect,
    val maximizeRect: PixelRect,
    val closeRect: PixelRect,
    val dragRect: PixelRect,
    val occluderRects: List<PixelRect>,
    val isFocused: Boolean,
    val isMaximized: Boolean,
    val isSwapPreviewTarget: Boolean,
    val icon: Bitmap?,
    val initialChar: String,
    val ellipsizedLabel: String,
    val labelX: Float,
    val labelBaselineY: Float,
    val gripX: Float,
    val gripCenterY: Float,
    val iconLeft: Float,
    val iconTop: Float,
    val iconSize: Float,
    val surfaceGradient: LinearGradient,
    val borderGradient: LinearGradient,
    val titlebarRectF: RectF,
    val minBtnRectF: RectF,
    val maxBtnRectF: RectF,
    val closeBtnRectF: RectF,
    val iconRectF: RectF,
    val scalePx: Float
)

private data class TouchSpanSpec(
    val windowId: String,
    val spanRect: PixelRect,
    val minimizeRect: PixelRect,
    val maximizeRect: PixelRect,
    val closeRect: PixelRect,
    val dragRect: PixelRect
)

private data class ResizeTouchSpec(
    val windowId: String,
    val edge: ResizeEdge,
    val rect: PixelRect
)

/**
 * Option A single-surface native Canvas window chrome overlay:
 * - 1 non-touchable `MATCH_PARENT` [ChromeCanvasView] rendering ALL visible titlebars & corner
 *   resize L-grips strictly back-to-front with exact `clipOutRect` occlusion subtraction
 *   (zero `FLAG_BLUR_BEHIND`, zero Compose, zero allocations in `onDraw()`).
 * - Recycled pools of tiny transparent native touch views covering only unoccluded titlebar
 *   spans and resize handles (zero `removeViewImmediate` flicker during updates).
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
    private val onResizeStart: (windowId: String, edge: ResizeEdge, rawX: Float, rawY: Float) -> Unit = { _, _, _, _ -> },
    private val onResizeMove: (windowId: String, edge: ResizeEdge, rawX: Float, rawY: Float) -> Unit = { _, _, _, _ -> },
    private val onResizeEnd: (windowId: String, edge: ResizeEdge, rawX: Float, rawY: Float) -> Unit = { _, _, _, _ -> },
    private val iconProvider: (String) -> Bitmap? = { null },
    private val onHitTargetsUpdated: (targets: List<TitlebarHitTarget>) -> Unit = {},
    private val onOverlayShown: () -> Unit = {}
) {
    private class TouchPoolSlot(
        val view: View,
        val layoutParams: WindowManager.LayoutParams,
        var isAttached: Boolean = false
    )

    private inner class ChromeCanvasView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
        }
        private val initialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val gripLenPx = 18f * density
        private val gripStrokePx = 2.6f * density
        private val gripGlowPx = 5.0f * density
        private var entries: List<CachedTitlebarDrawEntry> = emptyList()
        private var drawActive = false

        fun updateEntries(newEntries: List<CachedTitlebarDrawEntry>) {
            entries = newEntries
            drawActive = newEntries.isNotEmpty()
            val targetVis = if (drawActive) VISIBLE else GONE
            if (visibility != targetVis) {
                visibility = targetVis
            }
            if (drawActive) {
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!drawActive || entries.isEmpty()) return

            for (i in entries.indices) {
                val e = entries[i]
                val save = canvas.save()
                try {
                    val occ = e.occluderRects
                    for (j in occ.indices) {
                        val r = occ[j]
                        canvas.clipOutRect(r.left, r.top, r.right, r.bottom)
                    }
                    drawTitlebar(canvas, e)
                    if (!e.isMaximized && !e.fullSlotRect.isEmpty()) {
                        drawCornerResizeGrips(canvas, e)
                    }
                } finally {
                    canvas.restoreToCount(save)
                }
            }
        }

        private fun drawTitlebar(canvas: Canvas, e: CachedTitlebarDrawEntry) {
            val s = e.scalePx
            val corner = 8f * s

            fillPaint.shader = e.surfaceGradient
            fillPaint.color = COLOR_WHITE
            canvas.drawRoundRect(e.titlebarRectF, corner, corner, fillPaint)
            fillPaint.shader = null

            strokePaint.shader = e.borderGradient
            strokePaint.color = COLOR_WHITE
            strokePaint.strokeWidth = (if (e.isFocused || e.isSwapPreviewTarget) 1.2f else 0.7f) * s
            canvas.drawRoundRect(e.titlebarRectF, corner, corner, strokePaint)
            strokePaint.shader = null

            // Grip dots (2x3).
            fillPaint.color = if (e.isFocused || e.isSwapPreviewTarget) COLOR_GRIP_ACTIVE else COLOR_GRIP_IDLE
            val dotR = 1.0f * s
            val dxStep = 2.6f * s
            val dyStep = 3.0f * s
            for (col in 0..1) {
                val dotX = e.gripX + col * dxStep
                canvas.drawCircle(dotX, e.gripCenterY - dyStep, dotR, fillPaint)
                canvas.drawCircle(dotX, e.gripCenterY, dotR, fillPaint)
                canvas.drawCircle(dotX, e.gripCenterY + dyStep, dotR, fillPaint)
            }

            // App icon or initial fallback badge.
            val bmp = e.icon
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, null, e.iconRectF, iconPaint)
            } else {
                val badgeR = e.iconSize * 0.5f
                fillPaint.color = if (e.isFocused) COLOR_BADGE_FOCUSED else COLOR_BADGE_IDLE
                canvas.drawCircle(e.iconLeft + badgeR, e.iconTop + badgeR, badgeR, fillPaint)
                initialPaint.color = if (e.isFocused) COLOR_PRISM_CYAN else COLOR_TEXT_SECONDARY
                initialPaint.textSize = (7.8f * s).coerceAtLeast(8f)
                val base = e.iconTop + badgeR - (initialPaint.descent() + initialPaint.ascent()) * 0.5f
                canvas.drawText(e.initialChar, e.iconLeft + badgeR, base, initialPaint)
            }

            // Pre-ellipsized title text.
            if (e.ellipsizedLabel.isNotEmpty() && e.dragRect.right > e.labelX + 8f) {
                val tSave = canvas.save()
                canvas.clipRect(e.labelX, e.titlebarRect.top.toFloat(), e.dragRect.right.toFloat(), e.titlebarRect.bottom.toFloat())
                labelPaint.textSize = (9.6f * s).coerceAtLeast(10f)
                labelPaint.isFakeBoldText = e.isFocused
                labelPaint.color = if (e.isFocused) COLOR_TEXT_PRIMARY else COLOR_TEXT_SECONDARY
                canvas.drawText(e.ellipsizedLabel, e.labelX, e.labelBaselineY, labelPaint)
                canvas.restoreToCount(tSave)
            }

            // Control buttons: Minimize (-), Maximize/Restore (□ / ❐), Close (×).
            val btnCorner = 4.5f * s
            val iconHalf = (3.4f * s).coerceAtLeast(2.5f)
            if (!e.minimizeRect.isEmpty()) {
                fillPaint.color = COLOR_BTN_MIN_BG
                canvas.drawRoundRect(e.minBtnRectF, btnCorner, btnCorner, fillPaint)
                strokePaint.color = COLOR_TEXT_PRIMARY
                strokePaint.strokeWidth = (1.3f * s).coerceAtLeast(1.2f)
                val cx = e.minBtnRectF.centerX()
                val cy = e.minBtnRectF.centerY()
                canvas.drawLine(cx - iconHalf, cy, cx + iconHalf, cy, strokePaint)
            }
            if (!e.maximizeRect.isEmpty()) {
                fillPaint.color = COLOR_BTN_MAX_BG
                canvas.drawRoundRect(e.maxBtnRectF, btnCorner, btnCorner, fillPaint)
                strokePaint.color = COLOR_TEXT_PRIMARY
                strokePaint.strokeWidth = (1.2f * s).coerceAtLeast(1.1f)
                val cx = e.maxBtnRectF.centerX()
                val cy = e.maxBtnRectF.centerY()
                if (e.isMaximized) {
                    canvas.drawRect(cx - iconHalf * 0.7f, cy - iconHalf, cx + iconHalf, cy + iconHalf * 0.5f, strokePaint)
                    canvas.drawRect(cx - iconHalf, cy - iconHalf * 0.5f, cx + iconHalf * 0.6f, cy + iconHalf, strokePaint)
                } else {
                    canvas.drawRect(cx - iconHalf, cy - iconHalf, cx + iconHalf, cy + iconHalf, strokePaint)
                }
            }
            if (!e.closeRect.isEmpty()) {
                fillPaint.color = COLOR_BTN_CLOSE_BG
                canvas.drawRoundRect(e.closeBtnRectF, btnCorner, btnCorner, fillPaint)
                strokePaint.color = COLOR_PRISM_ROSE
                strokePaint.strokeWidth = (1.35f * s).coerceAtLeast(1.2f)
                val cx = e.closeBtnRectF.centerX()
                val cy = e.closeBtnRectF.centerY()
                canvas.drawLine(cx - iconHalf, cy - iconHalf, cx + iconHalf, cy + iconHalf, strokePaint)
                canvas.drawLine(cx + iconHalf, cy - iconHalf, cx - iconHalf, cy + iconHalf, strokePaint)
            }
        }

        private fun drawCornerResizeGrips(canvas: Canvas, e: CachedTitlebarDrawEntry) {
            val l = e.fullSlotRect.left.toFloat()
            val r = e.fullSlotRect.right.toFloat()
            val b = e.fullSlotRect.bottom.toFloat()
            val len = gripLenPx.coerceAtMost(minOf(e.fullSlotRect.width, e.fullSlotRect.height) * 0.25f)
            if (len < 4f) return

            strokePaint.color = if (e.isFocused) COLOR_GRIP_GLOW_FOCUSED else COLOR_GRIP_GLOW_IDLE
            strokePaint.strokeWidth = gripGlowPx
            canvas.drawLine(l + 1f, b - 1f, l + 1f + len, b - 1f, strokePaint)
            canvas.drawLine(l + 1f, b - 1f - len, l + 1f, b - 1f, strokePaint)
            canvas.drawLine(r - 1f - len, b - 1f, r - 1f, b - 1f, strokePaint)
            canvas.drawLine(r - 1f, b - 1f - len, r - 1f, b - 1f, strokePaint)

            strokePaint.color = if (e.isFocused) COLOR_PRISM_CYAN else COLOR_GRIP_CORNER_IDLE
            strokePaint.strokeWidth = gripStrokePx
            canvas.drawLine(l + 1f, b - 1f, l + 1f + len, b - 1f, strokePaint)
            canvas.drawLine(l + 1f, b - 1f - len, l + 1f, b - 1f, strokePaint)
            canvas.drawLine(r - 1f - len, b - 1f, r - 1f, b - 1f, strokePaint)
            canvas.drawLine(r - 1f, b - 1f - len, r - 1f, b - 1f, strokePaint)
        }
    }

    private inner class TitlebarTouchView(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong()
        var spec: TouchSpanSpec? = null

        private var downRawX = 0f
        private var downRawY = 0f
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var dragging = false
        private var inDragArea = false
        private var pressedBtn: Int = BTN_NONE
        private var lastTapMs = 0L
        private var lastTapWindowId = ""

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val s = spec ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    dragging = false
                    pressedBtn = when {
                        s.closeRect.contains(ev.rawX, ev.rawY) -> BTN_CLOSE
                        s.maximizeRect.contains(ev.rawX, ev.rawY) -> BTN_MAX
                        s.minimizeRect.contains(ev.rawX, ev.rawY) -> BTN_MIN
                        else -> BTN_NONE
                    }
                    inDragArea = pressedBtn == BTN_NONE && s.dragRect.contains(ev.rawX, ev.rawY)
                    return pressedBtn != BTN_NONE || inDragArea
                }

                MotionEvent.ACTION_MOVE -> {
                    if (inDragArea && !dragging) {
                        val dist = hypot(ev.rawX - downRawX, ev.rawY - downRawY)
                        if (dist > touchSlop) {
                            dragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            onDragStart(s.windowId, downRawX, downRawY)
                        }
                    }
                    if (dragging) {
                        val dx = ev.rawX - lastRawX
                        val dy = ev.rawY - lastRawY
                        lastRawX = ev.rawX
                        lastRawY = ev.rawY
                        onDragMove(s.windowId, ev.rawX, ev.rawY, dx, dy)
                    }
                    return pressedBtn != BTN_NONE || inDragArea
                }

                MotionEvent.ACTION_UP -> {
                    val wasDragging = dragging
                    val btn = pressedBtn
                    val wasDragArea = inDragArea
                    dragging = false
                    inDragArea = false
                    pressedBtn = BTN_NONE
                    if (wasDragging) {
                        onDragEnd(s.windowId, ev.rawX, ev.rawY)
                        return true
                    }
                    when (btn) {
                        BTN_CLOSE -> {
                            onClose(s.windowId)
                            return true
                        }
                        BTN_MAX -> {
                            onToggleMaximize(s.windowId)
                            return true
                        }
                        BTN_MIN -> {
                            onMinimize(s.windowId)
                            return true
                        }
                    }
                    if (wasDragArea) {
                        val now = ev.eventTime
                        if (s.windowId == lastTapWindowId && (now - lastTapMs) in 1L..doubleTapTimeoutMs) {
                            lastTapMs = 0L
                            lastTapWindowId = ""
                            onToggleMaximize(s.windowId)
                        } else {
                            lastTapMs = now
                            lastTapWindowId = s.windowId
                            onFocus(s.windowId)
                        }
                        return true
                    }
                    return false
                }

                MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    dragging = false
                    inDragArea = false
                    pressedBtn = BTN_NONE
                    if (wasDragging) {
                        onDragEnd(s.windowId, ev.rawX, ev.rawY)
                    }
                    return true
                }
            }
            return false
        }
    }

    private inner class ResizeHandleTouchView(context: Context) : View(context) {
        var spec: ResizeTouchSpec? = null
        private var activeWindowId = ""
        private var activeEdge = ResizeEdge.NONE

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val s = spec ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeWindowId = s.windowId
                    activeEdge = s.edge
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onResizeStart(activeWindowId, activeEdge, ev.rawX, ev.rawY)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (activeEdge != ResizeEdge.NONE && activeWindowId.isNotEmpty()) {
                        onResizeMove(activeWindowId, activeEdge, ev.rawX, ev.rawY)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wid = activeWindowId
                    val edge = activeEdge
                    activeWindowId = ""
                    activeEdge = ResizeEdge.NONE
                    if (edge != ResizeEdge.NONE && wid.isNotEmpty()) {
                        onResizeEnd(wid, edge, ev.rawX, ev.rawY)
                        return true
                    }
                    return false
                }
            }
            return false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val titlebarTouchPool = ArrayList<TouchPoolSlot>(MAX_TITLEBAR_TOUCH_SLOTS)
    private val resizeTouchPool = ArrayList<TouchPoolSlot>(MAX_RESIZE_TOUCH_SLOTS)
    private var canvasView: ChromeCanvasView? = null
    private var canvasParams: WindowManager.LayoutParams? = null
    private var windowManager: WindowManager? = null
    private var suppressed = false

    private var lastSlots: List<TileSlot> = emptyList()
    private var lastWindowsById: Map<String, ManagedWindow> = emptyMap()
    private var lastFocusedWindowId: String? = null
    private var lastSwapPreviewTargetId: String? = null
    private var lastQualityPreset: GlassQualityPreset = GlassQualityPreset.BALANCED
    private var lastUiScale: Float = 0.80f
    private var lastPlatformZOrderTaskIds: List<Int> = emptyList()

    private val measureLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        isSubpixelText = true
    }

    fun attach(windowManager: WindowManager) {
        runOnMain {
            if (this.windowManager === windowManager && canvasView != null) {
                return@runOnMain
            }
            detachInternal()
            this.windowManager = windowManager

            val cv = ChromeCanvasView(context).apply {
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                visibility = View.GONE
            }
            val cParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                windowAnimations = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "DroidDesktopWindowChrome"
            }
            val addedCanvas = runCatching {
                windowManager.addView(cv, cParams)
                true
            }.getOrDefault(false)
            if (!addedCanvas) {
                this.windowManager = null
                return@runOnMain
            }
            canvasView = cv
            canvasParams = cParams

            repeat(MAX_TITLEBAR_TOUCH_SLOTS) {
                val tv = TitlebarTouchView(context).apply {
                    visibility = View.GONE
                    isFocusable = false
                }
                val params = createTouchSlotParams("DroidDesktopTitlebarTouch")
                val added = runCatching {
                    windowManager.addView(tv, params)
                    true
                }.getOrDefault(false)
                titlebarTouchPool.add(TouchPoolSlot(tv, params, isAttached = added))
            }

            repeat(MAX_RESIZE_TOUCH_SLOTS) {
                val rv = ResizeHandleTouchView(context).apply {
                    visibility = View.GONE
                    isFocusable = false
                }
                val params = createTouchSlotParams("DroidDesktopResizeTouch")
                val added = runCatching {
                    windowManager.addView(rv, params)
                    true
                }.getOrDefault(false)
                resizeTouchPool.add(TouchPoolSlot(rv, params, isAttached = added))
            }
        }
    }

    fun setSuppressed(suppressed: Boolean) {
        runOnMain {
            if (this.suppressed == suppressed) return@runOnMain
            this.suppressed = suppressed
            val wm = windowManager ?: return@runOnMain
            if (suppressed) {
                clearRenderedChrome(wm)
            } else {
                applyChromeInternal(wm)
            }
        }
    }

    fun updateChrome(
        slots: List<TileSlot>,
        windowsById: Map<String, ManagedWindow>,
        focusedWindowId: String?,
        swapPreviewTargetId: String? = null,
        qualityPreset: GlassQualityPreset = GlassQualityPreset.BALANCED,
        uiScale: Float = lastUiScale,
        platformZOrderTaskIds: List<Int> = lastPlatformZOrderTaskIds
    ) {
        runOnMain {
            lastSlots = slots
            lastWindowsById = windowsById
            lastFocusedWindowId = focusedWindowId
            lastSwapPreviewTargetId = swapPreviewTargetId
            lastQualityPreset = qualityPreset
            lastUiScale = uiScale.coerceIn(0.50f, 1.25f)
            lastPlatformZOrderTaskIds = platformZOrderTaskIds

            val wm = windowManager ?: return@runOnMain
            if (suppressed) {
                clearRenderedChrome(wm)
                return@runOnMain
            }
            applyChromeInternal(wm)
        }
    }

    fun detach() {
        runOnMain { detachInternal() }
    }

    private fun clearRenderedChrome(wm: WindowManager) {
        canvasView?.updateEntries(emptyList())
        for (slot in titlebarTouchPool) {
            hideTouchSlot(wm, slot)
            (slot.view as? TitlebarTouchView)?.spec = null
        }
        for (slot in resizeTouchPool) {
            hideTouchSlot(wm, slot)
            (slot.view as? ResizeHandleTouchView)?.spec = null
        }
        onHitTargetsUpdated(emptyList())
    }

    private fun detachInternal() {
        val wm = windowManager
        for (slot in titlebarTouchPool) {
            if (wm != null && slot.isAttached) {
                runCatching { wm.removeViewImmediate(slot.view) }
            }
            slot.isAttached = false
        }
        titlebarTouchPool.clear()

        for (slot in resizeTouchPool) {
            if (wm != null && slot.isAttached) {
                runCatching { wm.removeViewImmediate(slot.view) }
            }
            slot.isAttached = false
        }
        resizeTouchPool.clear()

        canvasView?.let { cv ->
            if (wm != null) runCatching { wm.removeViewImmediate(cv) }
        }
        canvasView = null
        canvasParams = null
        windowManager = null
        suppressed = false
        lastSlots = emptyList()
        lastWindowsById = emptyMap()
        lastFocusedWindowId = null
        lastSwapPreviewTargetId = null
        lastPlatformZOrderTaskIds = emptyList()
        onHitTargetsUpdated(emptyList())
    }

    private fun applyChromeInternal(wm: WindowManager) {
        val cv = canvasView ?: return
        val wasCanvasHidden = cv.visibility != View.VISIBLE
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val scalePx = density * lastUiScale
        val capped = lastSlots.take(TilingLayoutEngine.MAX_VISIBLE_TILES)
        val ordered = WindowOcclusionSolver.sortBackToFront(
            slots = capped,
            windowsById = lastWindowsById,
            focusedWindowId = lastFocusedWindowId,
            platformOrderTaskIds = lastPlatformZOrderTaskIds
        )
        val clippedList = WindowOcclusionSolver.computeClippedTitlebars(ordered)
        val optical = LiquidGlassMath.opticalParamsFor(lastQualityPreset)

        val edgeThicknessPx = (EDGE_HANDLE_THICKNESS_DP * density).roundToInt().coerceAtLeast(8)
        val cornerSizePx = (CORNER_HANDLE_SIZE_DP * density).roundToInt().coerceAtLeast(24)

        val drawEntries = ArrayList<CachedTitlebarDrawEntry>(clippedList.size)
        val hitTargets = ArrayList<TitlebarHitTarget>(clippedList.size)
        val titlebarSpans = ArrayList<TouchSpanSpec>(MAX_TITLEBAR_TOUCH_SLOTS)
        val resizeTouches = ArrayList<ResizeTouchSpec>(MAX_RESIZE_TOUCH_SLOTS)

        for (clipped in clippedList) {
            val tile = clipped.slot
            val window = lastWindowsById[tile.windowId] ?: continue
            val rect = tile.titlebarRect
            if (rect.isEmpty()) continue

            val isFocused = window.id == lastFocusedWindowId
            val isSwap = window.id == lastSwapPreviewTargetId
            val metrics = computeButtonMetrics(rect, scalePx)
            val buttons = computeButtonRects(rect, metrics)
            val buttonExclusions = listOf(buttons.minimize, buttons.maximize, buttons.close)

            val clippedMin = WindowOcclusionSolver.subtractHigherRects(buttons.minimize, clipped.occluderRects)
            val clippedMax = WindowOcclusionSolver.subtractHigherRects(buttons.maximize, clipped.occluderRects)
            val clippedClose = WindowOcclusionSolver.subtractHigherRects(buttons.close, clipped.occluderRects)
            val clippedDrag = WindowOcclusionSolver.subtractHigherRects(buttons.drag, clipped.occluderRects)

            // Higher-z occluders strictly above this window for resize handles.
            val higherFullRects = ArrayList<PixelRect>()
            for (k in (clipped.zRank + 1) until ordered.size) {
                val higher = ordered[k].fullSlotRect
                if (!higher.isEmpty()) higherFullRects.add(higher)
            }
            val resizeHandles = if (!window.isMaximized && !tile.fullSlotRect.isEmpty()) {
                buildResizeHandles(
                    windowId = window.id,
                    fullRect = tile.fullSlotRect,
                    zRank = clipped.zRank,
                    edgeThicknessPx = edgeThicknessPx,
                    cornerSizePx = cornerSizePx,
                    occluders = higherFullRects,
                    buttonExclusions = buttonExclusions
                )
            } else {
                emptyList()
            }

            if (!clipped.isFullyOccluded) {
                drawEntries.add(
                    buildDrawEntry(
                        window = window,
                        tile = tile,
                        clipped = clipped,
                        buttons = buttons,
                        isFocused = isFocused,
                        isSwap = isSwap,
                        tintAlpha = optical.tintAlpha,
                        scalePx = scalePx
                    )
                )
            }

            hitTargets.add(
                TitlebarHitTarget(
                    windowId = window.id,
                    titlebarRect = rect,
                    minimizeRect = buttons.minimize,
                    maximizeRect = buttons.maximize,
                    closeRect = buttons.close,
                    dragRect = buttons.drag,
                    zRank = clipped.zRank,
                    clippedDragRects = clippedDrag,
                    clippedMinimizeRects = clippedMin,
                    clippedMaximizeRects = clippedMax,
                    clippedCloseRects = clippedClose,
                    resizeHandles = resizeHandles,
                    fullSlotRect = tile.fullSlotRect
                )
            )
        }

        // Front-to-back touch assignment so topmost windows always win if pool saturates.
        for (i in clippedList.indices.reversed()) {
            val clipped = clippedList[i]
            if (clipped.isFullyOccluded) continue
            val tile = clipped.slot
            val window = lastWindowsById[tile.windowId] ?: continue
            val buttons = computeButtonRects(tile.titlebarRect, computeButtonMetrics(tile.titlebarRect, scalePx))
            for (span in clipped.visibleRects) {
                if (titlebarSpans.size >= MAX_TITLEBAR_TOUCH_SLOTS) break
                titlebarSpans.add(
                    TouchSpanSpec(
                        windowId = window.id,
                        spanRect = span,
                        minimizeRect = buttons.minimize,
                        maximizeRect = buttons.maximize,
                        closeRect = buttons.close,
                        dragRect = buttons.drag
                    )
                )
            }
        }

        // Resize touch pool: focused window edges + corners first, then sibling bottom corners.
        for (i in hitTargets.indices.reversed()) {
            val target = hitTargets[i]
            val isFocused = target.windowId == lastFocusedWindowId
            for (handle in target.resizeHandles) {
                if (resizeTouches.size >= MAX_RESIZE_TOUCH_SLOTS) break
                val isBottomCorner = handle.edge == ResizeEdge.BOTTOM_LEFT || handle.edge == ResizeEdge.BOTTOM_RIGHT
                if (isFocused || isBottomCorner) {
                    resizeTouches.add(ResizeTouchSpec(handle.windowId, handle.edge, handle.rect))
                }
            }
        }

        cv.updateEntries(drawEntries)

        for (i in titlebarTouchPool.indices) {
            val slot = titlebarTouchPool[i]
            val span = titlebarSpans.getOrNull(i)
            val tv = slot.view as TitlebarTouchView
            if (span == null || span.spanRect.isEmpty()) {
                tv.spec = null
                hideTouchSlot(wm, slot)
            } else {
                tv.spec = span
                showTouchSlot(wm, slot, span.spanRect)
            }
        }

        for (i in resizeTouchPool.indices) {
            val slot = resizeTouchPool[i]
            val rt = resizeTouches.getOrNull(i)
            val rv = slot.view as ResizeHandleTouchView
            if (rt == null || rt.rect.isEmpty()) {
                rv.spec = null
                hideTouchSlot(wm, slot)
            } else {
                rv.spec = rt
                showTouchSlot(wm, slot, rt.rect)
            }
        }

        onHitTargetsUpdated(hitTargets)
        if (wasCanvasHidden && drawEntries.isNotEmpty()) {
            onOverlayShown()
        }
    }

    private fun buildDrawEntry(
        window: ManagedWindow,
        tile: TileSlot,
        clipped: ClippedTitlebar,
        buttons: ButtonRects,
        isFocused: Boolean,
        isSwap: Boolean,
        tintAlpha: Float,
        scalePx: Float
    ): CachedTitlebarDrawEntry {
        val rect = tile.titlebarRect
        val padX = buttons.padX.toFloat()
        val rectF = RectF(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())
        val btnVPad = (3f * scalePx).coerceAtMost(rect.height * 0.16f)

        val surfaceGradient = when {
            isSwap -> LinearGradient(
                rectF.left, rectF.top, rectF.right, rectF.top,
                intArrayOf(0x5734D399, 0x4772E8FF, 0x527AA7FF),
                null,
                Shader.TileMode.CLAMP
            )
            isFocused -> LinearGradient(
                rectF.left, rectF.top, rectF.left, rectF.bottom,
                withAlpha(0x1A3554, (tintAlpha + 0.62f).coerceIn(0.65f, 0.90f)),
                withAlpha(0x0C1C30, (tintAlpha + 0.58f).coerceIn(0.62f, 0.88f)),
                Shader.TileMode.CLAMP
            )
            else -> LinearGradient(
                rectF.left, rectF.top, rectF.left, rectF.bottom,
                withAlpha(0x122338, (tintAlpha + 0.48f).coerceIn(0.55f, 0.82f)),
                withAlpha(0x091322, (tintAlpha + 0.44f).coerceIn(0.52f, 0.80f)),
                Shader.TileMode.CLAMP
            )
        }
        val borderGradient = when {
            isSwap -> LinearGradient(
                rectF.left, rectF.top, rectF.right, rectF.top,
                intArrayOf(COLOR_PRISM_EMERALD, COLOR_PRISM_CYAN, COLOR_PRISM_EMERALD),
                null,
                Shader.TileMode.CLAMP
            )
            isFocused -> LinearGradient(
                rectF.left, rectF.top, rectF.right, rectF.top,
                intArrayOf(0xEA72E8FF.toInt(), 0x99DDF4FF.toInt(), 0xD87AA7FF.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
            else -> LinearGradient(
                rectF.left, rectF.top, rectF.right, rectF.top,
                COLOR_BORDER_SUBTLE, COLOR_BORDER_SUBTLE,
                Shader.TileMode.CLAMP
            )
        }

        val gripX = rectF.left + padX
        val gripCenterY = rectF.centerY()
        val iconSize = (13f * scalePx).coerceAtMost((rect.height - 4f).coerceAtLeast(8f))
        val iconLeft = gripX + 7f * scalePx
        val iconTop = gripCenterY - iconSize * 0.5f
        val labelX = iconLeft + iconSize + 5f * scalePx
        val availLabelW = (buttons.drag.right - labelX - 4f * scalePx).coerceAtLeast(0f)

        measureLabelPaint.textSize = (9.6f * scalePx).coerceAtLeast(10f)
        measureLabelPaint.isFakeBoldText = isFocused
        val ellipsized = if (availLabelW > 6f) {
            TextUtils.ellipsize(window.label, measureLabelPaint, availLabelW, TextUtils.TruncateAt.END).toString()
        } else {
            ""
        }
        val labelBaselineY = gripCenterY - (measureLabelPaint.descent() + measureLabelPaint.ascent()) * 0.5f
        val bmp = runCatching { iconProvider(window.packageName) }.getOrNull()

        return CachedTitlebarDrawEntry(
            windowId = window.id,
            zRank = clipped.zRank,
            fullSlotRect = tile.fullSlotRect,
            titlebarRect = rect,
            minimizeRect = buttons.minimize,
            maximizeRect = buttons.maximize,
            closeRect = buttons.close,
            dragRect = buttons.drag,
            occluderRects = clipped.occluderRects,
            isFocused = isFocused,
            isMaximized = window.isMaximized,
            isSwapPreviewTarget = isSwap,
            icon = bmp,
            initialChar = window.label.firstOrNull()?.uppercaseChar()?.toString() ?: "A",
            ellipsizedLabel = ellipsized,
            labelX = labelX,
            labelBaselineY = labelBaselineY,
            gripX = gripX,
            gripCenterY = gripCenterY,
            iconLeft = iconLeft,
            iconTop = iconTop,
            iconSize = iconSize,
            surfaceGradient = surfaceGradient,
            borderGradient = borderGradient,
            titlebarRectF = rectF,
            minBtnRectF = RectF(buttons.minimize.left.toFloat(), buttons.minimize.top + btnVPad, buttons.minimize.right.toFloat(), buttons.minimize.bottom - btnVPad),
            maxBtnRectF = RectF(buttons.maximize.left.toFloat(), buttons.maximize.top + btnVPad, buttons.maximize.right.toFloat(), buttons.maximize.bottom - btnVPad),
            closeBtnRectF = RectF(buttons.close.left.toFloat(), buttons.close.top + btnVPad, buttons.close.right.toFloat(), buttons.close.bottom - btnVPad),
            iconRectF = RectF(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize),
            scalePx = scalePx
        )
    }

    private fun buildResizeHandles(
        windowId: String,
        fullRect: PixelRect,
        zRank: Int,
        edgeThicknessPx: Int,
        cornerSizePx: Int,
        occluders: List<PixelRect>,
        buttonExclusions: List<PixelRect>
    ): List<ResizeHandleHitTarget> {
        val halfMin = minOf(fullRect.width, fullRect.height) / 2
        val e = edgeThicknessPx.coerceIn(1, maxOf(1, halfMin))
        val c = cornerSizePx.coerceIn(e, maxOf(e, halfMin))
        val l = fullRect.left
        val t = fullRect.top
        val r = fullRect.right
        val b = fullRect.bottom

        val raw = listOf(
            ResizeEdge.TOP_LEFT to PixelRect(l, t, l + c, t + c),
            ResizeEdge.TOP_RIGHT to PixelRect(r - c, t, r, t + c),
            ResizeEdge.BOTTOM_LEFT to PixelRect(l, b - c, l + c, b),
            ResizeEdge.BOTTOM_RIGHT to PixelRect(r - c, b - c, r, b),
            ResizeEdge.LEFT to PixelRect(l, t + c, l + e, b - c),
            ResizeEdge.RIGHT to PixelRect(r - e, t + c, r, b - c),
            ResizeEdge.TOP to PixelRect(l + c, t, r - c, t + e),
            ResizeEdge.BOTTOM to PixelRect(l + c, b - e, r - c, b)
        )
        val combinedExclusions = occluders + buttonExclusions
        val result = ArrayList<ResizeHandleHitTarget>(raw.size)
        for ((edge, strip) in raw) {
            if (strip.isEmpty()) continue
            val visibleStrips = WindowOcclusionSolver.subtractHigherRects(strip, combinedExclusions)
            for (piece in visibleStrips) {
                if (!piece.isEmpty()) {
                    result.add(ResizeHandleHitTarget(windowId, edge, piece, zRank))
                }
            }
        }
        return result
    }

    private fun showTouchSlot(wm: WindowManager, slot: TouchPoolSlot, rect: PixelRect) {
        val params = slot.layoutParams
        val wasHidden = slot.view.visibility != View.VISIBLE
        val targetFlags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        val changed = wasHidden ||
            params.x != rect.left ||
            params.y != rect.top ||
            params.width != rect.width ||
            params.height != rect.height ||
            params.flags != targetFlags
        params.x = rect.left
        params.y = rect.top
        params.width = rect.width.coerceAtLeast(1)
        params.height = rect.height.coerceAtLeast(1)
        params.flags = targetFlags
        slot.view.visibility = View.VISIBLE
        if (slot.isAttached) {
            if (changed) {
                runCatching { wm.updateViewLayout(slot.view, params) }
            }
        } else {
            slot.isAttached = runCatching {
                wm.addView(slot.view, params)
                true
            }.getOrDefault(false)
        }
    }

    private fun hideTouchSlot(wm: WindowManager, slot: TouchPoolSlot) {
        if (slot.view.visibility == View.GONE &&
            (slot.layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
        ) {
            return
        }
        slot.view.visibility = View.GONE
        val params = slot.layoutParams
        params.x = -10000
        params.y = -10000
        params.width = 1
        params.height = 1
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (slot.isAttached) {
            runCatching { wm.updateViewLayout(slot.view, params) }
        }
    }

    private fun createTouchSlotParams(titleName: String): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = -10000
            y = -10000
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = titleName
        }

    private data class ButtonMetrics(val padX: Int, val buttonWidth: Int, val buttonGap: Int)
    private data class ButtonRects(
        val padX: Int,
        val minimize: PixelRect,
        val maximize: PixelRect,
        val close: PixelRect,
        val drag: PixelRect
    )

    private fun computeButtonMetrics(titlebarRect: PixelRect, scalePx: Float): ButtonMetrics {
        val padX = (6f * scalePx).roundToInt().coerceAtMost((titlebarRect.width / 12).coerceAtLeast(0))
        val buttonGap = (3f * scalePx).roundToInt().coerceAtLeast(1)
        val maxButtonsTotal = (titlebarRect.width - padX * 2 - buttonGap * 2).coerceAtLeast(0)
        val preferredBtnWidth = (20f * scalePx).roundToInt()
        val buttonWidth = preferredBtnWidth
            .coerceAtMost((maxButtonsTotal / 3).coerceAtLeast(0))
            .coerceAtLeast(if (maxButtonsTotal >= 24) 8 else 0)
        return ButtonMetrics(padX = padX, buttonWidth = buttonWidth, buttonGap = buttonGap)
    }

    private fun computeButtonRects(rect: PixelRect, metrics: ButtonMetrics): ButtonRects {
        val closeRight = (rect.right - metrics.padX).coerceIn(rect.left, rect.right)
        val closeLeft = (closeRight - metrics.buttonWidth).coerceIn(rect.left, closeRight)
        val maxRight = (closeLeft - metrics.buttonGap).coerceIn(rect.left, closeLeft)
        val maxLeft = (maxRight - metrics.buttonWidth).coerceIn(rect.left, maxRight)
        val minRight = (maxLeft - metrics.buttonGap).coerceIn(rect.left, maxLeft)
        val minLeft = (minRight - metrics.buttonWidth).coerceIn(rect.left, minRight)

        return ButtonRects(
            padX = metrics.padX,
            minimize = PixelRect(minLeft, rect.top, minRight, rect.bottom),
            maximize = PixelRect(maxLeft, rect.top, maxRight, rect.bottom),
            close = PixelRect(closeLeft, rect.top, closeRight, rect.bottom),
            drag = PixelRect(rect.left, rect.top, minLeft, rect.bottom)
        )
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val MAX_TITLEBAR_TOUCH_SLOTS = 12
        const val MAX_RESIZE_TOUCH_SLOTS = 16
        const val EDGE_HANDLE_THICKNESS_DP = 10f
        const val CORNER_HANDLE_SIZE_DP = 28f

        const val BTN_NONE = 0
        const val BTN_MIN = 1
        const val BTN_MAX = 2
        const val BTN_CLOSE = 3

        val COLOR_WHITE = 0xFFFFFFFF.toInt()
        val COLOR_TEXT_PRIMARY = 0xFFF4FAFF.toInt()
        val COLOR_TEXT_SECONDARY = 0xFFC2D7EE.toInt()
        val COLOR_PRISM_CYAN = 0xFF72E8FF.toInt()
        val COLOR_PRISM_EMERALD = 0xFF34D399.toInt()
        val COLOR_PRISM_ROSE = 0xFFFF6B8A.toInt()
        val COLOR_GRIP_ACTIVE = 0xC872E8FF.toInt()
        val COLOR_GRIP_IDLE = 0x998EA6C2.toInt()
        val COLOR_GRIP_GLOW_FOCUSED = 0x4472E8FF
        val COLOR_GRIP_GLOW_IDLE = 0x2272E8FF
        val COLOR_GRIP_CORNER_IDLE = 0x9972E8FF.toInt()
        val COLOR_BADGE_FOCUSED = 0x4072E8FF
        val COLOR_BADGE_IDLE = 0x2E1A304A
        val COLOR_BORDER_SUBTLE = 0x44A7DCFF
        val COLOR_BTN_MIN_BG = 0x26FBBF24
        val COLOR_BTN_MAX_BG = 0x2472E8FF
        val COLOR_BTN_CLOSE_BG = 0x2EFF6B8A

        fun withAlpha(rgbHex: Int, alpha: Float): Int {
            val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            return (a shl 24) or (rgbHex and 0x00FFFFFF)
        }
    }
}
