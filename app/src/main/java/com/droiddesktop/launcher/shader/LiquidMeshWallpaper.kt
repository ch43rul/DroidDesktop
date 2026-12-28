package com.droiddesktop.launcher.shader

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Interactive desktop wallpaper surface supporting:
 * - [WallpaperMode.LIQUID_MESH]: domain-warped AGSL caustic glass ribbons paced strictly at
 *   `effectivePreset.targetFps` (120/60/30fps) and **completely paused (0% GPU/CPU)** whenever
 *   [LiquidGlassShaderEngine.isDesktopVisible] is `false`.
 * - [WallpaperMode.GALLERY_IMAGE]: safe off-main-thread downsampled [Bitmap] decoding with
 *   `inSampleSize` bounding to avoid OOM.
 * - [WallpaperMode.SYSTEM_WALLPAPER]: best-effort Android [WallpaperManager] drawable load with
 *   graceful `SecurityException` fallback revealing the underlying system window wallpaper.
 */
@Composable
fun LiquidMeshWallpaper(
    modifier: Modifier = Modifier,
    shaderEngine: LiquidGlassShaderEngine,
    wallpaperMode: WallpaperMode,
    customWallpaperUri: String? = null
) {
    val context = LocalContext.current
    val isDesktopVisible by shaderEngine.isDesktopVisible.collectAsState()
    val effectivePreset by shaderEngine.effectivePreset.collectAsState()
    val cursorPos by shaderEngine.cursorPosition.collectAsState()
    val tilt by shaderEngine.tiltVector.collectAsState()

    val maxBitmapDim = remember(context) {
        val dm = context.resources.displayMetrics
        max(dm.widthPixels, dm.heightPixels).coerceIn(1080, 2400)
    }

    var galleryBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var systemBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(wallpaperMode, customWallpaperUri, maxBitmapDim) {
        when (wallpaperMode) {
            WallpaperMode.GALLERY_IMAGE -> {
                galleryBitmap = if (!customWallpaperUri.isNullOrBlank()) {
                    withContext(Dispatchers.IO) {
                        decodeDownsampledUri(context, customWallpaperUri, maxBitmapDim)?.asImageBitmap()
                    }
                } else {
                    null
                }
            }
            WallpaperMode.SYSTEM_WALLPAPER -> {
                systemBitmap = withContext(Dispatchers.IO) {
                    loadSystemWallpaperBitmap(context, maxBitmapDim)?.asImageBitmap()
                }
            }
            WallpaperMode.LIQUID_MESH -> {
                galleryBitmap = null
            }
        }
    }

    when (wallpaperMode) {
        WallpaperMode.GALLERY_IMAGE -> {
            val bmp = galleryBitmap
            if (bmp != null) {
                Box(modifier = modifier.fillMaxSize()) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Subtle dark scrim preserving white desktop label legibility.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color(0x38050A14),
                                        Color(0x18050A14),
                                        Color(0x52050A14)
                                    )
                                )
                            )
                    )
                }
            } else {
                LiquidMeshCanvas(
                    modifier = modifier,
                    shaderEngine = shaderEngine,
                    isDesktopVisible = isDesktopVisible,
                    effectivePreset = effectivePreset,
                    cursorPos = cursorPos,
                    tilt = tilt
                )
            }
        }

        WallpaperMode.SYSTEM_WALLPAPER -> {
            val bmp = systemBitmap
            if (bmp != null) {
                Box(modifier = modifier.fillMaxSize()) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x2A050A14))
                    )
                }
            } else {
                // Transparent obsidian wash lets system wallpaper show through when permission is restricted.
                Box(
                    modifier = modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(0x40070C17),
                                    Color(0x18070C17),
                                    Color(0x55070C17)
                                )
                            )
                        )
                )
            }
        }

        WallpaperMode.LIQUID_MESH -> {
            LiquidMeshCanvas(
                modifier = modifier,
                shaderEngine = shaderEngine,
                isDesktopVisible = isDesktopVisible,
                effectivePreset = effectivePreset,
                cursorPos = cursorPos,
                tilt = tilt
            )
        }
    }
}

