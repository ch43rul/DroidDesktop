package com.droiddesktop.launcher.core

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.droiddesktop.launcher.tiling.SystemSafeInsets

/**
 * Reads live 4-edge safe system insets (`left`, `top`, `right`, `bottom`) combining
 * `statusBars()`, `navigationBars()`, and `displayCutout()` while excluding `ime()`.
 *
 * Maintains a `(rotation, widthPx, heightPx)`-keyed [DisplayInsetsCache] populated only from
 * full-display sources (`DesktopActivity.window.decorView` and `WindowMetrics.windowInsets`) so
 * Service contexts on OEM ROMs never fall back to zero or leak rotated insets across flips.
 */
object DisplayInsetsReader {

    private val cache = DisplayInsetsCache()

    @Volatile
    var ignoreHiddenNavBar: Boolean = false

    fun clearCache() {
        cache.clear()
    }

    fun fromWindowInsets(insets: WindowInsets): SystemSafeInsets {
        val statusBars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
        val navBars = if (ignoreHiddenNavBar) {
            insets.getInsets(WindowInsets.Type.navigationBars())
        } else {
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        }
        val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
        return SystemSafeInsets(
            left = maxOf(statusBars.left, navBars.left, cutout.left).coerceAtLeast(0),
            top = maxOf(statusBars.top, navBars.top, cutout.top).coerceAtLeast(0),
            right = maxOf(statusBars.right, navBars.right, cutout.right).coerceAtLeast(0),
            bottom = maxOf(statusBars.bottom, navBars.bottom, cutout.bottom).coerceAtLeast(0)
        )
    }

    fun updateFromViewInsets(view: View, insets: WindowInsets): SystemSafeInsets {
        val context = view.context
        val wm = context.getSystemService(WindowManager::class.java)
        val parsed = fromWindowInsets(insets)
        val (widthPx, heightPx) = readDisplaySize(context, wm)
        val rotation = readRotation(context, wm, view)
        val cached = cache.update(rotation, widthPx, heightPx, parsed)
        return if (cached.top > 0) {
            cached
        } else {
            cached.copy(top = readDimenPx(context, "status_bar_height"))
        }
    }

    fun read(context: Context, windowManager: WindowManager? = null): SystemSafeInsets {
        val wm = windowManager ?: context.getSystemService(WindowManager::class.java)
        val (widthPx, heightPx) = readDisplaySize(context, wm)
        val rotation = readRotation(context, wm, null)
        val isLandscape = widthPx >= heightPx

        val liveInsets = wm?.let {
            runCatching { fromWindowInsets(it.currentWindowMetrics.windowInsets) }.getOrNull()
        }

        if (liveInsets != null && DisplayInsetsCache.hasAnyInset(liveInsets)) {
            val resolved = cache.update(rotation, widthPx, heightPx, liveInsets)
            val top = if (resolved.top > 0) resolved.top else readDimenPx(context, "status_bar_height")
            return resolved.copy(top = top)
        }

        val cached = cache.get(rotation, widthPx, heightPx)
        if (cached != null) {
            val top = if (cached.top > 0) cached.top else readDimenPx(context, "status_bar_height")
            return cached.copy(top = top)
        }

        // Last-resort dimens fallback only when both WindowMetrics and full-display caches are empty.
        val statusBarFallback = readDimenPx(context, "status_bar_height")
        val navBarBottomFallback = if (!isLandscape && !ignoreHiddenNavBar) {
            readDimenPx(context, "navigation_bar_height")
        } else {
            0
        }
        return SystemSafeInsets(
            left = 0,
            top = statusBarFallback,
            right = 0,
            bottom = navBarBottomFallback
        )
    }

    fun readSystemNavBarBottomPx(context: Context, windowManager: WindowManager? = null): Int =
        read(context, windowManager).bottom.coerceAtLeast(0)

    fun isLandscape(context: Context, windowManager: WindowManager? = null): Boolean {
        val (widthPx, heightPx) = readDisplaySize(context, windowManager ?: context.getSystemService(WindowManager::class.java))
        return widthPx >= heightPx
    }

    private fun readDisplaySize(context: Context, windowManager: WindowManager?): Pair<Int, Int> {
        val bounds = windowManager?.let { runCatching { it.currentWindowMetrics.bounds }.getOrNull() }
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            return bounds.width() to bounds.height()
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(0) to dm.heightPixels.coerceAtLeast(0)
    }

    private fun readRotation(context: Context, windowManager: WindowManager?, view: View?): Int {
        val fromView = view?.let { runCatching { it.display?.rotation }.getOrNull() }
        if (fromView != null) return fromView
        val fromContext = runCatching { context.display?.rotation }.getOrNull()
        if (fromContext != null) return fromContext
        val fromDm = context.getSystemService(DisplayManager::class.java)
            ?.let { runCatching { it.getDisplay(Display.DEFAULT_DISPLAY)?.rotation }.getOrNull() }
        if (fromDm != null) return fromDm
        @Suppress("DEPRECATION")
        val fromWm = windowManager?.let { runCatching { it.defaultDisplay?.rotation }.getOrNull() }
        return fromWm ?: DisplayInsetsCache.UNKNOWN_ROTATION
    }

    private fun readDimenPx(context: Context, name: String): Int {
        val resId = context.resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) {
            runCatching { context.resources.getDimensionPixelSize(resId) }.getOrDefault(0).coerceAtLeast(0)
        } else {
            0
        }
    }
}
