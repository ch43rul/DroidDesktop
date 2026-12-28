package com.droiddesktop.launcher.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Loads launchable Android apps via [LauncherApps] on [Dispatchers.IO] and caches
 * downsampled 96x96 app icons inside a bounded 16 MB [LruCache].
 */
class InstalledAppsRepository(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val appContext: Context = context.applicationContext
    private val launcherApps: LauncherApps? =
        appContext.getSystemService(LauncherApps::class.java)
    private val packageManager = appContext.packageManager

    private val iconCache = object : LruCache<String, Bitmap>(MAX_ICON_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    private val _apps = MutableStateFlow<List<AppInfo>>(emptyList())
    val apps: StateFlow<List<AppInfo>> = _apps.asStateFlow()

    @Volatile
    private var receiverRegistered = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val changedPackage = intent?.data?.schemeSpecificPart
            if (!changedPackage.isNullOrBlank()) {
                evictIconsForPackage(changedPackage)
            }
            loadApps()
        }
    }

    fun loadApps() {
        scope.launch(Dispatchers.IO) {
            val la = launcherApps ?: return@launch
            val activities = runCatching {
                la.getActivityList(null, Process.myUserHandle())
            }.getOrDefault(emptyList())

            val loaded = ArrayList<AppInfo>(activities.size)
            val seenKeys = HashSet<String>(activities.size)
            for (activity in activities) {
                val packageName = activity.applicationInfo.packageName ?: continue
                if (packageName == appContext.packageName) continue
                val className = activity.componentName.className ?: continue
                val key = "$packageName/$className"
                if (!seenKeys.add(key)) continue

                val label = activity.label?.toString()?.trim()
                    .takeUnless { it.isNullOrEmpty() } ?: packageName

                loaded.add(
                    AppInfo(
                        packageName = packageName,
                        className = className,
                        label = label,
                        componentKey = key
                    )
                )

                if (iconCache.get(key) == null) {
                    val bitmap = runCatching {
                        activity.getIcon(0)?.let(::drawableToIconBitmap)
                    }.getOrNull()
                    if (bitmap != null) {
                        iconCache.put(key, bitmap)
                    }
                }
            }

            loaded.sortBy { it.label.lowercase(Locale.ROOT) }
            _apps.value = loaded
        }
    }

    fun getAppIcon(packageName: String, className: String? = null): Bitmap? {
        if (packageName.isBlank()) return null
        val targetApp = if (className == null) getAppByPackage(packageName) else null
        val resolvedClass = className ?: targetApp?.className
        val cacheKey = if (!resolvedClass.isNullOrBlank()) "$packageName/$resolvedClass" else packageName

        iconCache.get(cacheKey)?.let { cached ->
            if (!cached.isRecycled) return cached
            iconCache.remove(cacheKey)
        }

        val bitmap = loadIconUncached(packageName, resolvedClass) ?: return null
        iconCache.put(cacheKey, bitmap)
        return bitmap
    }

    fun getAppByPackage(packageName: String): AppInfo? {
        if (packageName.isBlank()) return null
        return _apps.value.firstOrNull { it.packageName == packageName }
    }

    fun trimIconCache(maxBytes: Int) {
        if (maxBytes <= 0) {
            iconCache.evictAll()
        } else {
            iconCache.trimToSize(maxBytes)
        }
    }

    fun registerPackageReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        runCatching {
            appContext.registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    fun unregisterPackageReceiver() {
        if (!receiverRegistered) return
        runCatching {
            appContext.unregisterReceiver(packageReceiver)
        }
        receiverRegistered = false
    }

    private fun evictIconsForPackage(packageName: String) {
        val prefix = "$packageName/"
        val snapshotKeys = iconCache.snapshot().keys
        for (key in snapshotKeys) {
            if (key == packageName || key.startsWith(prefix)) {
                iconCache.remove(key)
            }
        }
    }

    private fun loadIconUncached(packageName: String, className: String?): Bitmap? {
        val drawable = runCatching {
            val activities = launcherApps?.getActivityList(packageName, Process.myUserHandle())
            val match = if (!className.isNullOrBlank()) {
                activities?.firstOrNull { it.componentName.className == className }
            } else {
                activities?.firstOrNull()
            }
            match?.getIcon(0) ?: packageManager.getApplicationIcon(packageName)
        }.getOrNull() ?: return null
        return drawableToIconBitmap(drawable)
    }

    private fun drawableToIconBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable) {
            val src = drawable.bitmap
            if (src != null && !src.isRecycled) {
                return if (src.width == ICON_SIZE_PX && src.height == ICON_SIZE_PX) {
                    src
                } else {
                    Bitmap.createScaledBitmap(src, ICON_SIZE_PX, ICON_SIZE_PX, true)
                }
            }
        }
        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, ICON_SIZE_PX, ICON_SIZE_PX)
        drawable.draw(canvas)
        return bitmap
    }

    private companion object {
        const val ICON_SIZE_PX = 96
        const val MAX_ICON_CACHE_BYTES = 16 * 1024 * 1024
    }
}
