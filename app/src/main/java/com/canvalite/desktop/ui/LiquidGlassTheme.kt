package com.canvalite.desktop.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Custom Canvas shader Drawable approximating Apple Liquid Glass:
 * - Translucent crystalline glass body (or concave recessed groove for tactile controls)
 * - Overhead curved specular meniscus + top-left optical dispersion + bottom-right caustic bounce
 * - Directional SweepGradient specular rim + vertical gradient inner edge bevel
 * - Optional animated specular shimmer sweep & press glow via triggerLiquidPulse() / setPressGlow()
 */
class LiquidGlassDrawable(
    private val cornerRadiusPx: Float,
    private val bodyOpacity: Float = 0.52f,
    private val tintColor: Int = Color.rgb(18, 24, 38),
    private val isSelectedGlass: Boolean = false,
    private val accentColor: Int? = null,
    private val density: Float = 2f,
    private val recessedGroove: Boolean = false
) : Drawable() {

    private val rect = RectF()
    private val strokeRect = RectF()
    private val innerRect = RectF()
    private val clipPath = Path()
    private val shimmerMatrix = Matrix()

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val meniscusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val topRefractionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.2f * density).coerceAtLeast(1.25f)
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (0.75f * density).coerceAtLeast(0.85f)
    }
    private val pulseRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.6f * density).coerceAtLeast(1.6f)
    }

    private var shimmerShader: LinearGradient? = null
    private var cachedW = -1
    private var cachedH = -1

    private var pulseProgress: Float = 0f
    private var pulseIntensity: Float = 1f
    private var pressGlow: Float = 0f
    private var pulseAnimator: ValueAnimator? = null
    private var masterAlpha: Int = 255

    fun triggerLiquidPulse(intensity: Float = 1f) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        pulseAnimator?.cancel()
        pulseIntensity = intensity.coerceIn(0.3f, 1.8f)
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                pulseProgress = anim.animatedValue as Float
                invalidateSelf()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pulseProgress = 0f
                    pulseAnimator = null
                    invalidateSelf()
                }

                override fun onAnimationCancel(animation: Animator) {
                    pulseProgress = 0f
                    pulseAnimator = null
                }
            })
            start()
        }
    }

    fun setPressGlow(glow: Float) {
        val clamped = glow.coerceIn(0f, 1f)
        if (clamped != pressGlow) {
            pressGlow = clamped
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        updateShaders(bounds)
    }

    private fun updateShaders(bounds: Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        if (w.toInt() == cachedW && h.toInt() == cachedH) return
        cachedW = w.toInt()
        cachedH = h.toInt()

        rect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        val halfStroke = rimPaint.strokeWidth * 0.5f
        strokeRect.set(
            rect.left + halfStroke,
            rect.top + halfStroke,
            rect.right - halfStroke,
            rect.bottom - halfStroke
        )
        val inset = rimPaint.strokeWidth * 1.45f
        innerRect.set(
            rect.left + inset,
            rect.top + inset,
            rect.right - inset,
            rect.bottom - inset
        )

        val effectiveRadius = min(cornerRadiusPx, min(w, h) * 0.5f)
        clipPath.reset()
        clipPath.addRoundRect(rect, effectiveRadius, effectiveRadius, Path.Direction.CW)

        val op = bodyOpacity.coerceIn(0.18f, 0.96f)
        if (recessedGroove) {
            bodyPaint.shader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                intArrayOf(
                    Color.argb((190 * op).toInt().coerceIn(70, 235), 4, 8, 16),
                    Color.argb((155 * op).toInt().coerceIn(50, 210), 10, 16, 28),
                    Color.argb((175 * op).toInt().coerceIn(60, 225), 18, 28, 46)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else if (isSelectedGlass) {
            val topC = accentColor?.let { withAlpha(it, (175 * op).toInt().coerceIn(52, 224)) }
                ?: Color.argb((136 * op).toInt().coerceIn(48, 180), 255, 255, 255)
            val midC = accentColor?.let { withAlpha(it, (124 * op).toInt().coerceIn(36, 186)) }
                ?: Color.argb((96 * op).toInt().coerceIn(34, 145), 226, 238, 255)
            val botC = accentColor?.let { withAlpha(it, (108 * op).toInt().coerceIn(32, 175)) }
                ?: Color.argb((84 * op).toInt().coerceIn(28, 132), 205, 224, 248)
            bodyPaint.shader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                intArrayOf(topC, midC, botC),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            val r = Color.red(tintColor)
            val g = Color.green(tintColor)
            val b = Color.blue(tintColor)
            bodyPaint.shader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                intArrayOf(
                    Color.argb((156 * op).toInt().coerceIn(32, 236), (r + 22).coerceAtMost(255), (g + 26).coerceAtMost(255), (b + 34).coerceAtMost(255)),
                    Color.argb((122 * op).toInt().coerceIn(24, 220), r, g, b),
                    Color.argb((142 * op).toInt().coerceIn(28, 228), (r + 12).coerceAtMost(255), (g + 18).coerceAtMost(255), (b + 28).coerceAtMost(255))
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Top curved specular meniscus sheen
        meniscusPaint.shader = if (recessedGroove) {
            LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                intArrayOf(Color.argb(56, 0, 0, 0), Color.TRANSPARENT, Color.argb(38, 185, 225, 255)),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                0f, rect.top, 0f, rect.top + h * 0.54f,
                intArrayOf(
                    Color.argb(if (isSelectedGlass) 104 else 74, 255, 255, 255),
                    Color.argb(if (isSelectedGlass) 32 else 22, 240, 248, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.36f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Top-left cool optical refraction bloom
        topRefractionPaint.shader = if (recessedGroove) {
            null
        } else {
            RadialGradient(
                rect.left + w * 0.24f,
                rect.top + h * 0.16f,
                maxOf(w, h) * 0.58f,
                intArrayOf(
                    accentColor?.let { withAlpha(it, if (isSelectedGlass) 64 else 38) }
                        ?: Color.argb(if (isSelectedGlass) 58 else 36, 224, 244, 255),
                    Color.TRANSPARENT
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }

        // Subtle refractive caustic light bounce along bottom-right curve
        causticPaint.shader = RadialGradient(
            rect.centerX() + w * 0.14f,
            rect.bottom + h * 0.12f,
            maxOf(w, h) * 0.72f,
            intArrayOf(
                accentColor?.let { withAlpha(it, if (recessedGroove) 34 else 62) }
                    ?: Color.argb(if (recessedGroove) 24 else 44, 185, 225, 255),
                Color.TRANSPARENT
            ),
            null,
            Shader.TileMode.CLAMP
        )

        // Pre-built traveling diagonal shimmer ribbon (shifted via setLocalMatrix during pulse)
        val span = maxOf(w, h) * 0.75f
        shimmerShader = LinearGradient(
            -span, -span * 0.4f, span, span * 0.4f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(45, 210, 238, 255),
                Color.argb(128, 255, 255, 255),
                Color.argb(45, 210, 238, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        shimmerPaint.shader = shimmerShader

        // Smooth inner edge bevel highlight
        innerRimPaint.shader = LinearGradient(
            0f, rect.top, 0f, rect.bottom,
            intArrayOf(
                Color.argb(if (recessedGroove) 18 else if (isSelectedGlass) 115 else 78, 255, 255, 255),
                Color.argb(if (recessedGroove) 12 else 24, 220, 236, 255),
                Color.argb(if (recessedGroove) 48 else 46, 200, 228, 255)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        // Directional SweepGradient specular rim
        val brightRim = accentColor?.let { withAlpha(it, 238) }
            ?: Color.argb(if (isSelectedGlass) 232 else 188, 255, 255, 255)
        val softRim = Color.argb(if (recessedGroove) 45 else if (isSelectedGlass) 105 else 54, 220, 235, 255)
        val bounceRim = accentColor?.let { withAlpha(it, 155) }
            ?: Color.argb(if (isSelectedGlass) 175 else 128, 240, 248, 255)
        rimPaint.shader = SweepGradient(
            rect.centerX(),
            rect.centerY(),
            intArrayOf(softRim, bounceRim, softRim, brightRim, brightRim, softRim),
            floatArrayOf(0f, 0.14f, 0.36f, 0.62f, 0.80f, 1f)
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (cachedW != bounds.width() || cachedH != bounds.height()) {
            updateShaders(bounds)
        }
        val r = min(cornerRadiusPx, min(rect.width(), rect.height()) * 0.5f)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(rect, bodyPaint)
        canvas.drawRect(rect, meniscusPaint)
        if (topRefractionPaint.shader != null) {
            canvas.drawRect(rect, topRefractionPaint)
        }
        canvas.drawRect(rect, causticPaint)

        // Interactive press glow + traveling specular shimmer phase
        val pulseEnvelope = if (pulseProgress > 0f) sin(pulseProgress * PI).toFloat().coerceIn(0f, 1f) else 0f
        val glowAlphaScale = maxOf(pressGlow * 0.55f, pulseEnvelope * 0.85f * pulseIntensity).coerceIn(0f, 1f)
        if (glowAlphaScale > 0.01f && shimmerShader != null) {
            val sweepX = if (pulseProgress > 0f) {
                rect.left - rect.width() * 0.3f + (rect.width() * 1.6f) * pulseProgress
            } else {
                rect.centerX()
            }
            val sweepY = rect.top + rect.height() * 0.5f
            shimmerMatrix.setTranslate(sweepX, sweepY)
            shimmerShader?.setLocalMatrix(shimmerMatrix)
            shimmerPaint.alpha = ((175f * glowAlphaScale).toInt() * masterAlpha / 255).coerceIn(0, 255)
            canvas.drawRect(rect, shimmerPaint)
        }
        canvas.restore()

        val inset = rimPaint.strokeWidth * 1.45f
        if (rect.width() > inset * 4 && rect.height() > inset * 4) {
            canvas.drawRoundRect(
                innerRect,
                (r - inset).coerceAtLeast(0f),
                (r - inset).coerceAtLeast(0f),
                innerRimPaint
            )
        }
        canvas.drawRoundRect(strokeRect, r, r, rimPaint)

        if (glowAlphaScale > 0.02f) {
            val glowColor = accentColor ?: Color.rgb(186, 230, 253)
            pulseRimPaint.color = glowColor
            pulseRimPaint.alpha = ((150f * glowAlphaScale).toInt() * masterAlpha / 255).coerceIn(0, 255)
            canvas.drawRoundRect(strokeRect, r, r, pulseRimPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        masterAlpha = alpha.coerceIn(0, 255)
        bodyPaint.alpha = masterAlpha
        meniscusPaint.alpha = masterAlpha
        topRefractionPaint.alpha = masterAlpha
        causticPaint.alpha = masterAlpha
        rimPaint.alpha = masterAlpha
        innerRimPaint.alpha = masterAlpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bodyPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}

object LiquidGlassTheme {

    private val activeAnimations = WeakHashMap<View, Animator>()

    fun createGlassSurface(
        context: Context,
        cornerRadiusDp: Float = 24f,
        bodyOpacity: Float = 0.56f,
        accentStrokeColor: Int? = null
    ): Drawable {
        val dp = context.resources.displayMetrics.density
        return LiquidGlassDrawable(
            cornerRadiusPx = cornerRadiusDp * dp,
            bodyOpacity = bodyOpacity,
            isSelectedGlass = false,
            accentColor = accentStrokeColor,
            density = dp
        )
    }

    fun createGlassPill(
        context: Context,
        cornerRadiusDp: Float = 999f,
        isSelected: Boolean = false,
        accentColor: Int? = null,
        bodyOpacity: Float? = null
    ): Drawable {
        val dp = context.resources.displayMetrics.density
        return LiquidGlassDrawable(
            cornerRadiusPx = cornerRadiusDp * dp,
            bodyOpacity = bodyOpacity ?: if (isSelected) 0.76f else 0.38f,
            isSelectedGlass = isSelected,
            accentColor = accentColor,
            density = dp
        )
    }

    fun createGlassCircle(
        context: Context,
        isSelected: Boolean = false,
        accentColor: Int? = null,
        bodyOpacity: Float = 0.66f
    ): Drawable {
        val dp = context.resources.displayMetrics.density
        return LiquidGlassDrawable(
            cornerRadiusPx = 999f * dp,
            bodyOpacity = bodyOpacity,
            isSelectedGlass = isSelected,
            accentColor = accentColor,
            density = dp
        )
    }

    fun createRecessedGlassTrack(
        context: Context,
        cornerRadiusDp: Float = 999f,
        accentColor: Int? = null
    ): Drawable {
        val dp = context.resources.displayMetrics.density
        return LiquidGlassDrawable(
            cornerRadiusPx = cornerRadiusDp * dp,
            bodyOpacity = 0.78f,
            tintColor = Color.rgb(8, 12, 22),
            isSelectedGlass = false,
            accentColor = accentColor,
            density = dp,
            recessedGroove = true
        )
    }

    fun createSegmentedTrack(context: Context): Drawable {
        val dp = context.resources.displayMetrics.density
        return LiquidGlassDrawable(
            cornerRadiusPx = 999f * dp,
            bodyOpacity = 0.42f,
            tintColor = Color.rgb(10, 14, 24),
            isSelectedGlass = false,
            density = dp
        )
    }

    fun applyGlassElevation(view: View, elevationDp: Float = 16f) {
        val dp = view.resources.displayMetrics.density
        view.elevation = elevationDp * dp
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.outlineAmbientShadowColor = Color.argb(85, 0, 0, 0)
            view.outlineSpotShadowColor = Color.argb(120, 0, 0, 0)
        }
    }

    fun triggerLiquidJellyDown(view: View) {
        cancelLiquidAnimations(view)
        (view.background as? LiquidGlassDrawable)?.setPressGlow(0.8f)
        val downSet = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 0.88f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 0.94f)
            )
            duration = 82L
            interpolator = DecelerateInterpolator(1.5f)
        }
        trackAndStart(view, downSet)
    }

    fun triggerLiquidJellyRelease(view: View, withPulse: Boolean = true) {
        cancelLiquidAnimations(view)
        (view.background as? LiquidGlassDrawable)?.apply {
            setPressGlow(0f)
            if (withPulse) triggerLiquidPulse(1.0f)
        }
        val recoil1 = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1.07f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 0.95f)
            )
            duration = 105L
            interpolator = OvershootInterpolator(1.35f)
        }
        val recoil2 = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, 1.07f, 0.98f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.95f, 1.02f)
            )
            duration = 105L
            interpolator = OvershootInterpolator(1.5f)
        }
        val settle = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, 0.98f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 1.02f, 1f)
            )
            duration = 125L
            interpolator = OvershootInterpolator(1.8f)
        }
        val fullSet = AnimatorSet().apply {
            playSequentially(recoil1, recoil2, settle)
        }
        trackAndStart(view, fullSet)
    }

    /**
     * Multi-axis liquid jelly squash-and-stretch press feedback:
     * down (0.88f, 0.94f) -> asymmetric recoil (1.07f / 0.95f) -> (0.98f / 1.02f) -> (1f / 1f).
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachLiquidJellyPress(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> triggerLiquidJellyDown(v)
                MotionEvent.ACTION_UP -> triggerLiquidJellyRelease(v, withPulse = true)
                MotionEvent.ACTION_CANCEL -> triggerLiquidJellyRelease(v, withPulse = false)
            }
            false
        }
    }

    /**
     * Liquid bounce morph helper for state transitions (mode/tab/workspace selection).
     */
    fun animateLiquidMorph(view: View) {
        cancelLiquidAnimations(view)
        (view.background as? LiquidGlassDrawable)?.triggerLiquidPulse(1.15f)
        val popOut = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1.08f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 0.93f)
            )
            duration = 95L
            interpolator = DecelerateInterpolator(1.4f)
        }
        val counter = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, 1.08f, 0.98f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.93f, 1.03f)
            )
            duration = 105L
            interpolator = OvershootInterpolator(1.6f)
        }
        val settle = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, 0.98f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 1.03f, 1f)
            )
            duration = 120L
            interpolator = OvershootInterpolator(1.9f)
        }
        val morphSet = AnimatorSet().apply {
            playSequentially(popOut, counter, settle)
        }
        trackAndStart(view, morphSet)
    }

    /**
     * Backwards-compatible entry point upgraded to multi-axis liquid jelly feedback.
     */
    fun attachSpringTouchFeedback(view: View) {
        attachLiquidJellyPress(view)
    }

    private fun cancelLiquidAnimations(view: View) {
        view.animate().cancel()
        activeAnimations.remove(view)?.cancel()
    }

    private fun trackAndStart(view: View, animator: Animator) {
        activeAnimations[view] = animator
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (activeAnimations[view] === animation) {
                    activeAnimations.remove(view)
                }
            }

            override fun onAnimationCancel(animation: Animator) {
                if (activeAnimations[view] === animation) {
                    activeAnimations.remove(view)
                }
            }
        })
        animator.start()
    }
}

