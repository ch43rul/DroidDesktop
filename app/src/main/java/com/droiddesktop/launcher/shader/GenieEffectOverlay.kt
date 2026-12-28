package com.droiddesktop.launcher.shader

import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.OverlayLifecycleOwner
import com.droiddesktop.launcher.ui.theme.GlassPalette
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Non-touchable full-screen [WindowManager] overlay rendering DroidDesktop's 360ms curved
 * Bezier Genie funnel animation for window open and minimize transitions.
 *
 * Uses [LiquidGlassMath.evaluateGenieCurve] paired with [LiquidGlassShaders.GENIE_WARP_AGSL]
 * shimmer and caustic edge glow in ULTRA/BALANCED tiers, and cleanly skips the shader pass
 * in [GlassQualityPreset.ECO].
 */
class GenieEffectOverlay(
    private val context: Context,
    private val shaderEngine: LiquidGlassShaderEngine
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val nonceGen = AtomicLong(1L)
    private val activeAnimations = mutableStateListOf<GenieRequest>()

    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var isAttached = false

    fun attach(windowManager: WindowManager, useAccessibilityOverlay: Boolean) {
        runOnMain {
            if (isAttached) {
                detachInternal()
            }
            this.windowManager = windowManager
            val owner = OverlayLifecycleOwner()
            val view = ComposeView(context).apply {
                visibility = View.GONE
                setContent {
                    GenieOverlayContent(
                        requests = activeAnimations,
                        shaderEngine = shaderEngine,
                        onRequestCompleted = { request -> completeRequest(request) },
                        onAllIdle = { hideOverlayIfIdle() }
                    )
                }
            }
            val overlayType = if (useAccessibilityOverlay) {
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = "DroidDesktopGenieOverlay"
            }

            owner.attachTo(view)
            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrElse {
                if (useAccessibilityOverlay) {
                    params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    runCatching {
                        windowManager.addView(view, params)
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
            }

            if (added) {
                lifecycleOwner = owner
                composeView = view
                isAttached = true
            } else {
                owner.destroy()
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
        enqueueAnimation(
            rect = targetRect,
            iconX = iconX,
            iconY = iconY,
            label = label,
            isOpening = true,
            onFinished = onFinished
        )
    }

    fun playMinimize(
        sourceRect: PixelRect,
        iconX: Float,
        iconY: Float,
        label: String,
        onFinished: () -> Unit = {}
    ) {
        enqueueAnimation(
            rect = sourceRect,
            iconX = iconX,
            iconY = iconY,
            label = label,
            isOpening = false,
            onFinished = onFinished
        )
    }

    private fun enqueueAnimation(
        rect: PixelRect,
        iconX: Float,
        iconY: Float,
        label: String,
        isOpening: Boolean,
        onFinished: () -> Unit
    ) {
        runOnMain {
            if (!isAttached || composeView == null || rect.isEmpty()) {
                onFinished()
                return@runOnMain
            }
            while (activeAnimations.size >= MAX_CONCURRENT_ANIMATIONS) {
                val evicted = activeAnimations.removeAt(0)
                evicted.onFinished()
            }
            activeAnimations.add(
                GenieRequest(
                    nonce = nonceGen.getAndIncrement(),
                    rect = rect,
                    iconX = iconX,
                    iconY = iconY,
                    label = label,
                    isOpening = isOpening,
                    startTimeNanos = 0L,
                    onFinished = onFinished
                )
            )
            composeView?.visibility = View.VISIBLE
        }
    }

    private fun completeRequest(request: GenieRequest) {
        if (activeAnimations.remove(request)) {
            request.onFinished()
        }
    }

    private fun hideOverlayIfIdle() {
        if (activeAnimations.isEmpty()) {
            composeView?.visibility = View.GONE
        }
    }

    private fun detachInternal() {
        val pending = activeAnimations.toList()
        activeAnimations.clear()
        val wm = windowManager
        val view = composeView
        val owner = lifecycleOwner
        windowManager = null
        composeView = null
        lifecycleOwner = null
        isAttached = false

        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
        owner?.destroy()
        pending.forEach { it.onFinished() }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        const val GENIE_DURATION_MS = 360L
        internal const val GENIE_DURATION_NANOS = GENIE_DURATION_MS * 1_000_000L
        internal const val SLICE_COUNT = 28
        private const val MAX_CONCURRENT_ANIMATIONS = 3
        internal const val SHADER_BOUNDS_PAD_PX = 28f
    }
}

private class GenieRequest(
    val nonce: Long,
    val rect: PixelRect,
    val iconX: Float,
    val iconY: Float,
    val label: String,
    val isOpening: Boolean,
    var startTimeNanos: Long,
    val onFinished: () -> Unit
)

@Composable
private fun GenieOverlayContent(
    requests: List<GenieRequest>,
    shaderEngine: LiquidGlassShaderEngine,
    onRequestCompleted: (GenieRequest) -> Unit,
    onAllIdle: () -> Unit
) {
    val preset by shaderEngine.effectivePreset.collectAsState()
    val frameTickNanos = remember { mutableLongStateOf(0L) }
    val hasActive = requests.isNotEmpty()

    val funnelPath = remember { Path() }
    val cardFillPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val cardStrokePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }
    val cardHeaderPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val cardLinePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 34f
            isFakeBoldText = true
            color = GlassPalette.TextPrimary.toArgb()
            setShadowLayer(8f, 0f, 2f, 0xCC02060D.toInt())
        }
    }
    val rectBuffer = remember { RectF() }
    val genieNodePool = remember { List(3) { RenderNode("GenieWarpSlot$it") } }

    DisposableEffect(genieNodePool) {
        onDispose {
            genieNodePool.forEach { node ->
                runCatching { node.discardDisplayList() }
            }
        }
    }

    LaunchedEffect(hasActive) {
        if (!hasActive) {
            onAllIdle()
            return@LaunchedEffect
        }
        while (requests.isNotEmpty()) {
            withFrameNanos { nowNanos ->
                frameTickNanos.longValue = nowNanos
                val snapshot = requests.toList()
                for (req in snapshot) {
                    if (req.startTimeNanos == 0L) {
                        req.startTimeNanos = nowNanos
                    }
                    val elapsed = nowNanos - req.startTimeNanos
                    if (elapsed >= GenieEffectOverlay.GENIE_DURATION_NANOS) {
                        onRequestCompleted(req)
                    }
                }
            }
        }
        onAllIdle()
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val nowNanos = frameTickNanos.longValue
        if (requests.isEmpty() || nowNanos == 0L) return@Canvas

        val canvasW = size.width
        val canvasH = size.height
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val useShader = preset != GlassQualityPreset.ECO && nativeCanvas.isHardwareAccelerated
        val warpShader = if (useShader) {
            shaderEngine.getOrCreateShader(
                LiquidGlassShaders.KEY_GENIE_WARP,
                LiquidGlassShaders.GENIE_WARP_AGSL
            )
        } else {
            null
        }

        val durationNanos = GenieEffectOverlay.GENIE_DURATION_MS * 1_000_000f
        requests.forEachIndexed { idx, req ->
            val elapsedNanos = if (req.startTimeNanos == 0L) 0L else (nowNanos - req.startTimeNanos).coerceAtLeast(0L)
            val rawLinear = (elapsedNanos / durationNanos).coerceIn(0f, 1f)
            // Ease-out quint for open bloom; smooth cubic pull for minimize drain.
            val warpT = if (req.isOpening) {
                val inv = 1f - rawLinear
                (inv * inv * inv).coerceIn(0f, 1f)
            } else {
                LiquidGlassMath.smoothStep(0f, 1f, rawLinear)
            }
            val elapsedSec = elapsedNanos / 1_000_000_000f

            val shaderRendered = if (warpShader != null) {
                val slotNode = genieNodePool[idx % genieNodePool.size]
                drawGenieWithShader(
                    nativeCanvas = nativeCanvas,
                    slotNode = slotNode,
                    shader = warpShader,
                    req = req,
                    warpT = warpT,
                    timeSec = elapsedSec,
                    canvasW = canvasW,
                    canvasH = canvasH,
                    rectBuffer = rectBuffer,
                    fillPaint = cardFillPaint,
                    headerPaint = cardHeaderPaint,
                    strokePaint = cardStrokePaint,
                    linePaint = cardLinePaint
                )
            } else {
                false
            }

            buildGeniePath(
                path = funnelPath,
                warpT = warpT,
                windowRect = req.rect,
                targetX = req.iconX,
                targetY = req.iconY
            )

            val pulse = sin(warpT * PI.toFloat()).coerceIn(0f, 1f)
            if (!shaderRendered) {
                drawPath(
                    path = funnelPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            GlassPalette.GlassSurfaceElevated.copy(alpha = 0.72f * (1f - warpT * 0.45f)),
                            GlassPalette.PrismCyan.copy(alpha = 0.34f * (0.4f + 0.6f * pulse)),
                            GlassPalette.PrismViolet.copy(alpha = 0.28f * (0.35f + 0.65f * pulse))
                        ),
                        startY = min(req.rect.top.toFloat(), req.iconY),
                        endY = max(req.rect.bottom.toFloat(), req.iconY)
                    )
                )
            }

            // Crisp luminous caustic funnel border framing both shader and Eco paths.
            drawPath(
                path = funnelPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        GlassPalette.GlassBorderHighlight.copy(alpha = (0.78f - warpT * 0.45f).coerceIn(0f, 1f)),
                        GlassPalette.PrismCyan.copy(alpha = (0.55f * (0.4f + 0.6f * pulse)).coerceIn(0f, 1f)),
                        GlassPalette.PrismViolet.copy(alpha = (0.62f * (0.4f + 0.6f * pulse)).coerceIn(0f, 1f))
                    ),
                    startY = min(req.rect.top.toFloat(), req.iconY),
                    endY = max(req.rect.bottom.toFloat(), req.iconY)
                ),
                style = Stroke(width = 2.2f + 1.4f * pulse, cap = StrokeCap.Round)
            )

            // Taskbar anchor caustic splash glow at (iconX, iconY).
            val splashRadius = 18f + 46f * pulse
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        GlassPalette.PrismCyan.copy(alpha = 0.55f * pulse),
                        GlassPalette.PrismViolet.copy(alpha = 0.18f * pulse),
                        Color.Transparent
                    ),
                    center = Offset(req.iconX, req.iconY),
                    radius = splashRadius
                ),
                radius = splashRadius,
                center = Offset(req.iconX, req.iconY)
            )

            // Subtle label shimmer during the first half of the funnel transition.
            if (req.label.isNotBlank() && warpT < 0.72f) {
                val centerSlice = LiquidGlassMath.evaluateGenieCurve(
                    t = warpT,
                    v = 0.36f,
                    windowRect = req.rect,
                    targetX = req.iconX,
                    targetY = req.iconY
                )
                val labelAlpha = ((1f - warpT / 0.72f) * 0.9f).coerceIn(0f, 1f)
                labelPaint.alpha = (labelAlpha * 255f).toInt()
                nativeCanvas.drawText(
                    req.label,
                    (centerSlice.left + centerSlice.right) * 0.5f,
                    centerSlice.y,
                    labelPaint
                )
            }
        }
    }
}

