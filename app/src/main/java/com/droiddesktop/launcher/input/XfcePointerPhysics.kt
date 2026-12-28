package com.droiddesktop.launcher.input

import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.truncate

/**
 * Pure-Kotlin CanvaLite-ported pointer acceleration curve with finite guards and
 * sub-pixel remainder preservation.
 *
 * Slow micro-movements stay precise and responsive while fast sweeps accelerate
 * smoothly to cross wide desktop workspaces in a single stroke.
 */
class XfcePointerPhysics(
    var sensitivity: Float = DEFAULT_SENSITIVITY,
    var accelerationPower: Float = DEFAULT_ACCELERATION_POWER
) {
    private var remainderX: Float = 0f
    private var remainderY: Float = 0f

    /**
     * Scales an external acceleration setting (`0.5f..3.0f`) cleanly into the
     * CanvaLite exponent range (`0.8f..1.6f`).
     */
    fun setAcceleration(a: Float) {
        accelerationPower = if (a.isFinite()) {
            val normalized = ((a - MIN_INPUT_ACCELERATION) / (MAX_INPUT_ACCELERATION - MIN_INPUT_ACCELERATION))
                .coerceIn(0f, 1f)
            MIN_ACCELERATION_POWER + normalized * (MAX_ACCELERATION_POWER - MIN_ACCELERATION_POWER)
        } else {
            DEFAULT_ACCELERATION_POWER
        }
    }

    /**
     * Converts a raw touch delta (px) into an accelerated pixel displacement pair using
     * CanvaLite's `VirtualMouseMath.applyPointerAcceleration` curve while preserving
     * fractional sub-pixel remainders.
     *
     * Guaranteed never to return NaN or Infinity, even when [dtMs] <= 0.
     */
    fun computeDelta(rawDx: Float, rawDy: Float, dtMs: Long = DEFAULT_FRAME_DT_MS): Pair<Float, Float> {
        if (!rawDx.isFinite() || !rawDy.isFinite()) return 0f to 0f

        val clampedDx = rawDx.coerceIn(-MAX_RAW_DELTA_PX, MAX_RAW_DELTA_PX)
        val clampedDy = rawDy.coerceIn(-MAX_RAW_DELTA_PX, MAX_RAW_DELTA_PX)
        val dist = hypot(clampedDx.toDouble(), clampedDy.toDouble()).toFloat()
        if (!dist.isFinite() || dist < MIN_DISTANCE_PX) return 0f to 0f

        // Validate dtMs purely to preserve signature semantics without introducing jitter.
        if (dtMs == Long.MIN_VALUE) {
            return 0f to 0f
        }

        val safeSens = if (sensitivity.isFinite()) {
            sensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
        } else {
            DEFAULT_SENSITIVITY
        }
        val safePower = if (accelerationPower.isFinite()) {
            accelerationPower.coerceIn(MIN_ACCELERATION_POWER, MAX_ACCELERATION_POWER)
        } else {
            DEFAULT_ACCELERATION_POWER
        }

        val accel = (1.0f + (dist / ACCEL_REFERENCE_DIST_PX)
            .coerceAtMost(MAX_ACCEL_INPUT_RATIO)
            .pow(safePower)) * safeSens
        if (!accel.isFinite()) return 0f to 0f

        val totalX = clampedDx * accel + remainderX
        val totalY = clampedDy * accel + remainderY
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

    companion object {
        const val DEFAULT_SENSITIVITY = 1.45f
        const val DEFAULT_ACCELERATION_POWER = 1.1f

        private const val DEFAULT_FRAME_DT_MS = 16L
        private const val MAX_RAW_DELTA_PX = 10_000f
        private const val MIN_DISTANCE_PX = 0.01f

        private const val ACCEL_REFERENCE_DIST_PX = 24f
        private const val MAX_ACCEL_INPUT_RATIO = 1.25f

        private const val MIN_SENSITIVITY = 0.4f
        private const val MAX_SENSITIVITY = 3.0f

        private const val MIN_ACCELERATION_POWER = 0.8f
        private const val MAX_ACCELERATION_POWER = 1.6f
        private const val MIN_INPUT_ACCELERATION = 0.5f
        private const val MAX_INPUT_ACCELERATION = 3.0f
    }
}
