package com.droiddesktop.launcher.shader

import com.droiddesktop.launcher.tiling.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class LiquidGlassMathTest {

    private val eps = 1e-3f

    @Test
    fun opticalParamsFor_ultraHasSevenDispersionBands() {
        val params = LiquidGlassMath.opticalParamsFor(GlassQualityPreset.ULTRA)
        assertEquals(7, params.dispersionBands)
        assertTrue(params.refractionHeightPx > 0f)
        assertTrue(params.refractionAmountPx > 0f)
        assertTrue(params.chromaticAberration > 0f)
        assertTrue(params.blurRadiusPx > 0f)
        assertTrue(params.ior >= 1.50f)
    }

    @Test
    fun opticalParamsFor_balancedHasThreeDispersionBands() {
        val ultra = LiquidGlassMath.opticalParamsFor(GlassQualityPreset.ULTRA)
        val balanced = LiquidGlassMath.opticalParamsFor(GlassQualityPreset.BALANCED)
        assertEquals(3, balanced.dispersionBands)
        assertTrue(balanced.refractionHeightPx in 1f..ultra.refractionHeightPx)
        assertTrue(balanced.chromaticAberration in 0.01f..ultra.chromaticAberration)
        assertTrue(balanced.blurRadiusPx < ultra.blurRadiusPx)
    }

    @Test
    fun opticalParamsFor_ecoHasZeroDispersionBands() {
        val eco = LiquidGlassMath.opticalParamsFor(GlassQualityPreset.ECO)
        assertEquals(0, eco.dispersionBands)
        assertEquals(0f, eco.refractionHeightPx, eps)
        assertEquals(0f, eco.refractionAmountPx, eps)
        assertEquals(0f, eco.chromaticAberration, eps)
        assertTrue(eco.blurRadiusPx > 0f)
    }

    @Test
    fun schlickFresnel_matchesDielectricBoundariesAndMonotonicity() {
        val ior = 1.52f
        val expectedF0 = ((1f - ior) / (1f + ior)).let { it * it }

        assertEquals(1f, LiquidGlassMath.schlickFresnel(0f, ior), eps)
        assertEquals(expectedF0, LiquidGlassMath.schlickFresnel(1f, ior), eps)
        assertEquals(1f, LiquidGlassMath.schlickFresnel(-0.5f, ior), eps)
        assertEquals(expectedF0, LiquidGlassMath.schlickFresnel(1.5f, ior), eps)

        var prev = LiquidGlassMath.schlickFresnel(0f, ior)
        for (i in 1..10) {
            val cosTheta = i / 10f
            val cur = LiquidGlassMath.schlickFresnel(cosTheta, ior)
            assertTrue("Fresnel should strictly decrease with cosTheta", cur <= prev)
            assertTrue("Fresnel should stay in [0, 1]", cur in 0f..1f)
            prev = cur
        }
    }

    @Test
    fun smoothTilt_clampsAndFiltersSmoothly() {
        val clampedHigh = LiquidGlassMath.smoothTilt(0f to 0f, 5f to -10f, alpha = 1f)
        assertEquals(1f, clampedHigh.first, eps)
        assertEquals(-1f, clampedHigh.second, eps)

        val partial = LiquidGlassMath.smoothTilt(0f to 0f, 1f to -1f, alpha = 0.25f)
        assertEquals(0.25f, partial.first, eps)
        assertEquals(-0.25f, partial.second, eps)

        val alphaLow = LiquidGlassMath.smoothTilt(0.5f to -0.5f, -5f to 5f, alpha = -2f)
        assertTrue(alphaLow.first in -1f..1f)
        assertTrue(alphaLow.second in -1f..1f)
        assertTrue(alphaLow.first < 0.5f && alphaLow.second > -0.5f)

        var state = 0f to 0f
        repeat(40) {
            state = LiquidGlassMath.smoothTilt(state, 0.8f to -0.6f, alpha = 0.18f)
        }
        assertEquals(0.8f, state.first, 0.01f)
        assertEquals(-0.6f, state.second, 0.01f)
    }

    @Test
    fun arcLift_respectsUnitCircleBoundsAndSymmetry() {
        assertEquals(0f, LiquidGlassMath.arcLift(0f), eps)
        assertEquals(1f, LiquidGlassMath.arcLift(1f), eps)
        assertEquals(1f, LiquidGlassMath.arcLift(-1f), eps)
        assertEquals(1f, LiquidGlassMath.arcLift(2.5f), eps)
        assertEquals(1f, LiquidGlassMath.arcLift(-2.5f), eps)

        var prev = 0f
        for (i in 1..10) {
            val x = i / 10f
            val pos = LiquidGlassMath.arcLift(x)
            val neg = LiquidGlassMath.arcLift(-x)
            assertEquals(pos, neg, eps)
            assertTrue(pos >= prev)
            assertTrue(pos in 0f..1f)
            prev = pos
        }
    }

    @Test
    fun evaluateGenieCurve_boundariesAndNonLinearPinch() {
        val windowRect = PixelRect(left = 200, top = 120, right = 1400, bottom = 860)
        val targetX = 960f
        val targetY = 1040f

        // t = 0 => full window rectangle at every vertical slice.
        for (v in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val slice = LiquidGlassMath.evaluateGenieCurve(0f, v, windowRect, targetX, targetY)
            assertEquals(windowRect.left.toFloat(), slice.left, eps)
            assertEquals(windowRect.right.toFloat(), slice.right, eps)
            val expectedY = windowRect.top + (windowRect.bottom - windowRect.top) * v
            assertEquals(expectedY, slice.y, eps)
            assertTrue(slice.left <= slice.right)
        }

        // t = 1 => completely converged onto taskbar icon anchor (targetX, targetY).
        for (v in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val slice = LiquidGlassMath.evaluateGenieCurve(1f, v, windowRect, targetX, targetY)
            assertEquals(targetX, slice.left, eps)
            assertEquals(targetX, slice.right, eps)
            assertEquals(targetY, slice.y, eps)
            assertTrue(slice.left <= slice.right)
        }

        // t = 0.5 => non-linear S-curve pinch: bottom (near taskbar) is strictly narrower than top.
        val topMid = LiquidGlassMath.evaluateGenieCurve(0.5f, 0f, windowRect, targetX, targetY)
        val centerMid = LiquidGlassMath.evaluateGenieCurve(0.5f, 0.5f, windowRect, targetX, targetY)
        val bottomMid = LiquidGlassMath.evaluateGenieCurve(0.5f, 1f, windowRect, targetX, targetY)
        val topWidth = topMid.right - topMid.left
        val centerWidth = centerMid.right - centerMid.left
        val bottomWidth = bottomMid.right - bottomMid.left
        val originalWidth = windowRect.width.toFloat()

        assertTrue("Bottom edge should pinch tighter than top", bottomWidth < topWidth)
        assertTrue("Center slice should be between bottom and top widths", bottomWidth < centerWidth && centerWidth < topWidth)
        assertTrue("Mid transition should shrink relative to full width", topWidth < originalWidth)
        assertTrue("Vertical order should remain preserved", topMid.y < bottomMid.y)

        // Verify left <= right across dense grid including targets left, center, and right of window.
        val targets = listOf(50f, windowRect.centerX, 2350f)
        for (tx in targets) {
            for (ti in -1..21) {
                val t = ti / 20f
                for (vi in -1..21) {
                    val v = vi / 20f
                    val slice = LiquidGlassMath.evaluateGenieCurve(t, v, windowRect, tx, targetY)
                    assertTrue(
                        "Expected left <= right for tx=$tx t=$t v=$v, got $slice",
                        slice.left <= slice.right
                    )
                }
            }
        }
    }

    @Test
    fun lightDirectionFromTilt_returnsUnitVector() {
        val pairs = listOf(0f to 1f, 1f to 0f, -0.7f to 0.3f, 0.5f to -0.5f)
        for ((tx, ty) in pairs) {
            val (lx, ly) = LiquidGlassMath.lightDirectionFromTilt(tx, ty)
            val len = hypot(lx.toDouble(), ly.toDouble()).toFloat()
            assertEquals(1f, len, eps)
            assertTrue(abs(lx) <= 1f + eps && abs(ly) <= 1f + eps)
        }
    }
}