private fun drawGenieWithShader(
    nativeCanvas: android.graphics.Canvas,
    slotNode: RenderNode,
    shader: android.graphics.RuntimeShader,
    req: GenieRequest,
    warpT: Float,
    timeSec: Float,
    canvasW: Float,
    canvasH: Float,
    rectBuffer: RectF,
    fillPaint: Paint,
    headerPaint: Paint,
    strokePaint: Paint,
    linePaint: Paint
): Boolean {
    val pad = GenieEffectOverlay.SHADER_BOUNDS_PAD_PX
    val minX = (min(req.rect.left.toFloat(), req.iconX) - pad).coerceIn(0f, canvasW)
    val minY = (min(req.rect.top.toFloat(), req.iconY) - pad).coerceIn(0f, canvasH)
    val maxX = (max(req.rect.right.toFloat(), req.iconX) + pad).coerceIn(0f, canvasW)
    val maxY = (max(req.rect.bottom.toFloat(), req.iconY) + pad).coerceIn(0f, canvasH)
    val boxW = (maxX - minX).toInt()
    val boxH = (maxY - minY).toInt()
    if (boxW <= 2 || boxH <= 2) return false

    val localLeft = req.rect.left - minX
    val localTop = req.rect.top - minY
    val localRight = req.rect.right - minX
    val localBottom = req.rect.bottom - minY
    val localTargetX = req.iconX - minX
    val localTargetY = req.iconY - minY

    return runCatching {
        slotNode.setPosition(0, 0, boxW, boxH)
        val rec = slotNode.beginRecording(boxW, boxH)
        try {
            rectBuffer.set(localLeft, localTop, localRight, localBottom)
            fillPaint.shader = LinearGradient(
                localLeft,
                localTop,
                localRight,
                localBottom,
                intArrayOf(
                    GlassPalette.GlassSurfaceElevated.copy(alpha = 0.80f).toArgb(),
                    Color(0xB80A192D).toArgb(),
                    GlassPalette.PrismBlue.copy(alpha = 0.34f).toArgb()
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            rec.drawRoundRect(rectBuffer, 24f, 24f, fillPaint)

            // Faux Liquid Glass titlebar ribbon inside the warped card.
            val headerH = min(56f, (localBottom - localTop) * 0.16f)
            if (localRight - localLeft > 24f && headerH > 12f) {
                headerPaint.color = GlassPalette.PrismCyan.copy(alpha = 0.22f).toArgb()
                rectBuffer.set(localLeft + 8f, localTop + 8f, localRight - 8f, localTop + headerH)
                rec.drawRoundRect(rectBuffer, 16f, 16f, headerPaint)
                rectBuffer.set(localLeft, localTop, localRight, localBottom)
            }

            // Subtle optical refraction ribs visible as the window warps.
            linePaint.strokeWidth = 2f
            linePaint.color = GlassPalette.GlassBorderSubtle.copy(alpha = 0.28f).toArgb()
            val step = ((localBottom - localTop) / 6f).coerceAtLeast(18f)
            var y = localTop + headerH + step
            while (y < localBottom - 16f) {
                rec.drawLine(localLeft + 24f, y, localRight - 24f, y, linePaint)
                y += step
            }

            strokePaint.strokeWidth = 3f
            strokePaint.color = GlassPalette.GlassBorderHighlight.copy(alpha = 0.65f).toArgb()
            rec.drawRoundRect(rectBuffer, 24f, 24f, strokePaint)
        } finally {
            slotNode.endRecording()
        }

        shader.setFloatUniform("uResolution", boxW.toFloat(), boxH.toFloat())
        shader.setFloatUniform("uSourceRect", localLeft, localTop, localRight, localBottom)
        shader.setFloatUniform("uTargetX", localTargetX)
        shader.setFloatUniform("uTargetY", localTargetY)
        shader.setFloatUniform("uProgress", warpT)
        shader.setFloatUniform("uTime", timeSec)
        shader.setFloatUniform(
            "uAccentColor",
            GlassPalette.PrismCyan.red,
            GlassPalette.PrismCyan.green,
            GlassPalette.PrismCyan.blue,
            0.85f
        )

        slotNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        val save = nativeCanvas.save()
        try {
            nativeCanvas.translate(minX, minY)
            nativeCanvas.drawRenderNode(slotNode)
        } finally {
            nativeCanvas.restoreToCount(save)
        }
        true
    }.getOrDefault(false)
}

private fun buildGeniePath(
    path: Path,
    warpT: Float,
    windowRect: PixelRect,
    targetX: Float,
    targetY: Float
) {
    val slices = GenieEffectOverlay.SLICE_COUNT
    path.reset()
    val first = LiquidGlassMath.evaluateGenieCurve(warpT, 0f, windowRect, targetX, targetY)
    path.moveTo(first.left, first.y)
    for (i in 1..slices) {
        val v = i / slices.toFloat()
        val s = LiquidGlassMath.evaluateGenieCurve(warpT, v, windowRect, targetX, targetY)
        path.lineTo(s.left, s.y)
    }
    for (i in slices downTo 0) {
        val v = i / slices.toFloat()
        val s = LiquidGlassMath.evaluateGenieCurve(warpT, v, windowRect, targetX, targetY)
        path.lineTo(s.right, s.y)
    }
    path.close()
}
