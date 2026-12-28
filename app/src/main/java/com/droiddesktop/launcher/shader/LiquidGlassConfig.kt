package com.droiddesktop.launcher.shader

import com.droiddesktop.launcher.tiling.PixelRect
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Real-world optical Liquid Glass rendering tiers selectable in Control Panel.
 * [MemoryGuard] can temporarily force [ECO] when Android signals memory pressure.
 */
enum class GlassQualityPreset(val displayName: String, val targetFps: Int) {
    ULTRA("Ultra", 120),
    BALANCED("Balanced", 60),
    ECO("Eco", 30)
}

/**
 * Desktop wallpaper rendering source.
 */
enum class WallpaperMode(val displayName: String) {
    LIQUID_MESH("Liquid Mesh"),
    GALLERY_IMAGE("Gallery"),
    SYSTEM_WALLPAPER("System")
}

/**
 * Physical material parameters driving the AGSL Liquid Glass shaders.
 */
data class GlassOpticalParams(
    val refractionHeightPx: Float,
    val refractionAmountPx: Float,
    val chromaticAberration: Float,
    val dispersionBands: Int,
    val blurRadiusPx: Float,
    val fresnelPower: Float,
    val specularIntensity: Float,
    val tintAlpha: Float,
    val ior: Float
)

/**
 * Sample slice of the curved Bezier Genie funnel animation at normalized progress [t] and row [v].
 */
data class GenieSlice(
    val left: Float,
    val right: Float,
    val y: Float
)

/**
 * Pure Kotlin optical & animation math shared between AGSL shaders and unit tests.
 */
object LiquidGlassMath {

    fun opticalParamsFor(preset: GlassQualityPreset): GlassOpticalParams = when (preset) {
        GlassQualityPreset.ULTRA -> GlassOpticalParams(
            refractionHeightPx = 28f,
            refractionAmountPx = 20f,
            chromaticAberration = 0.24f,
            dispersionBands = 7,
            blurRadiusPx = 26f,
            fresnelPower = 5.0f,
            specularIntensity = 0.85f,
            tintAlpha = 0.14f,
            ior = 1.52f
        )
        GlassQualityPreset.BALANCED -> GlassOpticalParams(
            refractionHeightPx = 20f,
            refractionAmountPx = 13f,
            chromaticAberration = 0.14f,
            dispersionBands = 3,
            blurRadiusPx = 18f,
            fresnelPower = 4.2f,
            specularIntensity = 0.68f,
            tintAlpha = 0.18f,
            ior = 1.50f
        )
        GlassQualityPreset.ECO -> GlassOpticalParams(
            refractionHeightPx = 0f,
            refractionAmountPx = 0f,
            chromaticAberration = 0f,
            dispersionBands = 0,
            blurRadiusPx = 10f,
            fresnelPower = 3.0f,
            specularIntensity = 0.42f,
            tintAlpha = 0.28f,
            ior = 1.45f
        )
    }

    /**
     * Smooth low-pass filter for gyroscope / gravity tilt vectors, clamped strictly to [-1, 1].
     */
    fun smoothTilt(
        prev: Pair<Float, Float>,
        raw: Pair<Float, Float>,
        alpha: Float = 0.18f
    ): Pair<Float, Float> {
        val a = alpha.coerceIn(0.01f, 1f)
        val clampedRawX = raw.first.coerceIn(-1f, 1f)
        val clampedRawY = raw.second.coerceIn(-1f, 1f)
        val nx = (prev.first + (clampedRawX - prev.first) * a).coerceIn(-1f, 1f)
        val ny = (prev.second + (clampedRawY - prev.second) * a).coerceIn(-1f, 1f)
        return nx to ny
    }

    /**
     * Schlick Fresnel reflection approximation for dielectrics (glass IOR ~1.5 => F0 ~0.04).
     */
    fun schlickFresnel(cosTheta: Float, ior: Float = 1.52f): Float {
        val c = cosTheta.coerceIn(0f, 1f)
        val r0 = ((1f - ior) / (1f + ior)).let { it * it }
        val oneMinusC = 1f - c
        val pow5 = oneMinusC * oneMinusC * oneMinusC * oneMinusC * oneMinusC
        return (r0 + (1f - r0) * pow5).coerceIn(0f, 1f)
    }

    /**
     * Evaluates a smooth cubic-Bezier S-curve Genie funnel slice.
     *
     * @param t Animation progress in [0, 1] where 0 = full window rectangle, 1 = fully collapsed
     *          onto ([targetX], [targetY]) on the 95% floating taskbar.
     * @param v Normalized vertical coordinate in [0, 1] (0 = top of window, 1 = bottom near taskbar).
     */
    fun evaluateGenieCurve(
        t: Float,
        v: Float,
        windowRect: PixelRect,
        targetX: Float,
        targetY: Float
    ): GenieSlice {
        val clampedT = t.coerceIn(0f, 1f)
        val clampedV = v.coerceIn(0f, 1f)

        // Smoothstep S-curve along vertical axis gives the iconic liquid funnel pinch.
        val sCurve = clampedV * clampedV * (3f - 2f * clampedV)
        val funnelLead = smoothStep(0f, 1f, clampedT * (0.55f + 0.65f * sCurve))
        val verticalCollapse = smoothStep(0f, 1f, (clampedT - 0.12f * (1f - clampedV)) / 0.88f)
        val globalShrink = clampedT * clampedT

        val edgeBlend = max(funnelLead * (0.35f + 0.65f * sCurve), globalShrink).coerceIn(0f, 1f)
        val halfTargetWidth = 6f * (1f - clampedT)
        val targetLeft = targetX - halfTargetWidth
        val targetRight = targetX + halfTargetWidth

        // Add subtle organic curve bulge near the neck when mid-transition.
        val neckWave = sin(clampedV * PI.toFloat()) * sin(clampedT * PI.toFloat()) * 14f
        val left = lerp(windowRect.left.toFloat(), targetLeft, edgeBlend) + neckWave * (targetX - windowRect.centerX).coerceIn(-1f, 1f) * 0.08f
        val right = lerp(windowRect.right.toFloat(), targetRight, edgeBlend) + neckWave * (targetX - windowRect.centerX).coerceIn(-1f, 1f) * 0.08f

        val baseY = lerp(windowRect.top.toFloat(), windowRect.bottom.toFloat(), clampedV)
        val y = lerp(baseY, targetY, verticalCollapse)

        return GenieSlice(
            left = min(left, right),
            right = max(left, right),
            y = y
        )
    }

    fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 == edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun arcLift(x: Float): Float {
        val c = x.coerceIn(-1f, 1f)
        return 1f - kotlin.math.sqrt((1f - c * c).coerceAtLeast(0f))
    }

    fun lightDirectionFromTilt(tiltX: Float, tiltY: Float): Pair<Float, Float> {
        val angle = kotlin.math.atan2(tiltY.toDouble(), tiltX.toDouble())
        return cos(angle).toFloat() to sin(angle).toFloat()
    }
}