/**
 * Monochrome crisp vector icons drawn via Canvas on a 24x24 virtual grid
 * so radial hub petals, center bubble, mouse bar, and top strip stay sharp at any DPI.
 */
enum class GlassIcon {
    TouchFinger,
    TrackpadCross,
    OtgUsbPlug,
    MenuLines,
    TopBarWindow,
    MouseIcon,
    CommandKey,
    DragTarget,
    MouseRightClick,
    ZoomIn,
    ZoomOut,
    BackArrow,
    ShiftUp,
    CtrlCaret,
    AltOpt,
    Undo,
    Redo,
    Copy,
    Paste,
    Delete,
    Keyboard,
    CloseX,
    CollapseUp
}

class GlassIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    initialIcon: GlassIcon = GlassIcon.TrackpadCross,
    private val defaultSizeDp: Float = 22f
) : View(context, attrs) {

    var icon: GlassIcon = initialIcon
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var iconTint: Int = Color.WHITE
        set(value) {
            if (field != value) {
                field = value
                strokePaint.color = value
                fillPaint.color = value
                invalidate()
            }
        }

    var strokeUnits: Float = 1.95f
        set(value) {
            if (field != value) {
                field = value
                strokePaint.strokeWidth = value
                invalidate()
            }
        }

    private val dp = resources.displayMetrics.density
    private val iconPath = Path()
    private val auxPath = Path()
    private val tempRect = RectF()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokeUnits
        color = iconTint
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = iconTint
    }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (defaultSizeDp * dp).roundToInt().coerceAtLeast(1)
        setMeasuredDimension(
            resolveSize(desired, widthMeasureSpec),
            resolveSize(desired, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availW <= 1f || availH <= 1f) return

        val box = min(availW, availH)
        val scale = box / 24f
        val offsetX = paddingLeft + (availW - box) * 0.5f
        val offsetY = paddingTop + (availH - box) * 0.5f

        strokePaint.color = iconTint
        strokePaint.strokeWidth = strokeUnits
        fillPaint.color = iconTint
        fillPaint.alpha = Color.alpha(iconTint)

        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(scale, scale)

        when (icon) {
            GlassIcon.TouchFinger -> {
                // Tap ripple arc above fingertip
                tempRect.set(8.2f, 2.0f, 15.8f, 9.2f)
                canvas.drawArc(tempRect, 205f, 130f, false, strokePaint)
                // Clean pointing hand silhouette
                iconPath.reset()
                iconPath.moveTo(9.8f, 20.6f)
                iconPath.lineTo(6.3f, 15.2f)
                iconPath.quadTo(5.8f, 13.6f, 7.6f, 13.6f)
                iconPath.lineTo(10.0f, 15.0f)
                iconPath.lineTo(10.0f, 6.2f)
                iconPath.arcTo(tempRect.apply { set(10.0f, 4.2f, 14.0f, 8.2f) }, 180f, 180f, false)
                iconPath.lineTo(14.0f, 11.8f)
                iconPath.lineTo(17.8f, 12.2f)
                iconPath.quadTo(19.6f, 12.5f, 19.3f, 14.8f)
                iconPath.lineTo(18.6f, 18.8f)
                iconPath.quadTo(18.1f, 20.6f, 16.0f, 20.6f)
                iconPath.close()
                canvas.drawPath(iconPath, strokePaint)
            }

            GlassIcon.TrackpadCross -> {
                canvas.drawCircle(12f, 12f, 5.8f, strokePaint)
                canvas.drawLine(12f, 2.6f, 12f, 7.6f, strokePaint)
                canvas.drawLine(12f, 16.4f, 12f, 21.4f, strokePaint)
                canvas.drawLine(2.6f, 12f, 7.6f, 12f, strokePaint)
                canvas.drawLine(16.4f, 12f, 21.4f, 12f, strokePaint)
                canvas.drawCircle(12f, 12f, 1.9f, fillPaint)
            }

            GlassIcon.OtgUsbPlug -> {
                // Classic USB trident symbol
                canvas.drawCircle(12f, 19.2f, 2.0f, fillPaint)
                canvas.drawLine(12f, 17.5f, 12f, 5.0f, strokePaint)
                // Top arrowhead
                iconPath.reset()
                iconPath.moveTo(12f, 2.4f)
                iconPath.lineTo(9.4f, 6.2f)
                iconPath.lineTo(14.6f, 6.2f)
                iconPath.close()
                canvas.drawPath(iconPath, fillPaint)
                // Left square branch
                iconPath.reset()
                iconPath.moveTo(12f, 14.6f)
                iconPath.lineTo(7.2f, 11.4f)
                iconPath.lineTo(7.2f, 8.4f)
                canvas.drawPath(iconPath, strokePaint)
                tempRect.set(5.6f, 5.6f, 8.8f, 8.8f)
                canvas.drawRoundRect(tempRect, 0.7f, 0.7f, fillPaint)
                // Right circle branch
                iconPath.reset()
                iconPath.moveTo(12f, 12.2f)
                iconPath.lineTo(16.8f, 9.2f)
                iconPath.lineTo(16.8f, 7.4f)
                canvas.drawPath(iconPath, strokePaint)
                canvas.drawCircle(16.8f, 6.3f, 1.7f, fillPaint)
            }

            GlassIcon.MenuLines -> {
                canvas.drawLine(4.5f, 6.8f, 19.5f, 6.8f, strokePaint)
                canvas.drawLine(4.5f, 12.0f, 19.5f, 12.0f, strokePaint)
                canvas.drawLine(4.5f, 17.2f, 19.5f, 17.2f, strokePaint)
            }

            GlassIcon.TopBarWindow -> {
                tempRect.set(3.5f, 4.5f, 20.5f, 19.5f)
                canvas.drawRoundRect(tempRect, 2.8f, 2.8f, strokePaint)
                canvas.drawLine(3.5f, 9.5f, 20.5f, 9.5f, strokePaint)
                tempRect.set(5.6f, 6.1f, 11.2f, 7.9f)
                canvas.drawRoundRect(tempRect, 0.9f, 0.9f, fillPaint)
                canvas.drawLine(13.2f, 7.0f, 17.8f, 7.0f, strokePaint)
            }

            GlassIcon.MouseIcon -> {
                tempRect.set(6.5f, 3.2f, 17.5f, 20.8f)
                canvas.drawRoundRect(tempRect, 5.5f, 5.5f, strokePaint)
                canvas.drawLine(12f, 6.6f, 12f, 10.2f, strokePaint)
            }

            GlassIcon.CommandKey -> {
                canvas.drawLine(9f, 6.5f, 9f, 17.5f, strokePaint)
                canvas.drawLine(15f, 6.5f, 15f, 17.5f, strokePaint)
                canvas.drawLine(6.5f, 9f, 17.5f, 9f, strokePaint)
                canvas.drawLine(6.5f, 15f, 17.5f, 15f, strokePaint)
                tempRect.set(4f, 4f, 9f, 9f)
                canvas.drawArc(tempRect, 90f, 270f, false, strokePaint)
                tempRect.set(15f, 4f, 20f, 9f)
                canvas.drawArc(tempRect, 180f, 270f, false, strokePaint)
                tempRect.set(15f, 15f, 20f, 20f)
                canvas.drawArc(tempRect, 270f, 270f, false, strokePaint)
                tempRect.set(4f, 15f, 9f, 20f)
                canvas.drawArc(tempRect, 0f, 270f, false, strokePaint)
            }

            GlassIcon.DragTarget -> {
                // 4-way directional drag arrows
                canvas.drawLine(12f, 4.0f, 12f, 20.0f, strokePaint)
                canvas.drawLine(4.0f, 12f, 20.0f, 12f, strokePaint)
                // Top chevron
                iconPath.reset()
                iconPath.moveTo(9.4f, 6.4f)
                iconPath.lineTo(12f, 3.8f)
                iconPath.lineTo(14.6f, 6.4f)
                // Bottom chevron
                iconPath.moveTo(9.4f, 17.6f)
                iconPath.lineTo(12f, 20.2f)
                iconPath.lineTo(14.6f, 17.6f)
                // Left chevron
                iconPath.moveTo(6.4f, 9.4f)
                iconPath.lineTo(3.8f, 12f)
                iconPath.lineTo(6.4f, 14.6f)
                // Right chevron
                iconPath.moveTo(17.6f, 9.4f)
                iconPath.lineTo(20.2f, 12f)
                iconPath.lineTo(17.6f, 14.6f)
                canvas.drawPath(iconPath, strokePaint)
            }

            GlassIcon.MouseRightClick -> {
                // Filled top-right quadrant for right mouse button
                iconPath.reset()
                iconPath.moveTo(12f, 3.2f)
                tempRect.set(6.5f, 3.2f, 17.5f, 14.2f)
                iconPath.arcTo(tempRect, -90f, 90f, false)
                iconPath.lineTo(17.5f, 11.2f)
                iconPath.lineTo(12f, 11.2f)
                iconPath.close()
                fillPaint.alpha = (Color.alpha(iconTint) * 0.85f).roundToInt().coerceIn(0, 255)
                canvas.drawPath(iconPath, fillPaint)
                fillPaint.alpha = Color.alpha(iconTint)

                tempRect.set(6.5f, 3.2f, 17.5f, 20.8f)
                canvas.drawRoundRect(tempRect, 5.5f, 5.5f, strokePaint)
                canvas.drawLine(6.5f, 11.2f, 17.5f, 11.2f, strokePaint)
                canvas.drawLine(12f, 3.2f, 12f, 11.2f, strokePaint)
            }

            GlassIcon.ZoomIn -> {
                canvas.drawCircle(10.5f, 10.5f, 5.8f, strokePaint)
                canvas.drawLine(14.8f, 14.8f, 19.8f, 19.8f, strokePaint)
                canvas.drawLine(8.0f, 10.5f, 13.0f, 10.5f, strokePaint)
                canvas.drawLine(10.5f, 8.0f, 10.5f, 13.0f, strokePaint)
            }

            GlassIcon.ZoomOut -> {
                canvas.drawCircle(10.5f, 10.5f, 5.8f, strokePaint)
                canvas.drawLine(14.8f, 14.8f, 19.8f, 19.8f, strokePaint)
                canvas.drawLine(8.0f, 10.5f, 13.0f, 10.5f, strokePaint)
            }

            GlassIcon.BackArrow -> {
                iconPath.reset()
                iconPath.moveTo(7.5f, 18.2f)
                iconPath.lineTo(14.2f, 18.2f)
                tempRect.set(9.8f, 9.2f, 18.8f, 18.2f)
                iconPath.arcTo(tempRect, 90f, -180f, false)
                iconPath.lineTo(5.6f, 9.2f)
                canvas.drawPath(iconPath, strokePaint)

                auxPath.reset()
                auxPath.moveTo(9.0f, 5.9f)
                auxPath.lineTo(5.4f, 9.2f)
                auxPath.lineTo(9.0f, 12.5f)
                canvas.drawPath(auxPath, strokePaint)
            }

            GlassIcon.ShiftUp -> {
                iconPath.reset()
                iconPath.moveTo(12f, 4.2f)
                iconPath.lineTo(19.4f, 12.0f)
                iconPath.lineTo(15.4f, 12.0f)
                iconPath.lineTo(15.4f, 19.4f)
                iconPath.lineTo(8.6f, 19.4f)
                iconPath.lineTo(8.6f, 12.0f)
                iconPath.lineTo(4.6f, 12.0f)
                iconPath.close()
                canvas.drawPath(iconPath, strokePaint)
            }

            GlassIcon.CtrlCaret -> {
                iconPath.reset()
                iconPath.moveTo(5.4f, 15.2f)
                iconPath.lineTo(12.0f, 7.8f)
                iconPath.lineTo(18.6f, 15.2f)
                canvas.drawPath(iconPath, strokePaint)
            }

            GlassIcon.AltOpt -> {
                iconPath.reset()
                iconPath.moveTo(4.2f, 7.6f)
                iconPath.lineTo(8.8f, 7.6f)
                iconPath.lineTo(15.4f, 16.4f)
                iconPath.lineTo(19.8f, 16.4f)
                canvas.drawPath(iconPath, strokePaint)
                canvas.drawLine(14.2f, 7.6f, 19.8f, 7.6f, strokePaint)
            }

            GlassIcon.Undo -> {
                tempRect.set(5.4f, 7.8f, 18.8f, 20.6f)
                canvas.drawArc(tempRect, -150f, 138f, false, strokePaint)
                iconPath.reset()
                iconPath.moveTo(5.6f, 6.6f)
                iconPath.lineTo(6.1f, 11.0f)
                iconPath.lineTo(10.5f, 10.4f)
                canvas.drawPath(iconPath, strokePaint)
            }

            GlassIcon.Redo -> {
                tempRect.set(5.2f, 7.8f, 18.6f, 20.6f)
                canvas.drawArc(tempRect, -30f, -138f, false, strokePaint)
                iconPath.reset()
                iconPath.moveTo(18.4f, 6.6f)
                iconPath.lineTo(17.9f, 11.0f)
                iconPath.lineTo(13.5f, 10.4f)
                canvas.drawPath(iconPath, strokePaint)
            }

            GlassIcon.Copy -> {
                iconPath.reset()
                iconPath.moveTo(15.4f, 6.2f)
                iconPath.lineTo(15.4f, 4.4f)
                iconPath.lineTo(6.0f, 4.4f)
                iconPath.lineTo(6.0f, 15.8f)
                iconPath.lineTo(7.4f, 15.8f)
                canvas.drawPath(iconPath, strokePaint)
                tempRect.set(8.6f, 7.6f, 18.4f, 19.6f)
                canvas.drawRoundRect(tempRect, 1.8f, 1.8f, strokePaint)
            }

            GlassIcon.Paste -> {
                tempRect.set(5.6f, 5.6f, 18.4f, 20.0f)
                canvas.drawRoundRect(tempRect, 2.0f, 2.0f, strokePaint)
                tempRect.set(9.0f, 3.6f, 15.0f, 6.8f)
                canvas.drawRoundRect(tempRect, 1.1f, 1.1f, strokePaint)
                canvas.drawLine(9.0f, 11.5f, 15.0f, 11.5f, strokePaint)
                canvas.drawLine(9.0f, 15.2f, 13.5f, 15.2f, strokePaint)
            }

            GlassIcon.Delete -> {
                canvas.drawLine(5.0f, 7.2f, 19.0f, 7.2f, strokePaint)
                iconPath.reset()
                iconPath.moveTo(9.4f, 7.2f)
                iconPath.lineTo(9.4f, 4.6f)
                iconPath.lineTo(14.6f, 4.6f)
                iconPath.lineTo(14.6f, 7.2f)
                canvas.drawPath(iconPath, strokePaint)

                auxPath.reset()
                auxPath.moveTo(7.0f, 7.2f)
                auxPath.lineTo(8.1f, 19.4f)
                auxPath.lineTo(15.9f, 19.4f)
                auxPath.lineTo(17.0f, 7.2f)
                canvas.drawPath(auxPath, strokePaint)

                canvas.drawLine(10.5f, 10.6f, 10.8f, 16.2f, strokePaint)
                canvas.drawLine(13.5f, 10.6f, 13.2f, 16.2f, strokePaint)
            }

            GlassIcon.Keyboard -> {
                tempRect.set(2.8f, 5.6f, 21.2f, 18.4f)
                canvas.drawRoundRect(tempRect, 2.2f, 2.2f, strokePaint)
                val keyR = 0.95f
                canvas.drawCircle(6.5f, 9.4f, keyR, fillPaint)
                canvas.drawCircle(10.1f, 9.4f, keyR, fillPaint)
                canvas.drawCircle(13.8f, 9.4f, keyR, fillPaint)
                canvas.drawCircle(17.5f, 9.4f, keyR, fillPaint)
                canvas.drawCircle(6.5f, 12.6f, keyR, fillPaint)
                canvas.drawCircle(10.1f, 12.6f, keyR, fillPaint)
                canvas.drawCircle(13.8f, 12.6f, keyR, fillPaint)
                canvas.drawCircle(17.5f, 12.6f, keyR, fillPaint)
                canvas.drawLine(7.8f, 15.6f, 16.2f, 15.6f, strokePaint)
            }

            GlassIcon.CloseX -> {
                canvas.drawLine(7.2f, 7.2f, 16.8f, 16.8f, strokePaint)
                canvas.drawLine(16.8f, 7.2f, 7.2f, 16.8f, strokePaint)
            }

            GlassIcon.CollapseUp -> {
                iconPath.reset()
                iconPath.moveTo(6.4f, 14.6f)
                iconPath.lineTo(12.0f, 8.6f)
                iconPath.lineTo(17.6f, 14.6f)
                canvas.drawPath(iconPath, strokePaint)
            }
        }
        canvas.restore()
    }
}

