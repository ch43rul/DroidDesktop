package com.droiddesktop.launcher.tiling

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.abs

/**
 * Single `MATCH_PARENT` non-touchable native Canvas overlay rendering a 120Hz Liquid Glass
 * move/resize ghost frame, tiled swap-target highlight, and touch double-arrow badge.
 *
 * Guarantees **zero IPC**, **zero Compose recomposition**, and **zero `updateViewLayout()`**
 * during live drag/resize gestures; callers commit exactly one resize on release.
 */
class GhostFrameOverlay(
    private val context: Context
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var ghostView: GhostFrameView? = null

    fun attach(windowManager: WindowManager) {
        runOnMain {
            if (this.windowManager === windowManager && ghostView != null) {
                return@runOnMain
            }
            detachInternal()
            this.windowManager = windowManager
            val view = GhostFrameView(context).apply {
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                visibility = View.GONE
            }
            val params = WindowManager.LayoutParams(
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
                title = "DroidDesktopGhostFrame"
            }
            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)
            if (added) {
                ghostView = view
            } else {
                this.windowManager = null
            }
        }
    }

    fun detach() {
        runOnMain { detachInternal() }
    }

    private fun detachInternal() {
        val wm = windowManager
        val view = ghostView
        windowManager = null
        ghostView = null
        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
    }

    fun show(
        initialRect: PixelRect,
        label: String,
        activeEdge: ResizeEdge = ResizeEdge.NONE,
        swapTargetRect: PixelRect? = null,
        pointerX: Float = 0f,
        pointerY: Float = 0f,
        showTouchCursorBadge: Boolean = false
    ) {
        runOnMain {
            val view = ghostView ?: return@runOnMain
            view.show(
                initialRect = initialRect,
                label = label,
                activeEdge = activeEdge,
                swapTargetRect = swapTargetRect,
                pointerX = pointerX,
                pointerY = pointerY,
                showTouchCursorBadge = showTouchCursorBadge
            )
        }
    }

    fun update(
        previewRect: PixelRect,
        activeEdge: ResizeEdge = ResizeEdge.NONE,
        swapTargetRect: PixelRect? = null,
        pointerX: Float = 0f,
        pointerY: Float = 0f
    ) {
        runOnMain {
            val view = ghostView ?: return@runOnMain
            view.update(
                previewRect = previewRect,
                activeEdge = activeEdge,
                swapTargetRect = swapTargetRect,
                pointerX = pointerX,
                pointerY = pointerY
            )
        }
    }

    fun hide() {
        runOnMain {
            ghostView?.hide()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}

private class GhostFrameView(context: Context) : View(context) {
    private val density: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val cornerRadiusPx: Float = 10f * density
    private val borderWidthPx: Float = 2f * density
    private val highlightWidthPx: Float = 3.5f * density
    private val swapBorderWidthPx: Float = 2.5f * density
    private val pillPadXPx: Float = 8f * density
    private val pillHeightPx: Float = 22f * density
    private val pillRadiusPx: Float = 7f * density
    private val badgeRadiusPx: Float = 18f * density
    private val badgeOffsetYPx: Float = 44f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textSize = 11f * density
        isFakeBoldText = true
    }
    private val badgeArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_PRISM_CYAN
    }
    private val badgeOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        color = COLOR_OUTLINE_DARK
        strokeJoin = Paint.Join.ROUND
    }

    private val previewRectF = RectF()
    private val swapRectF = RectF()
    private val pillRectF = RectF()
    private val doubleArrowPath = Path()
    private val dimensionBuilder = StringBuilder(32)

    private var cachedGradTop = Float.NaN
    private var cachedGradBottom = Float.NaN
    private var frameFillGradient: LinearGradient? = null

    private var active = false
    private var hasSwapTarget = false
    private var activeEdge: ResizeEdge = ResizeEdge.NONE
    private var showTouchCursorBadge = false
    private var pointerX = 0f
    private var pointerY = 0f
    private var label: String = ""
    private var pillText: String = ""
    private var pillTextWidth: Float = 0f
    private var lastW = -1
    private var lastH = -1

    init {
        buildDoubleArrowPath(9.5f * density)
    }

    fun show(
        initialRect: PixelRect,
        label: String,
        activeEdge: ResizeEdge,
        swapTargetRect: PixelRect?,
        pointerX: Float,
        pointerY: Float,
        showTouchCursorBadge: Boolean
    ) {
        this.active = !initialRect.isEmpty()
        this.label = label
        this.showTouchCursorBadge = showTouchCursorBadge
        this.lastW = -1
        this.lastH = -1
        applyState(initialRect, activeEdge, swapTargetRect, pointerX, pointerY)
        visibility = if (active) VISIBLE else GONE
        invalidate()
    }

    fun update(
        previewRect: PixelRect,
        activeEdge: ResizeEdge,
        swapTargetRect: PixelRect?,
        pointerX: Float,
        pointerY: Float
    ) {
        if (!active && previewRect.isEmpty()) return
        val changed = applyState(previewRect, activeEdge, swapTargetRect, pointerX, pointerY)
        if (!active && !previewRect.isEmpty()) {
            active = true
            visibility = VISIBLE
        }
        if (changed) {
            invalidate()
        }
    }

    fun hide() {
        if (!active && visibility == GONE) return
        active = false
        hasSwapTarget = false
        activeEdge = ResizeEdge.NONE
        showTouchCursorBadge = false
        visibility = GONE
        invalidate()
    }

    private fun applyState(
        rect: PixelRect,
        edge: ResizeEdge,
        swapRect: PixelRect?,
        px: Float,
        py: Float
    ): Boolean {
        val prevLeft = previewRectF.left
        val prevTop = previewRectF.top
        val prevRight = previewRectF.right
        val prevBottom = previewRectF.bottom
        val prevEdge = activeEdge
        val prevPx = pointerX
        val prevPy = pointerY
        val prevHasSwap = hasSwapTarget
        val prevSwapLeft = swapRectF.left
        val prevSwapTop = swapRectF.top
        val prevSwapRight = swapRectF.right
        val prevSwapBottom = swapRectF.bottom

        previewRectF.set(
            rect.left.toFloat(),
            rect.top.toFloat(),
            rect.right.toFloat(),
            rect.bottom.toFloat()
        )
        activeEdge = edge
        if (px.isFinite()) pointerX = px
        if (py.isFinite()) pointerY = py

        if (swapRect != null && !swapRect.isEmpty()) {
            hasSwapTarget = true
            swapRectF.set(
                swapRect.left.toFloat(),
                swapRect.top.toFloat(),
                swapRect.right.toFloat(),
                swapRect.bottom.toFloat()
            )
        } else {
            hasSwapTarget = false
        }

        val w = rect.width
        val h = rect.height
        if (w != lastW || h != lastH) {
            lastW = w
            lastH = h
            dimensionBuilder.setLength(0)
            if (label.isNotBlank()) {
                val maxLabelChars = 18
                if (label.length > maxLabelChars) {
                    dimensionBuilder.append(label, 0, maxLabelChars - 1).append('…')
                } else {
                    dimensionBuilder.append(label)
                }
                dimensionBuilder.append("  ")
            }
            dimensionBuilder.append(w).append('×').append(h)
            pillText = dimensionBuilder.toString()
            pillTextWidth = textPaint.measureText(pillText)
        }

        if (abs(previewRectF.top - cachedGradTop) > 1f || abs(previewRectF.bottom - cachedGradBottom) > 1f) {
            cachedGradTop = previewRectF.top
            cachedGradBottom = previewRectF.bottom
            frameFillGradient = LinearGradient(
                0f, cachedGradTop, 0f, cachedGradBottom,
                COLOR_FILL_TOP, COLOR_FILL_BOTTOM,
                Shader.TileMode.CLAMP
            )
        }

        return prevLeft != previewRectF.left ||
            prevTop != previewRectF.top ||
            prevRight != previewRectF.right ||
            prevBottom != previewRectF.bottom ||
            prevEdge != activeEdge ||
            prevPx != pointerX ||
            prevPy != pointerY ||
            prevHasSwap != hasSwapTarget ||
            (hasSwapTarget && (
                prevSwapLeft != swapRectF.left ||
                    prevSwapTop != swapRectF.top ||
                    prevSwapRight != swapRectF.right ||
                    prevSwapBottom != swapRectF.bottom
                ))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active) return

        // 1) Optional swap-target slot highlight for tiled drag-to-swap.
        if (hasSwapTarget) {
            fillPaint.shader = null
            fillPaint.color = COLOR_SWAP_FILL
            canvas.drawRoundRect(swapRectF, cornerRadiusPx, cornerRadiusPx, fillPaint)

            borderPaint.color = COLOR_PRISM_EMERALD
            borderPaint.strokeWidth = swapBorderWidthPx
            canvas.drawRoundRect(swapRectF, cornerRadiusPx, cornerRadiusPx, borderPaint)
        }

        // 2) Liquid Glass ghost move/resize frame.
        fillPaint.shader = frameFillGradient
        fillPaint.color = COLOR_FILL_SOLID
        canvas.drawRoundRect(previewRectF, cornerRadiusPx, cornerRadiusPx, fillPaint)
        fillPaint.shader = null

        borderPaint.color = COLOR_BORDER_OUTER
        borderPaint.strokeWidth = borderWidthPx
        canvas.drawRoundRect(previewRectF, cornerRadiusPx, cornerRadiusPx, borderPaint)

        // 3) Highlighted active resize edge or corner indicator.
        drawActiveEdgeHighlight(canvas)

        // 4) Dimension & label pill near the top edge.
        if (pillText.isNotEmpty() && previewRectF.width() > pillPadXPx * 2f) {
            val pillW = (pillTextWidth + pillPadXPx * 2f).coerceAtMost(previewRectF.width() - 8f * density)
            val pillLeft = previewRectF.centerX() - pillW * 0.5f
            val pillTop = (previewRectF.top + 8f * density).coerceAtLeast(4f * density)
            pillRectF.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillHeightPx)

            fillPaint.shader = null
            fillPaint.color = COLOR_PILL_BG
            canvas.drawRoundRect(pillRectF, pillRadiusPx, pillRadiusPx, fillPaint)

            borderPaint.color = COLOR_PILL_BORDER
            borderPaint.strokeWidth = 1f * density
            canvas.drawRoundRect(pillRectF, pillRadiusPx, pillRadiusPx, borderPaint)

            val textX = pillRectF.centerX() - pillTextWidth * 0.5f
            val baselineY = pillRectF.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.save()
            canvas.clipRect(pillRectF)
            canvas.drawText(pillText, textX, baselineY, textPaint)
            canvas.restore()
        }

        // 5) Floating double-arrow badge for direct-touch resize feedback.
        if (showTouchCursorBadge && activeEdge != ResizeEdge.NONE) {
            drawTouchResizeBadge(canvas)
        }
    }

    private fun drawActiveEdgeHighlight(canvas: Canvas) {
        if (activeEdge == ResizeEdge.NONE) return
        borderPaint.color = COLOR_EDGE_HIGHLIGHT
        borderPaint.strokeWidth = highlightWidthPx
        val l = previewRectF.left
        val t = previewRectF.top
        val r = previewRectF.right
        val b = previewRectF.bottom
        val cornerLen = (24f * density).coerceAtMost(minOf(previewRectF.width(), previewRectF.height()) * 0.35f)
        when (activeEdge) {
            ResizeEdge.LEFT -> canvas.drawLine(l, t + cornerRadiusPx, l, b - cornerRadiusPx, borderPaint)
            ResizeEdge.RIGHT -> canvas.drawLine(r, t + cornerRadiusPx, r, b - cornerRadiusPx, borderPaint)
            ResizeEdge.TOP -> canvas.drawLine(l + cornerRadiusPx, t, r - cornerRadiusPx, t, borderPaint)
            ResizeEdge.BOTTOM -> canvas.drawLine(l + cornerRadiusPx, b, r - cornerRadiusPx, b, borderPaint)
            ResizeEdge.TOP_LEFT -> {
                canvas.drawLine(l, t, l + cornerLen, t, borderPaint)
                canvas.drawLine(l, t, l, t + cornerLen, borderPaint)
            }
            ResizeEdge.TOP_RIGHT -> {
                canvas.drawLine(r - cornerLen, t, r, t, borderPaint)
                canvas.drawLine(r, t, r, t + cornerLen, borderPaint)
            }
            ResizeEdge.BOTTOM_LEFT -> {
                canvas.drawLine(l, b, l + cornerLen, b, borderPaint)
                canvas.drawLine(l, b - cornerLen, l, b, borderPaint)
            }
            ResizeEdge.BOTTOM_RIGHT -> {
                canvas.drawLine(r - cornerLen, b, r, b, borderPaint)
                canvas.drawLine(r, b - cornerLen, r, b, borderPaint)
            }
            ResizeEdge.NONE -> Unit
        }
    }

    private fun drawTouchResizeBadge(canvas: Canvas) {
        val bx = pointerX.coerceIn(badgeRadiusPx + 4f, (width - badgeRadiusPx - 4f).coerceAtLeast(badgeRadiusPx + 4f))
        val by = (pointerY - badgeOffsetYPx).coerceIn(badgeRadiusPx + 4f, (height - badgeRadiusPx - 4f).coerceAtLeast(badgeRadiusPx + 4f))

        fillPaint.shader = null
        fillPaint.color = COLOR_BADGE_BG
        canvas.drawCircle(bx, by, badgeRadiusPx, fillPaint)

        borderPaint.color = COLOR_PRISM_CYAN
        borderPaint.strokeWidth = 1.5f * density
        canvas.drawCircle(bx, by, badgeRadiusPx, borderPaint)

        val angle = when (activeEdge) {
            ResizeEdge.LEFT, ResizeEdge.RIGHT -> 0f
            ResizeEdge.TOP, ResizeEdge.BOTTOM -> 90f
            ResizeEdge.TOP_LEFT, ResizeEdge.BOTTOM_RIGHT -> 45f
            ResizeEdge.TOP_RIGHT, ResizeEdge.BOTTOM_LEFT -> -45f
            ResizeEdge.NONE -> return
        }
        canvas.save()
        canvas.translate(bx, by)
        canvas.rotate(angle)
        canvas.drawPath(doubleArrowPath, badgeArrowPaint)
        canvas.drawPath(doubleArrowPath, badgeOutlinePaint)
        canvas.restore()
    }

    private fun buildDoubleArrowPath(halfLen: Float) {
        val head = halfLen * 0.48f
        val wing = halfLen * 0.42f
        val shaft = halfLen * 0.14f
        doubleArrowPath.apply {
            reset()
            moveTo(-halfLen, 0f)
            lineTo(-halfLen + head, -wing)
            lineTo(-halfLen + head, -shaft)
            lineTo(halfLen - head, -shaft)
            lineTo(halfLen - head, -wing)
            lineTo(halfLen, 0f)
            lineTo(halfLen - head, wing)
            lineTo(halfLen - head, shaft)
            lineTo(-halfLen + head, shaft)
            lineTo(-halfLen + head, wing)
            close()
        }
    }

    private companion object {
        val COLOR_FILL_TOP = 0x3872E8FF.toInt()
        val COLOR_FILL_BOTTOM = 0x260C1F38.toInt()
        val COLOR_FILL_SOLID = 0x30142D4A.toInt()
        val COLOR_BORDER_OUTER = 0xE672E8FF.toInt()
        val COLOR_EDGE_HIGHLIGHT = 0xFFFFFFFF.toInt()
        val COLOR_SWAP_FILL = 0x2E34D399.toInt()
        val COLOR_PRISM_EMERALD = 0xFF34D399.toInt()
        val COLOR_PRISM_CYAN = 0xFF72E8FF.toInt()
        val COLOR_PILL_BG = 0xCC071222.toInt()
        val COLOR_PILL_BORDER = 0x8872E8FF.toInt()
        val COLOR_BADGE_BG = 0xE0071222.toInt()
        val COLOR_TEXT_PRIMARY = 0xFFF4FAFF.toInt()
        val COLOR_OUTLINE_DARK = 0xDD041020.toInt()
    }
}
