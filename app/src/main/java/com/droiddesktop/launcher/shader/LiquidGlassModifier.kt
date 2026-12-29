package com.droiddesktop.launcher.shader

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private class LiquidGlassDrawCache {
    var preset: GlassQualityPreset? = null
    var widthPx: Float = -1f
    var heightPx: Float = -1f
    var cornerPx: Float = -1f
    var tintArgb: Int = 0
    var qTiltX: Int = Int.MIN_VALUE
    var qTiltY: Int = Int.MIN_VALUE
    var qCursorX: Int = Int.MIN_VALUE
    var qCursorY: Int = Int.MIN_VALUE
    var cachedEffect: RenderEffect? = null
    var cachedSheen: LinearGradient? = null
    var sheenTiltX: Int = Int.MIN_VALUE
    var sheenTiltY: Int = Int.MIN_VALUE
    var sheenW: Float = -1f
    var sheenH: Float = -1f
}

/**
 * Applies DroidDesktop's optical Liquid Glass surface treatment without triggering Compose
 * recompositions on high-frequency cursor or gyroscope updates.
 *
 * Reads `shaderEngine.cursorPosition.value` and `shaderEngine.tiltVector.value` strictly inside
 * the draw phase and caches `RenderEffect` and `LinearGradient` instances by geometry and
 * quantized tilt/cursor state.
 */
