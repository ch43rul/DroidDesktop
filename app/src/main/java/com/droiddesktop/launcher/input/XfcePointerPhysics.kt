package com.droiddesktop.launcher.input

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.truncate

/**
 * Pure-Kotlin XFCE/libinput-inspired nonlinear sigmoid pointer acceleration curve
 * with sub-pixel remainder preservation.
 *
 * Slow micro-movements stay close to 1:1 precision while fast sweeps accelerate
 * smoothly to cross wide desktop workspaces in a single gesture.
 */
class XfcePointerPhysics(
    var sensitivity: Float = 1.35f,
    var acceleration: Float = 1.25f
) {
    private var remainderX: Float = 0f
    private var remainderY: Float = 0f

    /**
     * Converts a raw touch delta (px) over [dtMs] milliseconds into an accelerated
     * pixel displacement pair while preserving fractional sub-pixel remainders.
     * Guaranteed never to return NaN or Infinity, even when [dtMs] <= 0.
     */
    fun computeDelta(rawDx: Float, rawDy: Float, dtMs: Long): Pair<Float, Float> {
        if (!rawDx.isFinite() || !rawDy.isFinite()) return 0f to 0f

        val clampedDx = rawDx.coerceIn(-MAX_RAW_DELTA_PX, MAX_RAW_DELTA_PX)
        val clampedDy = rawDy.coerceIn(-MAX_RAW_DELTA_PX, MAX_RAW_DELTA_PX)
        if (clampedDx == 0f && clampedDy == 0f) return 0f to 0f

        val safeDtMs = when {
            dtMs <= 0L -> DEFAULT_FRAME_DT_MS
            dtMs > MAX_FRAME_DT_MS -> MAX_FRAME_DT_MS
            else -> dtMs.toFloat()
        }

        val safeSens = if (sensitivity.isFinite()) sensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY) else 1.35f
        val safeAccel = if (acceleration.isFinite()) acceleration.coerceIn(MIN_ACCELERATION, MAX_ACCELERATION) else 1.25f

        val distance = hypot(clampedDx, clampedDy)
        val velocityPxPerMs = (distance / safeDtMs).coerceAtLeast(0f)

        val gain = computeSigmoidGain(velocityPxPerMs, safeSens, safeAccel)
        val scaledDx = clampedDx * gain
        val scaledDy = clampedDy * gain

        val totalX = scaledDx + remainderX
        val totalY = scaledDy + remainderY

        if (!totalX.isFinite() || !totalY.isFinite()) {
            resetRemainder()
            return 0f to 0f
        }

        val emittedX = truncate(totalX)
        val emittedY = truncate(totalY)

        remainderX = totalX - emittedX
        remainderY = totalY - emittedY

        return emittedX to emittedY
    }

    /**
     * Clears accumulated fractional sub-pixel motion remainders.
     */
    fun resetRemainder() {
        remainderX = 0f
        remainderY = 0f
    }

    private fun computeSigmoidGain(velocityPxPerMs: Float, safeSens: Float, safeAccel: Float): Float {
        // Normalized sigmoid: 0.0 at v = 0 px/ms, smoothly saturating at 1.0 for fast sweeps.
        val raw = sigmoid(SIGMOID_STEEPNESS * (velocityPxPerMs - SIGMOID_MIDPOINT_PX_PER_MS))
        val baseline = sigmoid(-SIGMOID_STEEPNESS * SIGMOID_MIDPOINT_PX_PER_MS)
        val denom = (1f - baseline).coerceAtLeast(1e-4f)
        val normalized = ((raw - baseline) / denom).coerceIn(0f, 1f)

        val factor = BASE_PRECISION_FACTOR + MAX_ACCEL_BOOST * safeAccel * normalized
        val gain = factor * safeSens
        return if (gain.isFinite()) gain.coerceAtLeast(0f) else safeSens
    }

    private fun sigmoid(x: Float): Float {
        val clamped = x.coerceIn(-40f, 40f)
        return (1.0 / (1.0 + exp(-clamped.toDouble()))).toFloat()
    }

    private companion object {
        const val DEFAULT_FRAME_DT_MS = 16f
        const val MAX_FRAME_DT_MS = 120f
        const val MAX_RAW_DELTA_PX = 10_000f

        const val MIN_SENSITIVITY = 0.25f
        const val MAX_SENSITIVITY = 4.0f
        const val MIN_ACCELERATION = 0.0f
        const val MAX_ACCELERATION = 3.0f

        const val BASE_PRECISION_FACTOR = 1.0f
        const val MAX_ACCEL_BOOST = 2.2f
        const val SIGMOID_MIDPOINT_PX_PER_MS = 0.75f
        const val SIGMOID_STEEPNESS = 3.5f
    }
}
