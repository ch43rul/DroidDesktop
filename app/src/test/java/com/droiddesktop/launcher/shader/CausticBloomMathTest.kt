package com.droiddesktop.launcher.shader

import com.droiddesktop.launcher.tiling.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CausticBloomMathTest {

    @Test
    fun duration_isUnder90ms() {
        assertTrue(CausticBloomMath.CAUSTIC_BLOOM_DURATION_MS < 90L)
        assertEquals(80_000_000L, CausticBloomMath.CAUSTIC_BLOOM_DURATION_NANOS)
        assertEquals(CausticBloomMath.CAUSTIC_BLOOM_DURATION_MS, GenieEffectOverlay.GENIE_DURATION_MS)
    }

    @Test
    fun evaluate_handlesOpenMinimizeAndCompletionZeroAlpha() {
        val rect = PixelRect(200, 100, 1200, 700)

        val openStart = CausticBloomMath.evaluate(0f, rect, 700f, 1020f, isOpening = true, density = 2.75f)
        val openEnd = CausticBloomMath.evaluate(1f, rect, 700f, 1020f, isOpening = true, density = 2.75f)
        assertTrue((openStart.rectRight - openStart.rectLeft) < rect.width)
        assertEquals(rect.width.toFloat(), openEnd.rectRight - openEnd.rectLeft, 0.5f)
        assertEquals(0f, openEnd.rimAlpha, 1e-4f)
        assertEquals(0f, openEnd.fillAlpha, 1e-4f)
        assertEquals(0f, openEnd.anchorAlpha, 1e-4f)

        val minStart = CausticBloomMath.evaluate(0f, rect, 700f, 1020f, isOpening = false, density = 2.75f)
        val minEnd = CausticBloomMath.evaluate(1f, rect, 700f, 1020f, isOpening = false, density = 2.75f)
        assertEquals(rect.width.toFloat(), minStart.rectRight - minStart.rectLeft, 0.5f)
        assertTrue((minEnd.rectRight - minEnd.rectLeft) < rect.width)
        assertEquals(0f, minEnd.rimAlpha, 1e-4f)

        val mid = CausticBloomMath.evaluate(0.5f, rect, 700f, 1020f, isOpening = true, density = 2.75f)
        assertTrue(mid.rimAlpha > 0f && mid.fillAlpha > 0f && mid.anchorRadiusPx > 0f)
    }
}