fun Modifier.liquidGlass(
    shaderEngine: LiquidGlassShaderEngine = LiquidGlassShaderEngine.shared,
    cornerRadius: Dp = 20.dp,
    tintColor: Color = GlassPalette.GlassSurface,
    presetOverride: GlassQualityPreset? = null,
    borderWidth: Dp = 1.dp,
    elevationShadow: Boolean = false,
    applyContentEffect: Boolean = false
): Modifier = composed {
    val enginePreset by shaderEngine.effectivePreset.collectAsState()
    val effectivePreset = presetOverride ?: enginePreset

    val optical = remember(effectivePreset) { LiquidGlassMath.opticalParamsFor(effectivePreset) }
    val density = LocalDensity.current
    val cornerPx = with(density) { cornerRadius.toPx() }.coerceAtLeast(0f)
    val rimWidthPx = with(density) { borderWidth.toPx() }.coerceAtLeast(1f)
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }

    var screenOrigin by remember { mutableStateOf(Offset.Zero) }
    var layerWidth by remember { mutableStateOf(0) }
    var layerHeight by remember { mutableStateOf(0) }

    val backdropNode = remember { RenderNode("LiquidGlassBackdrop") }
    val substratePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val sheenPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val fresnelPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val rectBuffer = remember { RectF() }
    val drawCache = remember { LiquidGlassDrawCache() }

    DisposableEffect(backdropNode) {
        onDispose {
            runCatching { backdropNode.discardDisplayList() }
        }
    }

    this
        .onGloballyPositioned { coords ->
            if (!coords.isAttached) return@onGloballyPositioned
            val origin = coords.positionOnScreen()
            if (origin != screenOrigin) {
                screenOrigin = origin
            }
            if (coords.size.width != layerWidth || coords.size.height != layerHeight) {
                layerWidth = coords.size.width
                layerHeight = coords.size.height
            }
        }
        .graphicsLayer {
            this.shape = shape
            this.clip = true
            if (elevationShadow) {
                this.shadowElevation = with(density) { 10.dp.toPx() }
                this.ambientShadowColor = Color(0x66020814)
                this.spotShadowColor = Color(0x883CA8FF)
            }
            if (applyContentEffect && layerWidth > 0 && layerHeight > 0) {
                val cursorPos = shaderEngine.cursorPosition.value
                val tilt = shaderEngine.tiltVector.value
                val hasCursor = cursorPos != Offset.Zero
                val safeCursor = if (hasCursor) {
                    Offset(cursorPos.x - screenOrigin.x, cursorPos.y - screenOrigin.y)
                } else {
                    Offset(layerWidth * 0.5f, layerHeight * 0.5f)
                }
                this.renderEffect = getOrBuildCachedRenderEffect(
                    cache = drawCache,
                    shaderEngine = shaderEngine,
                    preset = effectivePreset,
                    optical = optical,
                    width = layerWidth.toFloat(),
                    height = layerHeight.toFloat(),
                    cornerPx = cornerPx,
                    tintColor = tintColor,
                    tilt = tilt,
                    localCursor = safeCursor
                )?.asComposeRenderEffect()
            }
        }
        .drawWithContent {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) {
                drawContent()
                return@drawWithContent
            }

            // Read hot optical inputs strictly in draw phase (zero recomposition overhead).
            val cursorPos = shaderEngine.cursorPosition.value
            val tilt = shaderEngine.tiltVector.value
            val clampedRadius = min(cornerPx, min(w, h) * 0.5f)
            val hasCursor = cursorPos != Offset.Zero
            val safeCursor = if (hasCursor) {
                Offset(cursorPos.x - screenOrigin.x, cursorPos.y - screenOrigin.y)
            } else {
                Offset(w * 0.5f, h * 0.5f)
            }

            if (!applyContentEffect) {
                val nativeCanvas = drawContext.canvas.nativeCanvas
                if (nativeCanvas.isHardwareAccelerated) {
                    val effect = getOrBuildCachedRenderEffect(
                        cache = drawCache,
                        shaderEngine = shaderEngine,
                        preset = effectivePreset,
                        optical = optical,
                        width = w,
                        height = h,
                        cornerPx = clampedRadius,
                        tintColor = tintColor,
                        tilt = tilt,
                        localCursor = safeCursor
                    )
                    val iw = w.toInt().coerceAtLeast(1)
                    val ih = h.toInt().coerceAtLeast(1)
                    backdropNode.setPosition(0, 0, iw, ih)
                    val rec = backdropNode.beginRecording(iw, ih)
                    try {
                        drawOpticalSubstrate(
                            cache = drawCache,
                            canvas = rec,
                            rect = rectBuffer,
                            width = w,
                            height = h,
                            cornerPx = clampedRadius,
                            tintColor = tintColor,
                            tilt = tilt,
                            basePaint = substratePaint,
                            sheenPaint = sheenPaint
                        )
                    } finally {
                        backdropNode.endRecording()
                    }
                    backdropNode.setRenderEffect(effect)
                    nativeCanvas.drawRenderNode(backdropNode)
                } else {
                    drawRoundRect(
                        color = tintColor,
                        cornerRadius = CornerRadius(clampedRadius, clampedRadius)
                    )
                }
            } else {
                drawRoundRect(
                    color = tintColor,
                    cornerRadius = CornerRadius(clampedRadius, clampedRadius)
                )
            }

            drawContent()

            val nativeCanvas = drawContext.canvas.nativeCanvas
            val fresnelShader = if (
                effectivePreset != GlassQualityPreset.ECO &&
                nativeCanvas.isHardwareAccelerated
            ) {
                shaderEngine.getOrCreateShader(
                    LiquidGlassShaders.KEY_FRESNEL_SPECULAR,
                    LiquidGlassShaders.FRESNEL_SPECULAR_AGSL
                )
            } else {
                null
            }

            if (fresnelShader != null) {
                val rimDrawn = runCatching {
                    fresnelShader.setFloatUniform("uResolution", w, h)
                    fresnelShader.setFloatUniform(
                        "uCornerRadii",
                        clampedRadius,
                        clampedRadius,
                        clampedRadius,
                        clampedRadius
                    )
                    fresnelShader.setFloatUniform("uTiltX", tilt.first)
                    fresnelShader.setFloatUniform("uTiltY", tilt.second)
                    fresnelShader.setFloatUniform("uCursorX", safeCursor.x)
                    fresnelShader.setFloatUniform("uCursorY", safeCursor.y)
                    fresnelShader.setFloatUniform("uFresnelPower", optical.fresnelPower)
                    fresnelShader.setFloatUniform("uSpecularIntensity", optical.specularIntensity)
                    fresnelShader.setFloatUniform("uIor", optical.ior)
                    fresnelShader.setFloatUniform("uRimWidth", max(rimWidthPx * 2.2f, 2.5f))
                    fresnelShader.setFloatUniform("uHasCursor", if (hasCursor) 1f else 0f)
                    fresnelPaint.shader = fresnelShader
                    nativeCanvas.drawRect(0f, 0f, w, h, fresnelPaint)
                }.isSuccess
                if (!rimDrawn) {
                    drawFallbackRim(w, h, clampedRadius, rimWidthPx, tilt, optical.specularIntensity)
                }
            } else {
                drawFallbackRim(w, h, clampedRadius, rimWidthPx, tilt, optical.specularIntensity)
            }
        }
}

