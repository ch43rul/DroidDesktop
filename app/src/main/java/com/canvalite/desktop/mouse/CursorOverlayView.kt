package com.canvalite.desktop.mouse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class CursorOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var cursorX: Float = 200f
    private var cursorY: Float = 200f
    private var cursorVisible: Boolean = true
    private var dragLocked: Boolean = false
    private var activeModifierLabels: List<String> = emptyList()
    private var holdProgress: Float = 0f

    private var pulseAlpha: Int = 0
    private var pulseRadius: Float = 0f
    private var pulseColor: Int = Color.parseColor("#38BDF8")

    private val dp = resources.displayMetrics.density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * dp
        strokeJoin = Paint.Join.ROUND
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55000000")
        style = Paint.Style.FILL
    }

    private val dragRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B82F6")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * dp
    }

    private val holdTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 15, 23, 42)
        style = Paint.Style.STROKE
        strokeWidth = 3.4f * dp
    }

    private val holdGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(75, 168, 85, 247)
        style = Paint.Style.STROKE
        strokeWidth = 6f * dp
        strokeCap = Paint.Cap.ROUND
    }

    private val holdArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C084FC")
        style = Paint.Style.STROKE
        strokeWidth = 2.8f * dp
        strokeCap = Paint.Cap.ROUND
    }

    private val holdTipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5D0FE")
        style = Paint.Style.FILL
    }

    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * dp
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E60F172A")
        style = Paint.Style.FILL
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        textSize = 10f * dp
        isFakeBoldText = true
    }

    private val holdBadgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D8B4FE")
        textSize = 10f * dp
        isFakeBoldText = true
    }

    private val arrowPath = Path()
    private val shadowPath = Path()
    private val holdArcRect = RectF()

    private val pulseAnimator = object : Runnable {
        override fun run() {
            if (pulseAlpha > 15) {
                pulseAlpha = (pulseAlpha - 28).coerceAtLeast(0)
                pulseRadius += 2.6f * dp
                invalidate()
                postDelayed(this, 16)
            } else {
                pulseAlpha = 0
                invalidate()
            }
        }
    }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun updateState(
        x: Float,
        y: Float,
        visible: Boolean,
        isDragLocked: Boolean,
        modifiers: List<String>
    ) {
        cursorX = x
        cursorY = y
        cursorVisible = visible
        dragLocked = isDragLocked
        activeModifierLabels = modifiers
        invalidate()
    }

    fun setHoldProgress(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        if (abs(clamped - holdProgress) > 0.002f || (clamped == 0f && holdProgress != 0f)) {
            holdProgress = clamped
            invalidate()
        }
    }

    fun triggerClickPulse(isRightClick: Boolean) {
        removeCallbacks(pulseAnimator)
        pulseColor = if (isRightClick) Color.parseColor("#A855F7") else Color.parseColor("#38BDF8")
        pulseAlpha = 230
        pulseRadius = 4f * dp
        post(pulseAnimator)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorVisible) return

        if (pulseAlpha > 0) {
            pulsePaint.color = pulseColor
            pulsePaint.alpha = pulseAlpha
            canvas.drawCircle(cursorX, cursorY, pulseRadius, pulsePaint)
        }

        if (holdProgress > 0f) {
            val radius = 13.5f * dp
            holdArcRect.set(
                cursorX - radius,
                cursorY - radius,
                cursorX + radius,
                cursorY + radius
            )
            canvas.drawCircle(cursorX, cursorY, radius, holdTrackPaint)
            val sweep = (360f * holdProgress).coerceIn(1f, 360f)
            canvas.drawArc(holdArcRect, -90f, sweep, false, holdGlowPaint)
            canvas.drawArc(holdArcRect, -90f, sweep, false, holdArcPaint)

            val endRad = Math.toRadians((-90f + sweep).toDouble())
            val tipX = cursorX + radius * cos(endRad).toFloat()
            val tipY = cursorY + radius * sin(endRad).toFloat()
            canvas.drawCircle(tipX, tipY, 2.2f * dp, holdTipPaint)
        }

        if (dragLocked) {
            canvas.drawCircle(cursorX, cursorY, 9f * dp, dragRingPaint)
        }

        val scale = dp * 1.15f
        buildArrowPath(arrowPath, cursorX, cursorY, scale)
        buildArrowPath(shadowPath, cursorX + 1.5f * dp, cursorY + 2f * dp, scale)

        canvas.drawPath(shadowPath, shadowPaint)
        canvas.drawPath(arrowPath, fillPaint)
        canvas.drawPath(arrowPath, strokePaint)

        val tags = buildList {
            if (dragLocked) add("DRAG")
            addAll(activeModifierLabels)
        }
        if (tags.isNotEmpty()) {
            drawCursorBadge(canvas, tags.joinToString("+"), badgeTextPaint)
        } else if (holdProgress > 0.08f) {
            drawCursorBadge(canvas, "KANAN", holdBadgeTextPaint)
        }
    }

    private fun drawCursorBadge(canvas: Canvas, label: String, textPaint: Paint) {
        val textW = textPaint.measureText(label)
        val padX = 6f * dp
        val bx = (cursorX + 14f * dp).coerceIn(4f, (width - textW - padX * 2 - 4f).coerceAtLeast(4f))
        val by = (cursorY + 22f * dp).coerceIn(4f, (height - 20f * dp).coerceAtLeast(4f))
        canvas.drawRoundRect(
            bx,
            by,
            bx + textW + padX * 2,
            by + 16f * dp,
            6f * dp,
            6f * dp,
            badgeBgPaint
        )
        canvas.drawText(label, bx + padX, by + 11.5f * dp, textPaint)
    }

    private fun buildArrowPath(path: Path, x: Float, y: Float, s: Float) {
        path.reset()
        path.moveTo(x, y)
        path.lineTo(x, y + 18f * s)
        path.lineTo(x + 4.5f * s, y + 13.8f * s)
        path.lineTo(x + 7.8f * s, y + 20.5f * s)
        path.lineTo(x + 10.6f * s, y + 19.2f * s)
        path.lineTo(x + 7.2f * s, y + 12.6f * s)
        path.lineTo(x + 13.2f * s, y + 12.6f * s)
        path.close()
    }
}
