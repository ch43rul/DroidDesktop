package com.droiddesktop.launcher.shader

import com.droiddesktop.launcher.tiling.PixelRect
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure-Kotlin frame evaluator for the crisp `< 90ms` native Canvas Caustic Bloom transition
 * replacing the disconnected synthetic Genie funnel card.
 */
data class CausticBloomFrame(
    val progress: Float,
    val rectLeft: Float,
    val rectTop: Float,
    val rectRight: Float,
    val rectBottom: Float,
    val rimAlpha: Float,
    val fillAlpha: Float,
    val anchorAlpha: Float,
    val anchorRadiusPx: Float
)

object CausticBloomMath {
    const val CAUSTIC_BLOOM_DURATION_MS = 80L
    const val CAUSTIC_BLOOM_DURATION_NANOS = CAUSTIC_BLOOM_DURATION_MS * 1_000_000L
    const val MAX_CONCURRENT_BLOOMS = 6

    private const val MIN_SCALE = 0.94f
    private const val SCALE_DELTA = 1f - MIN_SCALE

    fun evaluate(
        progressRaw: Float,
        rect: PixelRect,
        anchorX: Float,
        anchorY: Float,
        isOpening: Boolean,
        density: Float
    ): CausticBloomFrame {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val t = if (progressRaw.isFinite()) progressRaw.coerceIn(0f, 1f) else 1f
        val inv = 1f - t
        val eased = 1f - inv * inv * inv

        val scale = if (isOpening) {
            MIN_SCALE + SCALE_DELTA * eased
        } else {
            1f - SCALE_DELTA * eased
        }

        val cx = rect.centerX
        val cy = rect.centerY
        val halfW = rect.width * 0.5f * scale
        val halfH = rect.height * 0.5f * scale

        if (t >= 1f) {
            return CausticBloomFrame(
                progress = 1f,
                rectLeft = cx - halfW,
                rectTop = cy - halfH,
                rectRight = cx + halfW,
                rectBottom = cy + halfH,
                rimAlpha = 0f,
                fillAlpha = 0f,
                anchorAlpha = 0f,
                anchorRadiusPx = 0f
            )
        }

        val pulse = sin(t * PI.toFloat()).coerceIn(0f, 1f)
        val fadeOut = (1f - t).coerceIn(0f, 1f)
        val rimAlpha = (if (isOpening) 0.92f * fadeOut + 0.08f * pulse else 0.80f * fadeOut).coerceIn(0f, 1f)
        val fillAlpha = (0.16f * pulse * fadeOut).coerceIn(0f, 1f)
        val anchorAlpha = (0.72f * pulse).coerceIn(0f, 1f)
        val hasValidAnchor = anchorX.isFinite() && anchorY.isFinite()
        val anchorRadiusPx = if (hasValidAnchor) {
            (8f + 22f * eased) * safeDensity
        } else {
            0f
        }

        return CausticBloomFrame(
            progress = t,
            rectLeft = cx - halfW,
            rectTop = cy - halfH,
            rectRight = cx + halfW,
            rectBottom = cy + halfH,
            rimAlpha = rimAlpha,
            fillAlpha = fillAlpha,
            anchorAlpha = anchorAlpha,
            anchorRadiusPx = anchorRadiusPx
        )
    }
}