@Composable
private fun LiquidMeshCanvas(
    modifier: Modifier,
    shaderEngine: LiquidGlassShaderEngine,
    isDesktopVisible: Boolean,
    effectivePreset: GlassQualityPreset,
    cursorPos: Offset,
    tilt: Pair<Float, Float>
) {
    val shader = remember(shaderEngine) {
        shaderEngine.getOrCreateShader(
            LiquidGlassShaders.KEY_LIQUID_MESH,
            LiquidGlassShaders.LIQUID_MESH_WALLPAPER_AGSL
        )
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val timeSec = remember { mutableFloatStateOf(0f) }

    // Zero-overhead pause: exits immediately without scheduling any frame callback when hidden.
    LaunchedEffect(isDesktopVisible, effectivePreset, shader) {
        if (!isDesktopVisible || shader == null) return@LaunchedEffect

        val targetFps = effectivePreset.targetFps.coerceAtLeast(1)
        val minIntervalNanos = 1_000_000_000L / targetFps
        // 0.5ms jitter tolerance prevents accidental halving on 60/120Hz displays.
        val toleranceNanos = 500_000L
        var lastFrameNanos = 0L
        var lastEmitNanos = 0L

        while (true) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val deltaSec = ((frameNanos - lastFrameNanos) / 1_000_000_000f)
                        .coerceIn(0f, 0.05f)
                    if (frameNanos - lastEmitNanos >= minIntervalNanos - toleranceNanos) {
                        timeSec.floatValue += deltaSec
                        lastEmitNanos = frameNanos
                        lastFrameNanos = frameNanos
                    }
                } else {
                    lastFrameNanos = frameNanos
                    lastEmitNanos = frameNanos
                }
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val t = timeSec.floatValue
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val renderedShader = if (shader != null && nativeCanvas.isHardwareAccelerated) {
            runCatching {
                val safeCursorX = if (cursorPos == Offset.Zero) w * 0.5f else cursorPos.x
                val safeCursorY = if (cursorPos == Offset.Zero) h * 0.45f else cursorPos.y
                shader.setFloatUniform("uResolution", w.coerceAtLeast(1f), h.coerceAtLeast(1f))
                shader.setFloatUniform("uTime", t)
                shader.setFloatUniform("uCursorX", safeCursorX)
                shader.setFloatUniform("uCursorY", safeCursorY)
                shader.setFloatUniform("uTiltX", tilt.first)
                shader.setFloatUniform("uTiltY", tilt.second)
                paint.shader = shader
                nativeCanvas.drawRect(0f, 0f, w, h, paint)
                true
            }.getOrDefault(false)
        } else {
            false
        }

        if (!renderedShader) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        GlassPalette.DeepObsidian,
                        Color(0xFF0E1D36),
                        Color(0xFF142144),
                        GlassPalette.DeepObsidian
                    ),
                    start = Offset.Zero,
                    end = Offset(w, h)
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        GlassPalette.PrismCyan.copy(alpha = 0.22f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.28f, h * 0.32f),
                    radius = max(w, h) * 0.48f
                ),
                radius = max(w, h) * 0.48f,
                center = Offset(w * 0.28f, h * 0.32f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        GlassPalette.PrismViolet.copy(alpha = 0.20f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.74f, h * 0.68f),
                    radius = max(w, h) * 0.50f
                ),
                radius = max(w, h) * 0.50f,
                center = Offset(w * 0.74f, h * 0.68f)
            )
        }
    }
}

private fun decodeDownsampledUri(context: Context, uriString: String, maxDim: Int): Bitmap? {
    return runCatching {
        val uri = Uri.parse(uriString)
        val resolver = context.contentResolver

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while ((bounds.outWidth / (sampleSize * 2)) >= maxDim &&
            (bounds.outHeight / (sampleSize * 2)) >= maxDim
        ) {
            sampleSize *= 2
        }
        while ((bounds.outWidth / sampleSize) > maxDim * 2 ||
            (bounds.outHeight / sampleSize) > maxDim * 2
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }.getOrNull()
}

private fun loadSystemWallpaperBitmap(context: Context, maxDim: Int): Bitmap? {
    return try {
        val drawable: Drawable = WallpaperManager.getInstance(context).drawable ?: return null
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width <= maxDim && src.height <= maxDim) {
                src
            } else {
                val scale = maxDim.toFloat() / max(src.width, src.height).coerceAtLeast(1)
                val targetW = (src.width * scale).toInt().coerceAtLeast(1)
                val targetH = (src.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(src, targetW, targetH, true)
            }
        } else {
            val intrinsicW = drawable.intrinsicWidth.takeIf { it > 0 } ?: 1080
            val intrinsicH = drawable.intrinsicHeight.takeIf { it > 0 } ?: 1920
            val scale = minOf(1f, maxDim.toFloat() / max(intrinsicW, intrinsicH).coerceAtLeast(1))
            val outW = (intrinsicW * scale).toInt().coerceAtLeast(1)
            val outH = (intrinsicH * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(bmp)
            drawable.setBounds(0, 0, outW, outH)
            drawable.draw(canvas)
            bmp
        }
    } catch (_: SecurityException) {
        null
    } catch (_: Throwable) {
        null
    }
}
