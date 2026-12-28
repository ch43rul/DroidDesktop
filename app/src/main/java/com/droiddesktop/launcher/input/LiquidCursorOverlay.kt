package com.droiddesktop.launcher.input

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.droiddesktop.launcher.ui.OverlayLifecycleOwner
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Top-most non-touchable `TYPE_APPLICATION_OVERLAY` window that renders the Liquid Glass
 * desktop cursor, 0.5s stationary right-click radial hold progress arc, and click ripple bursts.
 */
class LiquidCursorOverlay(
    private val context: Context,
    private val cursorState: StateFlow<CursorUiState>
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    val isShowing: Boolean
        get() = composeView != null

    fun show() {
        runOnMain {
            if (composeView != null || windowManager == null) return@runOnMain

            val owner = OverlayLifecycleOwner()
            val view = ComposeView(context).apply {
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                // Preserve Compose state across removeViewImmediate + addView re-stacking in bringToFront().
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    DroidDesktopTheme {
                        LiquidCursorSurface(cursorState = cursorState)
                    }
                }
            }
            owner.attachTo(view)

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
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "DroidDesktopCursorOverlay"
            }

            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)

            if (added) {
                lifecycleOwner = owner
                composeView = view
                layoutParams = params
            } else {
                owner.destroy()
            }
        }
    }

    /**
     * Re-stacks the cursor overlay to the top of `TYPE_APPLICATION_OVERLAY` z-order so it
     * stays strictly above the taskbar, popups, titlebars, keyboard, genie effects, and pairing card.
     */
    fun bringToFront() {
        runOnMain {
            val view = composeView ?: return@runOnMain
            val wm = windowManager ?: return@runOnMain
            val params = layoutParams ?: return@runOnMain
            runCatching { wm.removeViewImmediate(view) }
            val readded = runCatching {
                wm.addView(view, params)
                true
            }.getOrDefault(false)
            if (!readded) {
                composeView = null
                layoutParams = null
                lifecycleOwner?.destroy()
                lifecycleOwner = null
            }
        }
    }

    fun hide() {
        runOnMain {
            val view = composeView ?: return@runOnMain
            composeView = null
            layoutParams = null
            runCatching { windowManager?.removeViewImmediate(view) }
            lifecycleOwner?.destroy()
            lifecycleOwner = null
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

private const val CURSOR_SCALE_FACTOR = 0.74f

@Composable
private fun LiquidCursorSurface(cursorState: StateFlow<CursorUiState>) {
    val state by cursorState.collectAsState()
    val rippleProgress = remember { Animatable(1f) }
    var rippleOrigin by remember { mutableStateOf(Offset.Zero) }
    var hasRippled by remember { mutableStateOf(false) }

    LaunchedEffect(state.clickRippleNonce) {
        if (state.clickRippleNonce > 0L) {
            hasRippled = true
            rippleOrigin = Offset(state.x, state.y)
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)
            )
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val d = density * CURSOR_SCALE_FACTOR
        val rp = rippleProgress.value
        if (hasRippled && rp < 1f) {
            drawClickRipple(origin = rippleOrigin, progress = rp, scale = d)
        }

        if (!state.visible) return@Canvas

        if (state.rightClickHoldProgress > 0f) {
            drawHoldProgressRing(
                center = Offset(state.x, state.y),
                progress = state.rightClickHoldProgress.coerceIn(0f, 1f),
                scale = d
            )
        }

        withTransform({
            translate(left = state.x, top = state.y)
        }) {
            when (state.shape) {
                CursorShape.ARROW -> drawArrowCursor(d)
                CursorShape.HAND_POINTER -> drawHandPointerCursor(d)
                CursorShape.HAND_GRAB -> drawHandGrabCursor(d)
                CursorShape.FREE_TRANSFORM -> drawFreeTransformCursor(d)
                CursorShape.TEXT_IBEAM -> drawTextIBeamCursor(d)
                CursorShape.SCROLL_BADGE -> drawScrollBadgeCursor(d)
            }
        }
    }
}

private fun DrawScope.drawClickRipple(origin: Offset, progress: Float, scale: Float) {
    val alpha = (1f - progress).coerceIn(0f, 1f)
    val outerRadius = (6f + 22f * progress) * scale
    val innerRadius = (3f + 13f * progress) * scale

    drawCircle(
        color = GlassPalette.PrismCyan.copy(alpha = alpha * 0.22f),
        radius = outerRadius,
        center = origin
    )
    drawCircle(
        color = GlassPalette.GlassBorderHighlight.copy(alpha = alpha * 0.85f),
        radius = outerRadius,
        center = origin,
        style = Stroke(width = (1.6f * scale) * (1f - 0.4f * progress))
    )
    drawCircle(
        color = GlassPalette.PrismCyan.copy(alpha = alpha * 0.65f),
        radius = innerRadius,
        center = origin,
        style = Stroke(width = 1.1f * scale)
    )
}

private fun DrawScope.drawHoldProgressRing(center: Offset, progress: Float, scale: Float) {
    val radius = 19f * scale
    val strokeWidth = 3.2f * scale
    val topLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2f, radius * 2f)

    // Subtle frosted halo behind the radial hold ring.
    drawCircle(
        color = GlassPalette.DeepObsidian.copy(alpha = 0.32f + 0.18f * progress),
        radius = radius + 3f * scale,
        center = center
    )
    drawCircle(
        color = GlassPalette.GlassBorderSubtle,
        radius = radius,
        center = center,
        style = Stroke(width = strokeWidth)
    )

    val sweepAngle = 360f * progress
    drawArc(
        brush = Brush.sweepGradient(
            colors = listOf(
                GlassPalette.PrismCyan,
                GlassPalette.PrismBlue,
                GlassPalette.PrismViolet,
                GlassPalette.PrismCyan
            ),
            center = center
        ),
        startAngle = -90f,
        sweepAngle = sweepAngle,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
    )

    // Specular leading orb at arc tip.
    val angleRad = (-90.0 + sweepAngle) * (PI / 180.0)
    val tip = Offset(
        x = center.x + (cos(angleRad) * radius).toFloat(),
        y = center.y + (sin(angleRad) * radius).toFloat()
    )
    drawCircle(
        color = Color.White.copy(alpha = 0.95f),
        radius = 2.6f * scale,
        center = tip
    )
}

