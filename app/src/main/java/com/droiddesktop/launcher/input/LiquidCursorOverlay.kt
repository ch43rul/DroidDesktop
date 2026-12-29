package com.droiddesktop.launcher.input

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

const val CURSOR_SCALE_FACTOR = 0.74f

/**
 * Top-most non-touchable `TYPE_APPLICATION_OVERLAY` window backed by a pure native Android [View]
 * that renders the Liquid Glass desktop cursor, 0.5s stationary right-click radial hold progress
 * arc, and 300ms click ripple bursts directly on [Canvas].
 */
class LiquidCursorOverlay(
    private val context: Context,
    private val cursorState: StateFlow<CursorUiState>
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var cursorView: LiquidCursorView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var collectorScope: CoroutineScope? = null
    private val safeCursorAlpha: Float = resolveSafeOverlayAlpha(context)
    private var uiScale: Float = 0.80f

    val isShowing: Boolean
        get() = cursorView != null

    fun setUiScale(scale: Float) {
        val clamped = if (scale.isFinite()) scale.coerceIn(0.50f, 3.20f) else 0.80f
        runOnMain {
            uiScale = clamped
            cursorView?.setUiScale(clamped)
        }
    }

    fun show() {
        runOnMain {
            if (cursorView != null || windowManager == null) return@runOnMain

            val initial = cursorState.value
            val view = LiquidCursorView(context).apply {
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                visibility = if (initial.visible) View.VISIBLE else View.GONE
                setUiScale(uiScale)
                applyState(initial, triggerRipple = false)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = if (initial.visible) safeCursorAlpha else 0f
                windowAnimations = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "DroidDesktopCursorOverlay"
            }

            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)

            if (added) {
                cursorView = view
                layoutParams = params
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectorScope = scope
                scope.launch {
                    cursorState.collect { state ->
                        val targetAlpha = if (state.visible) safeCursorAlpha else 0f
                        if (params.alpha != targetAlpha) {
                            params.alpha = targetAlpha
                            runCatching { windowManager.updateViewLayout(view, params) }
                        }
                        view.applyState(state, triggerRipple = true)
                    }
                }
            }
        }
    }

    /**
     * Re-stacks the native cursor overlay view to the top of `TYPE_APPLICATION_OVERLAY` z-order
     * so it stays strictly above the taskbar, popups, titlebars, keyboard, genie effects, and
     * pairing card without disrupting rendering or frame scheduling.
     */
    fun bringToFront() {
        runOnMain {
            val view = cursorView ?: return@runOnMain
            val wm = windowManager ?: return@runOnMain
            val params = layoutParams ?: return@runOnMain

            if (view.parent != null || view.isAttachedToWindow) {
                val removed = runCatching {
                    wm.removeViewImmediate(view)
                    true
                }.getOrDefault(false)
                if (!removed) {
                    view.invalidate()
                    return@runOnMain
                }
            }
            if (view.parent != null) {
                view.invalidate()
                return@runOnMain
            }

            val readded = runCatching {
                wm.addView(view, params)
                true
            }.getOrDefault(false)

            if (readded) {
                view.applyState(cursorState.value, triggerRipple = false)
                view.invalidate()
            } else {
                view.stopRipple()
                cursorView = null
                layoutParams = null
                collectorScope?.cancel()
                collectorScope = null
            }
        }
    }

    fun hide() {
        runOnMain {
            collectorScope?.cancel()
            collectorScope = null
            val view = cursorView ?: return@runOnMain
            cursorView = null
            layoutParams = null
            view.stopRipple()
            if (view.parent != null || view.isAttachedToWindow) {
                runCatching { windowManager?.removeViewImmediate(view) }
            }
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

private fun resolveSafeOverlayAlpha(context: Context): Float {
    val maxOpacity = runCatching {
        context.getSystemService(android.hardware.input.InputManager::class.java)
            ?.maximumObscuringOpacityForTouch
    }.getOrNull() ?: 0.8f
    return (maxOpacity - 0.08f).coerceIn(0.50f, 0.72f)
}

private class LiquidCursorView(context: Context) : View(context) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val arrowPath = Path()
    private val handPointerPath = Path()
    private val handGrabPath = Path()
    private val diamondPath = Path()
    private val scrollUpPath = Path()
    private val scrollDownPath = Path()
    private val resizeDoubleArrowPath = Path()
    private val holdRectF = RectF()
    private val scrollRectF = RectF()
    private val scrollShadowRectF = RectF()

    private var cachedScale: Float = -1f
    private var arrowGradient: LinearGradient? = null
    private var handPointerGradient: LinearGradient? = null
    private var handGrabGradient: LinearGradient? = null
    private var resizeGradient: LinearGradient? = null
    private var scrollBodyGradient: LinearGradient? = null
    private var scrollRimGradient: LinearGradient? = null
    private val holdSweepGradient = SweepGradient(0f, 0f, HOLD_SWEEP_COLORS, null)

    private var cursorX: Float = 0f
    private var cursorY: Float = 0f
    private var cursorVisible: Boolean = false
    private var cursorShape: CursorShape = CursorShape.ARROW
    private var holdProgress: Float = 0f
    private var lastRippleNonce: Long = 0L

    private var rippleOriginX: Float = 0f
    private var rippleOriginY: Float = 0f
    private var rippleProgress: Float = 1f
    private var rippleActive: Boolean = false
    private var rippleAnimator: ValueAnimator? = null
    private var uiScale: Float = 0.80f

    fun setUiScale(scale: Float) {
        val clamped = if (scale.isFinite()) scale.coerceIn(0.50f, 3.20f) else 0.80f
        if (abs(uiScale - clamped) < 0.001f) return
        uiScale = clamped
        if (cursorVisible || rippleActive) {
            invalidate()
        }
    }

    fun applyState(state: CursorUiState, triggerRipple: Boolean) {
        if (state.x.isFinite()) cursorX = state.x
        if (state.y.isFinite()) cursorY = state.y
        cursorVisible = state.visible
        cursorShape = state.shape
        holdProgress = if (state.rightClickHoldProgress.isFinite()) {
            state.rightClickHoldProgress.coerceIn(0f, 1f)
        } else {
            0f
        }

        val targetVisibility = if (cursorVisible) VISIBLE else GONE
        if (visibility != targetVisibility) {
            visibility = targetVisibility
        }

        if (triggerRipple) {
            if (state.clickRippleNonce != lastRippleNonce) {
                lastRippleNonce = state.clickRippleNonce
                if (state.clickRippleNonce > 0L) {
                    startRipple(cursorX, cursorY)
                }
            }
        } else {
            lastRippleNonce = state.clickRippleNonce
        }

        if (cursorVisible || rippleActive) {
            invalidate()
        }
    }

    fun stopRipple() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        rippleActive = false
        rippleProgress = 1f
    }

    private fun startRipple(originX: Float, originY: Float) {
        rippleAnimator?.cancel()
        rippleOriginX = originX
        rippleOriginY = originY
        rippleProgress = 0f
        rippleActive = true
        rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CLICK_RIPPLE_DURATION_MS
            interpolator = FAST_OUT_SLOW_IN
            addUpdateListener { animator ->
                rippleProgress = animator.animatedValue as Float
                if (rippleProgress >= 1f) {
                    rippleActive = false
                }
                if (cursorVisible) {
                    invalidate()
                }
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = resources.displayMetrics.density * CURSOR_SCALE_FACTOR * uiScale
        if (scale <= 0f || !scale.isFinite()) return
        ensureGeometryAndShaders(scale)

        if (rippleActive && rippleProgress < 1f) {
            drawClickRipple(canvas, rippleOriginX, rippleOriginY, rippleProgress, scale)
        }

        if (!cursorVisible) return

        canvas.save()
        canvas.translate(cursorX, cursorY)
        try {
            if (holdProgress > 0f) {
                drawHoldProgressRing(canvas, holdProgress, scale)
            }
            when (cursorShape) {
                CursorShape.ARROW -> drawArrowCursor(canvas, scale)
                CursorShape.HAND_POINTER -> drawHandPointerCursor(canvas, scale)
                CursorShape.HAND_GRAB -> drawHandGrabCursor(canvas, scale)
                CursorShape.FREE_TRANSFORM -> drawFreeTransformCursor(canvas, scale)
                CursorShape.TEXT_IBEAM -> drawTextIBeamCursor(canvas, scale)
                CursorShape.SCROLL_BADGE -> drawScrollBadgeCursor(canvas, scale)
                CursorShape.RESIZE_EW -> drawResizeDoubleArrowCursor(canvas, 0f, scale)
                CursorShape.RESIZE_NS -> drawResizeDoubleArrowCursor(canvas, 90f, scale)
                CursorShape.RESIZE_NWSE -> drawResizeDoubleArrowCursor(canvas, 45f, scale)
                CursorShape.RESIZE_NESW -> drawResizeDoubleArrowCursor(canvas, -45f, scale)
            }
        } finally {
            canvas.restore()
        }
    }

    private fun ensureGeometryAndShaders(s: Float) {
        if (abs(s - cachedScale) < 0.0001f) return
        cachedScale = s

        arrowPath.apply {
            reset()
            moveTo(0f, 0f)
            lineTo(0f, 19.5f * s)
            lineTo(4.9f * s, 14.9f * s)
            lineTo(8.5f * s, 22.0f * s)
            lineTo(11.3f * s, 20.6f * s)
            lineTo(7.7f * s, 13.7f * s)
            lineTo(14.1f * s, 13.5f * s)
            close()
        }
        arrowGradient = LinearGradient(
            0f, 0f, 14f * s, 22f * s,
            COLOR_SPECULAR_TOP, withAlpha(COLOR_PRISM_CYAN, 0.85f),
            Shader.TileMode.CLAMP
        )

        // Hotspot at index fingertip (0, 0).
        handPointerPath.apply {
            reset()
            moveTo(0f, 0f)
            lineTo(-2.1f * s, 2.0f * s)
            lineTo(-2.1f * s, 11.2f * s)
            lineTo(-5.0f * s, 9.6f * s)
            lineTo(-6.8f * s, 11.6f * s)
            lineTo(-1.8f * s, 19.0f * s)
            lineTo(6.8f * s, 19.0f * s)
            lineTo(8.6f * s, 13.2f * s)
            lineTo(8.6f * s, 8.6f * s)
            lineTo(6.6f * s, 7.6f * s)
            lineTo(6.6f * s, 9.6f * s)
            lineTo(4.6f * s, 7.4f * s)
            lineTo(4.6f * s, 9.2f * s)
            lineTo(2.4f * s, 6.8f * s)
            lineTo(2.2f * s, 2.0f * s)
            close()
        }
        handPointerGradient = LinearGradient(
            0f, 0f, 9f * s, 19f * s,
            COLOR_SPECULAR_TOP, withAlpha(COLOR_PRISM_CYAN, 0.85f),
            Shader.TileMode.CLAMP
        )

        // Centered gripping fist around hotspot (0, 0).
        handGrabPath.apply {
            reset()
            moveTo(-7.2f * s, -2.5f * s)
            lineTo(-5.0f * s, -5.8f * s)
            lineTo(-2.4f * s, -5.8f * s)
            lineTo(-2.2f * s, -7.2f * s)
            lineTo(0.8f * s, -7.2f * s)
            lineTo(1.2f * s, -6.2f * s)
            lineTo(4.0f * s, -6.2f * s)
            lineTo(4.4f * s, -4.4f * s)
            lineTo(7.2f * s, -4.4f * s)
            lineTo(7.8f * s, 2.6f * s)
            lineTo(5.6f * s, 8.2f * s)
            lineTo(-3.4f * s, 8.2f * s)
            lineTo(-7.4f * s, 2.4f * s)
            close()
        }
        handGrabGradient = LinearGradient(
            -7f * s, -7f * s, 8f * s, 8f * s,
            COLOR_SPECULAR_TOP, withAlpha(COLOR_PRISM_CYAN, 0.92f),
            Shader.TileMode.CLAMP
        )

        diamondPath.apply {
            reset()
            moveTo(0f, -3.2f * s)
            lineTo(3.2f * s, 0f)
            lineTo(0f, 3.2f * s)
            lineTo(-3.2f * s, 0f)
            close()
        }

        val badgeWidth = 16f * s
        val badgeHeight = 28f * s
        val left = -badgeWidth * 0.5f
        val top = -badgeHeight * 0.5f
        scrollRectF.set(left, top, left + badgeWidth, top + badgeHeight)
        scrollShadowRectF.set(
            left + 1.4f * s,
            top + 2.4f * s,
            left + badgeWidth + 1.4f * s,
            top + badgeHeight + 2.4f * s
        )
        scrollBodyGradient = LinearGradient(
            0f, top, 0f, top + badgeHeight,
            COLOR_SCROLL_BODY_TOP, COLOR_SCROLL_BODY_BOTTOM,
            Shader.TileMode.CLAMP
        )
        scrollRimGradient = LinearGradient(
            0f, top, 0f, top + badgeHeight,
            COLOR_GLASS_BORDER_HIGHLIGHT, COLOR_PRISM_CYAN,
            Shader.TileMode.CLAMP
        )
        scrollUpPath.apply {
            reset()
            moveTo(-3.8f * s, -5.0f * s)
            lineTo(0f, -9.0f * s)
            lineTo(3.8f * s, -5.0f * s)
        }
        scrollDownPath.apply {
            reset()
            moveTo(-3.8f * s, 5.0f * s)
            lineTo(0f, 9.0f * s)
            lineTo(3.8f * s, 5.0f * s)
        }

        val holdRadius = 19f * s
        holdRectF.set(-holdRadius, -holdRadius, holdRadius, holdRadius)

        val halfLen = 11.5f * s
        val head = 4.6f * s
        val wing = 4.2f * s
        val shaft = 1.4f * s
        resizeDoubleArrowPath.apply {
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
        resizeGradient = LinearGradient(
            -halfLen, -wing, halfLen, wing,
            COLOR_SPECULAR_TOP, withAlpha(COLOR_PRISM_CYAN, 0.92f),
            Shader.TileMode.CLAMP
        )
    }

    private fun drawClickRipple(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        progress: Float,
        scale: Float
    ) {
        val alpha = (1f - progress).coerceIn(0f, 1f)
        val outerRadius = (6f + 22f * progress) * scale
        val innerRadius = (3f + 13f * progress) * scale

        fillPaint.shader = null
        fillPaint.color = withAlpha(COLOR_PRISM_CYAN, alpha * 0.22f)
        canvas.drawCircle(originX, originY, outerRadius, fillPaint)

        strokePaint.shader = null
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.MITER
        strokePaint.color = withAlpha(COLOR_GLASS_BORDER_HIGHLIGHT, alpha * 0.85f)
        strokePaint.strokeWidth = (1.6f * scale) * (1f - 0.4f * progress)
        canvas.drawCircle(originX, originY, outerRadius, strokePaint)

        strokePaint.color = withAlpha(COLOR_PRISM_CYAN, alpha * 0.65f)
        strokePaint.strokeWidth = 1.1f * scale
        canvas.drawCircle(originX, originY, innerRadius, strokePaint)
    }

    private fun drawHoldProgressRing(canvas: Canvas, progress: Float, scale: Float) {
        val radius = 19f * scale
        val strokeWidth = 3.2f * scale

        fillPaint.shader = null
        fillPaint.color = withAlpha(COLOR_DEEP_OBSIDIAN, 0.32f + 0.18f * progress)
        canvas.drawCircle(0f, 0f, radius + 3f * scale, fillPaint)

        strokePaint.shader = null
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.MITER
        strokePaint.color = COLOR_GLASS_BORDER_SUBTLE
        strokePaint.strokeWidth = strokeWidth
        canvas.drawCircle(0f, 0f, radius, strokePaint)

        val sweepAngle = 360f * progress
        strokePaint.shader = holdSweepGradient
        strokePaint.color = Color.WHITE
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = strokeWidth
        canvas.drawArc(holdRectF, -90f, sweepAngle, false, strokePaint)
        strokePaint.shader = null

        val angleRad = (-90.0 + sweepAngle) * (PI / 180.0)
        val tipX = (cos(angleRad) * radius).toFloat()
        val tipY = (sin(angleRad) * radius).toFloat()
        fillPaint.shader = null
        fillPaint.color = withAlpha(Color.WHITE, 0.95f)
        canvas.drawCircle(tipX, tipY, 2.6f * scale, fillPaint)
    }

    private fun drawArrowCursor(canvas: Canvas, s: Float) {
        drawShadowedLiquidPath(canvas, arrowPath, arrowGradient, s)

        // Specular edge glint on top-left spine.
        strokePaint.shader = null
        strokePaint.color = withAlpha(Color.WHITE, 0.9f)
        strokePaint.strokeWidth = 1.0f * s
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(1.0f * s, 2.2f * s, 1.0f * s, 15.8f * s, strokePaint)
    }

    private fun drawHandPointerCursor(canvas: Canvas, s: Float) {
        drawShadowedLiquidPath(canvas, handPointerPath, handPointerGradient, s)

        strokePaint.shader = null
        strokePaint.color = withAlpha(COLOR_DEEP_OBSIDIAN, 0.35f)
        strokePaint.strokeWidth = 0.9f * s
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(2.3f * s, 9.6f * s, 2.3f * s, 13.0f * s, strokePaint)
        canvas.drawLine(4.5f * s, 10.0f * s, 4.5f * s, 13.2f * s, strokePaint)
    }

    private fun drawHandGrabCursor(canvas: Canvas, s: Float) {
        drawShadowedLiquidPath(canvas, handGrabPath, handGrabGradient, s)

        strokePaint.shader = null
        strokePaint.color = withAlpha(COLOR_DEEP_OBSIDIAN, 0.45f)
        strokePaint.strokeWidth = 1.0f * s
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(-2.4f * s, -4.5f * s, -2.4f * s, 1.0f * s, strokePaint)
        canvas.drawLine(0.8f * s, -4.5f * s, 0.8f * s, 1.0f * s, strokePaint)
        canvas.drawLine(3.8f * s, -4.5f * s, 3.8f * s, 1.0f * s, strokePaint)
    }

    private fun drawFreeTransformCursor(canvas: Canvas, s: Float) {
        val arm = 10.5f * s
        val head = 3.8f * s

        drawTransformCross(canvas, 1.0f * s, 1.8f * s, arm, head, COLOR_TRANSFORM_SHADOW, 4.0f * s)
        drawTransformCross(canvas, 0f, 0f, arm, head, COLOR_OUTLINE_DARK, 3.6f * s)
        drawTransformCross(canvas, 0f, 0f, arm, head, COLOR_PRISM_CYAN, 1.9f * s)

        fillPaint.shader = null
        fillPaint.color = COLOR_DIAMOND_HUB
        canvas.drawPath(diamondPath, fillPaint)

        strokePaint.shader = null
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 1.2f * s
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(diamondPath, strokePaint)
    }

    private fun drawTransformCross(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        arm: Float,
        head: Float,
        color: Int,
        stroke: Float
    ) {
        strokePaint.shader = null
        strokePaint.color = color
        strokePaint.strokeWidth = stroke
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND

        val wing = head * 0.7f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint)

        canvas.drawLine(cx - arm, cy, cx - arm + head, cy - wing, strokePaint)
        canvas.drawLine(cx - arm, cy, cx - arm + head, cy + wing, strokePaint)
        canvas.drawLine(cx + arm, cy, cx + arm - head, cy - wing, strokePaint)
        canvas.drawLine(cx + arm, cy, cx + arm - head, cy + wing, strokePaint)
        canvas.drawLine(cx, cy - arm, cx - wing, cy - arm + head, strokePaint)
        canvas.drawLine(cx, cy - arm, cx + wing, cy - arm + head, strokePaint)
        canvas.drawLine(cx, cy + arm, cx - wing, cy + arm - head, strokePaint)
        canvas.drawLine(cx, cy + arm, cx + wing, cy + arm - head, strokePaint)
    }

    private fun drawTextIBeamCursor(canvas: Canvas, s: Float) {
        val halfH = 10.5f * s
        val serif = 3.8f * s

        drawBeam(canvas, 1.0f * s, 1.8f * s, halfH, serif, COLOR_BEAM_SHADOW, 3.6f * s)
        drawBeam(canvas, 0f, 0f, halfH, serif, COLOR_OUTLINE_DARK, 3.2f * s)
        drawBeam(canvas, 0f, 0f, halfH, serif, COLOR_BEAM_CORE, 1.5f * s)
    }

    private fun drawBeam(
        canvas: Canvas,
        dx: Float,
        dy: Float,
        halfH: Float,
        serif: Float,
        color: Int,
        width: Float
    ) {
        strokePaint.shader = null
        strokePaint.color = color
        strokePaint.strokeWidth = width
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(dx, -halfH + dy, dx, halfH + dy, strokePaint)
        canvas.drawLine(-serif + dx, -halfH + dy, serif + dx, -halfH + dy, strokePaint)
        canvas.drawLine(-serif + dx, halfH + dy, serif + dx, halfH + dy, strokePaint)
    }

    private fun drawScrollBadgeCursor(canvas: Canvas, s: Float) {
        val cornerRadius = 8f * s

        // Drop shadow pill.
        fillPaint.shader = null
        fillPaint.color = COLOR_BEAM_SHADOW
        canvas.drawRoundRect(scrollShadowRectF, cornerRadius, cornerRadius, fillPaint)

        // Frosted glass pill body.
        fillPaint.shader = scrollBodyGradient
        fillPaint.color = Color.WHITE
        canvas.drawRoundRect(scrollRectF, cornerRadius, cornerRadius, fillPaint)
        fillPaint.shader = null

        // Liquid specular rim highlight.
        strokePaint.shader = scrollRimGradient
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 1.4f * s
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawRoundRect(scrollRectF, cornerRadius, cornerRadius, strokePaint)
        strokePaint.shader = null

        // Up chevron.
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 1.6f * s
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(scrollUpPath, strokePaint)

        // Center bead.
        fillPaint.shader = null
        fillPaint.color = COLOR_PRISM_CYAN
        canvas.drawCircle(0f, 0f, 2.1f * s, fillPaint)

        // Down chevron.
        canvas.drawPath(scrollDownPath, strokePaint)
    }

    private fun drawResizeDoubleArrowCursor(canvas: Canvas, angleDeg: Float, s: Float) {
        canvas.save()
        if (angleDeg != 0f) {
            canvas.rotate(angleDeg)
        }
        try {
            drawShadowedLiquidPath(canvas, resizeDoubleArrowPath, resizeGradient, s)
        } finally {
            canvas.restore()
        }
    }

    private fun drawShadowedLiquidPath(
        canvas: Canvas,
        path: Path,
        gradient: LinearGradient?,
        s: Float
    ) {
        canvas.save()
        canvas.translate(1.2f * s, 2.2f * s)
        fillPaint.shader = null
        fillPaint.color = COLOR_PATH_SHADOW
        canvas.drawPath(path, fillPaint)
        canvas.restore()

        fillPaint.shader = gradient
        fillPaint.color = Color.WHITE
        canvas.drawPath(path, fillPaint)
        fillPaint.shader = null

        strokePaint.shader = null
        strokePaint.color = COLOR_PATH_OUTLINE
        strokePaint.strokeWidth = 1.45f * s
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, strokePaint)
    }

    private companion object {
        const val CLICK_RIPPLE_DURATION_MS = 120L
        val FAST_OUT_SLOW_IN = PathInterpolator(0.4f, 0f, 0.2f, 1f)

        // Mirrors GlassPalette values without depending on Jetpack Compose Color.
        val COLOR_DEEP_OBSIDIAN = 0xFF070C17.toInt()
        val COLOR_GLASS_BORDER_HIGHLIGHT = 0x99DDF4FF.toInt()
        val COLOR_GLASS_BORDER_SUBTLE = 0x38A7DCFF.toInt()
        val COLOR_PRISM_CYAN = 0xFF72E8FF.toInt()
        val COLOR_PRISM_BLUE = 0xFF7AA7FF.toInt()
        val COLOR_PRISM_VIOLET = 0xFFA78BFA.toInt()

        val COLOR_SPECULAR_TOP = 0xFFF7FDFF.toInt()
        val COLOR_PATH_SHADOW = 0x8802060D.toInt()
        val COLOR_PATH_OUTLINE = 0xE0041224.toInt()
        val COLOR_TRANSFORM_SHADOW = 0xAA02060D.toInt()
        val COLOR_OUTLINE_DARK = 0xDD041020.toInt()
        val COLOR_DIAMOND_HUB = 0xFF061626.toInt()
        val COLOR_BEAM_SHADOW = 0x9902060D.toInt()
        val COLOR_BEAM_CORE = 0xFFF6FCFF.toInt()
        val COLOR_SCROLL_BODY_TOP = 0xE6142B47.toInt()
        val COLOR_SCROLL_BODY_BOTTOM = 0xD6081524.toInt()

        val HOLD_SWEEP_COLORS = intArrayOf(
            COLOR_PRISM_CYAN,
            COLOR_PRISM_BLUE,
            COLOR_PRISM_VIOLET,
            COLOR_PRISM_CYAN
        )

        fun withAlpha(color: Int, alpha: Float): Int {
            val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (a shl 24)
        }
    }
}