/**
 * Safely enables or clears system cross-window blur behind a [WindowManager] overlay on API 31+.
 */
fun applyCrossWindowBlur(params: WindowManager.LayoutParams, blurRadiusPx: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val clampedRadius = blurRadiusPx.coerceAtLeast(0)
        if (clampedRadius > 0) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            params.blurBehindRadius = clampedRadius
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            params.blurBehindRadius = 0
        }
    }
}

private fun getOrBuildCachedRenderEffect(
    cache: LiquidGlassDrawCache,
    shaderEngine: LiquidGlassShaderEngine,
    preset: GlassQualityPreset,
    optical: GlassOpticalParams,
    width: Float,
    height: Float,
    cornerPx: Float,
    tintColor: Color,
    tilt: Pair<Float, Float>,
    localCursor: Offset
): RenderEffect? {
    val tintArgb = tintColor.toArgb()
    val qTiltX = (tilt.first * 20f).roundToInt()
    val qTiltY = (tilt.second * 20f).roundToInt()
    val qCursorX = (localCursor.x / 16f).roundToInt()
    val qCursorY = (localCursor.y / 16f).roundToInt()

    if (cache.preset == preset &&
        cache.widthPx == width &&
        cache.heightPx == height &&
        cache.cornerPx == cornerPx &&
        cache.tintArgb == tintArgb &&
        cache.qTiltX == qTiltX &&
        cache.qTiltY == qTiltY &&
        (preset == GlassQualityPreset.ECO || (cache.qCursorX == qCursorX && cache.qCursorY == qCursorY)) &&
        cache.cachedEffect != null
    ) {
        return cache.cachedEffect
    }

    val built = buildGlassRenderEffect(
        shaderEngine = shaderEngine,
        preset = preset,
        optical = optical,
        width = width,
        height = height,
        cornerPx = cornerPx,
        tintColor = tintColor,
        tilt = (qTiltX / 20f) to (qTiltY / 20f),
        localCursor = Offset(qCursorX * 16f, qCursorY * 16f)
    )
    cache.preset = preset
    cache.widthPx = width
    cache.heightPx = height
    cache.cornerPx = cornerPx
    cache.tintArgb = tintArgb
    cache.qTiltX = qTiltX
    cache.qTiltY = qTiltY
    cache.qCursorX = qCursorX
    cache.qCursorY = qCursorY
    cache.cachedEffect = built
    return built
}

