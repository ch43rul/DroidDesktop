package com.droiddesktop.launcher.shader

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.droiddesktop.launcher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Zero-FPS static desktop wallpaper surface (zero continuous shader/frame loops):
 * - [WallpaperMode.LIQUID_MESH]: static high-resolution dark glass ribbon image
 *   (`R.drawable.default_desktop_wallpaper`) — zero GPU animation overhead.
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
    customWallpaperUri: String? = null,
    themeMode: com.droiddesktop.launcher.ui.theme.DesktopThemeMode =
        com.droiddesktop.launcher.ui.theme.DesktopThemeMode.LIQUID_GLASS
) {
    val context = LocalContext.current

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
                StaticDefaultWallpaper(themeMode = themeMode, modifier = modifier)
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
            StaticDefaultWallpaper(themeMode = themeMode, modifier = modifier)
        }
    }
}

@Composable
private fun StaticDefaultWallpaper(
    themeMode: com.droiddesktop.launcher.ui.theme.DesktopThemeMode,
    modifier: Modifier = Modifier
) {
    val resId = when (themeMode) {
        com.droiddesktop.launcher.ui.theme.DesktopThemeMode.WINDOWS_11 -> R.drawable.win11_bloom_wallpaper
        com.droiddesktop.launcher.ui.theme.DesktopThemeMode.LIQUID_GLASS -> R.drawable.default_desktop_wallpaper
    }
    Image(
        painter = painterResource(id = resId),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize()
    )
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
