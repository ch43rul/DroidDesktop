package com.droiddesktop.launcher.core

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import com.droiddesktop.launcher.shader.GlassQualityPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

/**
 * Tracks device RAM availability and Android trim-memory signals so rendering shaders
 * can automatically step down to [GlassQualityPreset.ECO] under memory pressure.
 */
class MemoryGuard(context: Context) {

    private val activityManager: ActivityManager? =
        context.applicationContext.getSystemService(ActivityManager::class.java)

    private val _availableRamMb = MutableStateFlow(0L)
    val availableRamMb: StateFlow<Long> = _availableRamMb.asStateFlow()

    private val _totalRamMb = MutableStateFlow(0L)
    val totalRamMb: StateFlow<Long> = _totalRamMb.asStateFlow()

    private val _isUnderMemoryPressure = MutableStateFlow(false)
    val isUnderMemoryPressure: StateFlow<Boolean> = _isUnderMemoryPressure.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        val am = activityManager ?: return
        val info = ActivityManager.MemoryInfo()
        runCatching {
            am.getMemoryInfo(info)
        }.onSuccess {
            val availMb = (info.availMem / BYTES_PER_MB).coerceAtLeast(0L)
            val totalMb = (info.totalMem / BYTES_PER_MB).coerceAtLeast(0L)
            _availableRamMb.value = availMb
            _totalRamMb.value = totalMb

            val recoveryThresholdMb = max(MIN_RECOVERY_RAM_MB, (totalMb * RECOVERY_RATIO).toLong())
            if (info.lowMemory) {
                _isUnderMemoryPressure.value = true
            } else if (_isUnderMemoryPressure.value && availMb >= recoveryThresholdMb) {
                _isUnderMemoryPressure.value = false
            }
        }
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int, onTrimCaches: () -> Unit = {}) {
        refresh()
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            _isUnderMemoryPressure.value = true
            onTrimCaches()
        }
    }

    fun effectivePreset(requested: GlassQualityPreset): GlassQualityPreset =
        if (_isUnderMemoryPressure.value) GlassQualityPreset.ECO else requested

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
        const val MIN_RECOVERY_RAM_MB = 512L
        const val RECOVERY_RATIO = 0.15
    }
}
