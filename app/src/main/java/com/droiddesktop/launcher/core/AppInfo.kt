package com.droiddesktop.launcher.core

/**
 * Metadata representing a launchable Android application installed on the device.
 * Icons are fetched separately via [InstalledAppsRepository] bounded LRU cache
 * so large app lists never inflate heap memory.
 */
data class AppInfo(
    val packageName: String,
    val className: String,
    val label: String,
    val componentKey: String = "$packageName/$className"
)