private fun DrawScope.drawArrowCursor(s: Float) {
    val path = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, 19.5f * s)
        lineTo(4.9f * s, 14.9f * s)
        lineTo(8.5f * s, 22.0f * s)
        lineTo(11.3f * s, 20.6f * s)
        lineTo(7.7f * s, 13.7f * s)
        lineTo(14.1f * s, 13.5f * s)
        close()
    }

    drawShadowedLiquidPath(path = path, s = s, gradEnd = Offset(14f * s, 22f * s))

    // Specular edge glint on top-left spine.
    drawLine(
        color = Color.White.copy(alpha = 0.9f),
        start = Offset(1.0f * s, 2.2f * s),
        end = Offset(1.0f * s, 15.8f * s),
        strokeWidth = 1.0f * s,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawHandPointerCursor(s: Float) {
    // Hotspot at index fingertip (0, 0).
    val path = Path().apply {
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

    drawShadowedLiquidPath(path = path, s = s, gradEnd = Offset(9f * s, 19f * s))
    // Subtle cyan knuckle accent lines.
    drawLine(
        color = GlassPalette.DeepObsidian.copy(alpha = 0.35f),
        start = Offset(2.3f * s, 9.6f * s),
        end = Offset(2.3f * s, 13.0f * s),
        strokeWidth = 0.9f * s,
        cap = StrokeCap.Round
    )
    drawLine(
        color = GlassPalette.DeepObsidian.copy(alpha = 0.35f),
        start = Offset(4.5f * s, 10.0f * s),
        end = Offset(4.5f * s, 13.2f * s),
        strokeWidth = 0.9f * s,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawHandGrabCursor(s: Float) {
    // Centered gripping fist around hotspot (0, 0).
    val path = Path().apply {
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

    drawShadowedLiquidPath(
        path = path,
        s = s,
        gradStart = Offset(-7f * s, -7f * s),
        gradEnd = Offset(8f * s, 8f * s),
        accentTint = GlassPalette.PrismCyan.copy(alpha = 0.92f)
    )

    // Curled finger ridges.
    for (fx in listOf(-2.4f, 0.8f, 3.8f)) {
        drawLine(
            color = GlassPalette.DeepObsidian.copy(alpha = 0.45f),
            start = Offset(fx * s, -4.5f * s),
            end = Offset(fx * s, 1.0f * s),
            strokeWidth = 1.0f * s,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawFreeTransformCursor(s: Float) {
    // 4-way diagonal/cardinal resize & transform reticle centered at (0, 0).
    val arm = 10.5f * s
    val head = 3.8f * s
    val shadowOffset = Offset(1.0f * s, 1.8f * s)

    // Dark drop shadow cross.
    drawTransformCross(offset = shadowOffset, arm = arm, head = head, color = Color(0xAA02060D), stroke = 4.0f * s)
    // Dark outline for high contrast on bright wallpapers/apps.
    drawTransformCross(offset = Offset.Zero, arm = arm, head = head, color = Color(0xDD041020), stroke = 3.6f * s)
    // Luminous liquid cyan core.
    drawTransformCross(offset = Offset.Zero, arm = arm, head = head, color = GlassPalette.PrismCyan, stroke = 1.9f * s)

    // Specular diamond center hub.
    val diamond = Path().apply {
        moveTo(0f, -3.2f * s)
        lineTo(3.2f * s, 0f)
        lineTo(0f, 3.2f * s)
        lineTo(-3.2f * s, 0f)
        close()
    }
    drawPath(path = diamond, color = Color(0xFF061626))
    drawPath(path = diamond, color = Color.White, style = Stroke(width = 1.2f * s, join = StrokeJoin.Round))
}

private fun DrawScope.drawTransformCross(
    offset: Offset,
    arm: Float,
    head: Float,
    color: Color,
    stroke: Float
) {
    val cx = offset.x
    val cy = offset.y
    drawLine(color, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(color, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = stroke, cap = StrokeCap.Round)

    val tips = listOf(
        Pair(Offset(cx - arm, cy), Pair(Offset(cx - arm + head, cy - head * 0.7f), Offset(cx - arm + head, cy + head * 0.7f))),
        Pair(Offset(cx + arm, cy), Pair(Offset(cx + arm - head, cy - head * 0.7f), Offset(cx + arm - head, cy + head * 0.7f))),
        Pair(Offset(cx, cy - arm), Pair(Offset(cx - head * 0.7f, cy - arm + head), Offset(cx + head * 0.7f, cy - arm + head))),
        Pair(Offset(cx, cy + arm), Pair(Offset(cx - head * 0.7f, cy + arm - head), Offset(cx + head * 0.7f, cy + arm - head)))
    )
    for ((tip, wings) in tips) {
        drawLine(color, tip, wings.first, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, tip, wings.second, strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawTextIBeamCursor(s: Float) {
    val halfH = 10.5f * s
    val serif = 3.8f * s

    fun drawBeam(dx: Float, dy: Float, color: Color, width: Float) {
        drawLine(color, Offset(dx, -halfH + dy), Offset(dx, halfH + dy), width, StrokeCap.Round)
        drawLine(color, Offset(-serif + dx, -halfH + dy), Offset(serif + dx, -halfH + dy), width, StrokeCap.Round)
        drawLine(color, Offset(-serif + dx, halfH + dy), Offset(serif + dx, halfH + dy), width, StrokeCap.Round)
    }

    drawBeam(1.0f * s, 1.8f * s, Color(0x9902060D), 3.6f * s)
    drawBeam(0f, 0f, Color(0xDD041020), 3.2f * s)
    drawBeam(0f, 0f, Color(0xFFF6FCFF), 1.5f * s)
}

private fun DrawScope.drawScrollBadgeCursor(s: Float) {
    val width = 16f * s
    val height = 28f * s
    val topLeft = Offset(-width * 0.5f, -height * 0.5f)
    val radius = CornerRadius(width * 0.5f, width * 0.5f)

    // Drop shadow pill.
    drawRoundRect(
        color = Color(0x9902060D),
        topLeft = Offset(topLeft.x + 1.4f * s, topLeft.y + 2.4f * s),
        size = Size(width, height),
        cornerRadius = radius
    )
    // Frosted glass pill body.
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xE6142B47), Color(0xD6081524)),
            startY = topLeft.y,
            endY = topLeft.y + height
        ),
        topLeft = topLeft,
        size = Size(width, height),
        cornerRadius = radius
    )
    // Liquid highlight rim.
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(GlassPalette.GlassBorderHighlight, GlassPalette.PrismCyan),
            startY = topLeft.y,
            endY = topLeft.y + height
        ),
        topLeft = topLeft,
        size = Size(width, height),
        cornerRadius = radius,
        style = Stroke(width = 1.4f * s)
    )

    // Up chevron.
    val up = Path().apply {
        moveTo(-3.8f * s, -5.0f * s)
        lineTo(0f, -9.0f * s)
        lineTo(3.8f * s, -5.0f * s)
    }
    drawPath(up, Color.White, style = Stroke(width = 1.6f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))

    // Center bead.
    drawCircle(color = GlassPalette.PrismCyan, radius = 2.1f * s, center = Offset.Zero)

    // Down chevron.
    val down = Path().apply {
        moveTo(-3.8f * s, 5.0f * s)
        lineTo(0f, 9.0f * s)
        lineTo(3.8f * s, 5.0f * s)
    }
    drawPath(down, Color.White, style = Stroke(width = 1.6f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawShadowedLiquidPath(
    path: Path,
    s: Float,
    gradStart: Offset = Offset.Zero,
    gradEnd: Offset = Offset(12f * s, 20f * s),
    accentTint: Color = GlassPalette.PrismCyan.copy(alpha = 0.85f)
) {
    withTransform({
        translate(left = 1.2f * s, top = 2.2f * s)
    }) {
        drawPath(path = path, color = Color(0x8802060D))
    }

    drawPath(
        path = path,
        brush = Brush.linearGradient(
            colors = listOf(Color(0xFFF7FDFF), accentTint),
            start = gradStart,
            end = gradEnd
        )
    )

    drawPath(
        path = path,
        color = Color(0xE0041224),
        style = Stroke(width = 1.45f * s, join = StrokeJoin.Round)
    )
}
