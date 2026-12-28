package com.droiddesktop.launcher.shader

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared optical state and zero-allocation singleton cache for compiled AGSL [RuntimeShader]
 * instances. Each shader key is compiled once per process and updated solely via
 * `setFloatUniform` calls to eliminate per-frame compilation stutters and GC churn.
 */
class LiquidGlassShaderEngine {

    private val _cursorPosition = MutableStateFlow(Offset.Zero)
    val cursorPosition: StateFlow<Offset> = _cursorPosition.asStateFlow()

    private val _tiltVector = MutableStateFlow(0f to 0f)
    val tiltVector: StateFlow<Pair<Float, Float>> = _tiltVector.asStateFlow()

    private val _effectivePreset = MutableStateFlow(GlassQualityPreset.BALANCED)
    val effectivePreset: StateFlow<GlassQualityPreset> = _effectivePreset.asStateFlow()

    private val _isDesktopVisible = MutableStateFlow(true)
    val isDesktopVisible: StateFlow<Boolean> = _isDesktopVisible.asStateFlow()

    private val _pressRipple = MutableStateFlow(Triple(0f, 0f, 0f))
    val pressRipple: StateFlow<Triple<Float, Float, Float>> = _pressRipple.asStateFlow()

    fun updateCursorPosition(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        val prev = _cursorPosition.value
        if (prev.x == x && prev.y == y) return
        _cursorPosition.value = Offset(x, y)
    }

    fun updateTilt(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        val cx = x.coerceIn(-1f, 1f)
        val cy = y.coerceIn(-1f, 1f)
        val prev = _tiltVector.value
        if (prev.first == cx && prev.second == cy) return
        _tiltVector.value = cx to cy
    }

    fun updateEffectivePreset(preset: GlassQualityPreset) {
        if (_effectivePreset.value == preset) return
        _effectivePreset.value = preset
    }

    fun setDesktopVisible(visible: Boolean) {
        if (_isDesktopVisible.value == visible) return
        _isDesktopVisible.value = visible
    }

    fun updatePressRipple(x: Float, y: Float, progress: Float) {
        if (!x.isFinite() || !y.isFinite() || !progress.isFinite()) return
        _pressRipple.value = Triple(x, y, progress.coerceIn(0f, 1f))
    }

    fun clearPressRipple() {
        val prev = _pressRipple.value
        if (prev.third == 0f) return
        _pressRipple.value = Triple(prev.first, prev.second, 0f)
    }

    /**
     * Returns a cached [RuntimeShader] compiled once for [key], or `null` if running on
     * a non-GPU/software environment or if shader compilation fails.
     */
    fun getOrCreateShader(key: String, source: String): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val cached = shaderCache[key]
        if (cached != null) return cached
        if (failedShaderKeys.contains(key)) return null

        synchronized(cacheLock) {
            shaderCache[key]?.let { return it }
            if (failedShaderKeys.contains(key)) return null
            val compiled = runCatching { RuntimeShader(source) }.getOrNull()
            if (compiled != null) {
                shaderCache[key] = compiled
            } else {
                failedShaderKeys.add(key)
            }
            return compiled
        }
    }

    fun clearShaders() {
        synchronized(cacheLock) {
            shaderCache.clear()
            failedShaderKeys.clear()
        }
    }

    companion object {
        private val cacheLock = Any()
        private val shaderCache = ConcurrentHashMap<String, RuntimeShader>()
        private val failedShaderKeys = ConcurrentHashMap.newKeySet<String>()

        val shared: LiquidGlassShaderEngine by lazy { LiquidGlassShaderEngine() }
    }
}