private fun buildGlassRenderEffect(
    shaderEngine: LiquidGlassShaderEngine,
    preset: GlassQualityPreset,
    optical: GlassOpticalParams,
    width: Float,
    height: Float,
    cornerPx: Float,
    tintColor: Color,
    tilt: Pair<Float, Float>,
    localCursor: Offset
): RenderEffect? {
    val safeBlur = optical.blurRadiusPx.coerceAtLeast(0.5f)
    val blurEffect = runCatching {
        RenderEffect.createBlurEffect(safeBlur, safeBlur, Shader.TileMode.CLAMP)
    }.getOrNull() ?: return null

    if (preset == GlassQualityPreset.ECO) {
        return blurEffect
    }

    val (shaderKey, shaderSrc) = when (preset) {
        GlassQualityPreset.ULTRA ->
            LiquidGlassShaders.KEY_REFRACTION_7BAND to LiquidGlassShaders.REFRACTION_DISPERSION_7BAND_AGSL
        GlassQualityPreset.BALANCED ->
            LiquidGlassShaders.KEY_REFRACTION_3BAND to LiquidGlassShaders.REFRACTION_DISPERSION_3BAND_AGSL
        GlassQualityPreset.ECO -> return blurEffect
    }

    val shader = shaderEngine.getOrCreateShader(shaderKey, shaderSrc) ?: return blurEffect

    return runCatching {
        val clampedCorner = min(cornerPx, min(width, height) * 0.5f)
        shader.setFloatUniform("uResolution", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        shader.setFloatUniform("uCornerRadii", clampedCorner, clampedCorner, clampedCorner, clampedCorner)
        shader.setFloatUniform("uRefractionHeight", optical.refractionHeightPx)
        shader.setFloatUniform("uRefractionAmount", optical.refractionAmountPx)
        shader.setFloatUniform("uChromaticAberration", optical.chromaticAberration)
        shader.setFloatUniform("uIor", optical.ior)
        shader.setFloatUniform(
            "uTintColor",
            tintColor.red,
            tintColor.green,
            tintColor.blue,
            tintColor.alpha
        )
        shader.setFloatUniform("uTiltX", tilt.first)
        shader.setFloatUniform("uTiltY", tilt.second)
        shader.setFloatUniform("uCursorX", localCursor.x)
        shader.setFloatUniform("uCursorY", localCursor.y)
        shader.setFloatUniform("uSpecularIntensity", optical.specularIntensity)
        shader.setFloatUniform("uFresnelPower", optical.fresnelPower)

        val refractionEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
        RenderEffect.createChainEffect(refractionEffect, blurEffect)
    }.getOrDefault(blurEffect)
}

private fun drawOpticalSubstrate(
    cache: LiquidGlassDrawCache,
    canvas: android.graphics.Canvas,
    rect: RectF,
    width: Float,
    height: Float,
    cornerPx: Float,
    tintColor: Color,
    tilt: Pair<Float, Float>,
    basePaint: Paint,
    sheenPaint: Paint
) {
    rect.set(0f, 0f, width, height)
    basePaint.shader = null
    basePaint.color = tintColor.copy(alpha = (tintColor.alpha + 0.16f).coerceAtMost(0.92f)).toArgb()
    canvas.drawRoundRect(rect, cornerPx, cornerPx, basePaint)

    val qTiltX = (tilt.first * 20f).roundToInt()
    val qTiltY = (tilt.second * 20f).roundToInt()
    var grad = cache.cachedSheen
    if (grad == null || cache.sheenTiltX != qTiltX || cache.sheenTiltY != qTiltY ||
        cache.sheenW != width || cache.sheenH != height
    ) {
        val shiftX = (qTiltX / 20f) * width * 0.18f
        val shiftY = (qTiltY / 20f) * height * 0.18f
        grad = LinearGradient(
            shiftX,
            shiftY,
            width + shiftX,
            height + shiftY,
            intArrayOf(
                GlassPalette.PrismCyan.copy(alpha = 0.24f).toArgb(),
                GlassPalette.GlassSurfaceElevated.copy(alpha = 0.14f).toArgb(),
                GlassPalette.PrismViolet.copy(alpha = 0.20f).toArgb(),
                Color.Transparent.toArgb()
            ),
            floatArrayOf(0f, 0.34f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        cache.cachedSheen = grad
        cache.sheenTiltX = qTiltX
        cache.sheenTiltY = qTiltY
        cache.sheenW = width
        cache.sheenH = height
    }
    sheenPaint.shader = grad
    canvas.drawRoundRect(rect, cornerPx, cornerPx, sheenPaint)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFallbackRim(
    width: Float,
    height: Float,
    cornerPx: Float,
    strokeWidthPx: Float,
    tilt: Pair<Float, Float>,
    specularIntensity: Float
) {
    val startX = (0.2f - tilt.first * 0.25f) * width
    val startY = (0.0f - tilt.second * 0.25f) * height
    val endX = width - startX
    val endY = height - startY
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            GlassPalette.GlassBorderHighlight.copy(alpha = (0.72f * specularIntensity).coerceIn(0.18f, 0.9f)),
            GlassPalette.GlassBorderSubtle.copy(alpha = 0.28f),
            GlassPalette.PrismViolet.copy(alpha = (0.36f * specularIntensity).coerceIn(0.08f, 0.5f))
        ),
        start = Offset(startX, startY),
        end = Offset(endX, endY)
    )
    drawRoundRect(
        brush = rimBrush,
        cornerRadius = CornerRadius(cornerPx, cornerPx),
        style = Stroke(width = strokeWidthPx)
    )
}
