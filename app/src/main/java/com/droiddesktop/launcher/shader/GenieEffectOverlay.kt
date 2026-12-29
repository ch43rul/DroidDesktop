package com.droiddesktop.launcher.shader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.droiddesktop.launcher.tiling.PixelRect

/**
 * Non-touchable full-screen native Canvas overlay rendering a crisp 80ms frame-synced
 * Caustic Bloom rim & taskbar anchor pulse aligned directly to real window bounds.
 *
 * Replaces the previous 165ms ComposeView/RenderNode/GENIE_WARP_AGSL faux card to eliminate
 * compositor stutter and stay well below the 90ms transition ceiling with zero allocations
 * inside [onDraw].
 */
class GenieEffectOverlay(
    private val context: Context,
    private val shaderEngine: LiquidGlassShaderEngine,
    private val onShown: (() -> Unit)? = null
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bloomView: CausticBloomView? = null

    fun attach(windowManager: WindowManager) {
        runOnMain {
            if (this.windowManager === windowManager && bloomView != null) {
                return@runOnMain
            }
            detachInternal()
            this.windowManager = windowManager

            val view = CausticBloomView(context, shaderEngine).apply {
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
                title = "DroidDesktopCausticBloom"
            }

            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)
            if (added) {
                bloomView = view
            } else {
                this.windowManager = null
            }
        }
    }

    fun detach() {
        runOnMain { detachInternal() }
    }

    fun playOpen(
        targetRect: PixelRect,
        iconX: Float,
        iconY: Float,
        label: String,
        onFinished: () -> Unit = {}
    ) {
        enqueueBloom(targetRect, iconX, iconY, isOpening = true, onFinished = onFinished)
    }

    fun playMinimize(
        sourceRect: PixelRect,
        iconX: Float,
        iconY: Float,
        label: String,
        onFinished: () -> Unit = {}
    ) {
        enqueueBloom(sourceRect, iconX, iconY, isOpening = false, onFinished = onFinished)
    }

    private fun enqueueBloom(
        rect: PixelRect,
        iconX: Float,
        iconY: Float,
        isOpening: Boolean,
        onFinished: () -> Unit
    ) {
        runOnMain {
            val view = bloomView
            if (view == null || rect.isEmpty()) {
                onFinished()
                return@runOnMain
            }
            // Keep overlay attached below cursor without invoking onShown/bringCursorToFront churn.
            view.enqueue(rect, iconX, iconY, isOpening, onFinished)
        }
    }

    private fun detachInternal() {
        val wm = windowManager
        val view = bloomView
        windowManager = null
        bloomView = null
        if (view != null) {
            view.clearAll()
            if (wm != null) {
                runCatching { wm.removeViewImmediate(view) }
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

    companion object {
        const val GENIE_DURATION_MS = CausticBloomMath.CAUSTIC_BLOOM_DURATION_MS
    }
}

private class BloomSlot {
    var active = false
    var rect = PixelRect(0, 0, 0, 0)
    var anchorX = 0f
    var anchorY = 0f
    var isOpening = true
    var startTimeNanos = 0L
    var onFinished: (() -> Unit)? = null
}

private class CausticBloomView(
    context: Context,
    private val shaderEngine: LiquidGlassShaderEngine
) : View(context) {
    private val density: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val cornerRadiusPx: Float = 10f * density
    private val rimStrokePx: Float = 2.2f * density
    private val ecoStrokePx: Float = 1.25f * density
    private val anchorStrokePx: Float = 1.8f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rectBuffer = RectF()
    private val slots = Array(CausticBloomMath.MAX_CONCURRENT_BLOOMS) { BloomSlot() }

    private var frameLoopScheduled = false
    private val frameRunnable = object : Runnable {
        override fun run() {
            frameLoopScheduled = false
            if (hasActiveSlots()) {
                invalidate()
            } else {
                visibility = GONE
            }
        }
    }

    fun enqueue(
        rect: PixelRect,
        anchorX: Float,
        anchorY: Float,
        isOpening: Boolean,
        onFinished: () -> Unit
    ) {
        var targetSlot: BloomSlot? = null
        var oldestSlot: BloomSlot = slots[0]
        for (slot in slots) {
            if (!slot.active) {
                targetSlot = slot
                break
            }
            if (slot.startTimeNanos < oldestSlot.startTimeNanos) {
                oldestSlot = slot
            }
        }
        val chosen = targetSlot ?: oldestSlot.also { evicted ->
            val cb = evicted.onFinished
            evicted.onFinished = null
            cb?.invoke()
        }
        chosen.active = true
        chosen.rect = rect
        chosen.anchorX = anchorX
        chosen.anchorY = anchorY
        chosen.isOpening = isOpening
        chosen.startTimeNanos = SystemClock.elapsedRealtimeNanos()
        chosen.onFinished = onFinished

        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
        invalidate()
        scheduleNextFrame()
    }

    fun clearAll() {
        removeCallbacks(frameRunnable)
        frameLoopScheduled = false
        for (slot in slots) {
            if (slot.active) {
                slot.active = false
                val cb = slot.onFinished
                slot.onFinished = null
                cb?.invoke()
            }
        }
        visibility = GONE
    }

    private fun hasActiveSlots(): Boolean {
        for (slot in slots) {
            if (slot.active) return true
        }
        return false
    }

    private fun scheduleNextFrame() {
        if (!frameLoopScheduled) {
            frameLoopScheduled = true
            postOnAnimation(frameRunnable)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val isEco = shaderEngine.effectivePreset.value == GlassQualityPreset.ECO
        var anyRemaining = false

        for (slot in slots) {
            if (!slot.active) continue
            val elapsedNanos = (nowNanos - slot.startTimeNanos).coerceAtLeast(0L)
            val progress = elapsedNanos.toFloat() / CausticBloomMath.CAUSTIC_BLOOM_DURATION_NANOS.toFloat()
            if (progress >= 1f) {
                slot.active = false
                val cb = slot.onFinished
                slot.onFinished = null
                cb?.invoke()
                continue
            }
            anyRemaining = true

            val frame = CausticBloomMath.evaluate(
                progressRaw = progress,
                rect = slot.rect,
                anchorX = slot.anchorX,
                anchorY = slot.anchorY,
                isOpening = slot.isOpening,
                density = density
            )
            rectBuffer.set(frame.rectLeft, frame.rectTop, frame.rectRight, frame.rectBottom)

            if (isEco) {
                // Lightweight hairline border only in ECO mode.
                strokePaint.color = withAlpha(
                    if (slot.isOpening) COLOR_PRISM_CYAN else COLOR_PRISM_VIOLET,
                    frame.rimAlpha * 0.75f
                )
                strokePaint.strokeWidth = ecoStrokePx
                canvas.drawRoundRect(rectBuffer, cornerRadiusPx, cornerRadiusPx, strokePaint)
            } else {
                fillPaint.color = withAlpha(
                    if (slot.isOpening) COLOR_PRISM_CYAN else COLOR_PRISM_VIOLET,
                    frame.fillAlpha
                )
                canvas.drawRoundRect(rectBuffer, cornerRadiusPx, cornerRadiusPx, fillPaint)

                strokePaint.color = withAlpha(
                    if (slot.isOpening) COLOR_PRISM_CYAN else COLOR_PRISM_VIOLET,
                    frame.rimAlpha
                )
                strokePaint.strokeWidth = rimStrokePx
                canvas.drawRoundRect(rectBuffer, cornerRadiusPx, cornerRadiusPx, strokePaint)

                if (frame.anchorRadiusPx > 1f && frame.anchorAlpha > 0.01f) {
                    strokePaint.color = withAlpha(COLOR_HIGHLIGHT, frame.anchorAlpha)
                    strokePaint.strokeWidth = anchorStrokePx
                    canvas.drawCircle(slot.anchorX, slot.anchorY, frame.anchorRadiusPx, strokePaint)
                }
            }
        }

        if (anyRemaining) {
            scheduleNextFrame()
        } else {
            visibility = GONE
        }
    }

    private companion object {
        val COLOR_PRISM_CYAN = 0xFF72E8FF.toInt()
        val COLOR_PRISM_VIOLET = 0xFFA78BFA.toInt()
        val COLOR_HIGHLIGHT = 0xFFDDF4FF.toInt()

        fun withAlpha(rgbColor: Int, alpha: Float): Int {
            val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            return (a shl 24) or (rgbColor and 0x00FFFFFF)
        }
    }
}
