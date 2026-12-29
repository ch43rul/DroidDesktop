package com.droiddesktop.launcher.ime

import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.SystemSafeInsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardBoundsMathTest {

    // Infinix NOTE 30 Pro landscape: 2400x1080, cutout left 96, 3-button nav bar right 144.
    private val note30Insets = SystemSafeInsets(left = 96, top = 0, right = 144, bottom = 0)

    @Test
    fun computeDefaultBounds_wideKeyboardNeverOverflowsRightNavBarOrLeftCutout() {
        val bounds = KeyboardBoundsMath.computeDefaultBounds(
            screenW = 2400,
            screenH = 1080,
            insets = note30Insets,
            scale = KeyboardScale.WIDE,
            density = 2.75f,
            taskbarClearancePx = 132
        )
        assertTrue("Expected left >= 96, got ${bounds.left}", bounds.left >= 96)
        assertTrue("Expected right <= 2256, got ${bounds.right}", bounds.right <= 2256)
        assertTrue("Expected top >= 0, got ${bounds.top}", bounds.top >= 0)
        assertTrue("Expected bottom <= 1080, got ${bounds.bottom}", bounds.bottom <= 1080)
    }

    @Test
    fun computeDefaultBounds_appliesCustomSizeRatiosWithinSafeArea() {
        val bounds = KeyboardBoundsMath.computeDefaultBounds(
            screenW = 2400,
            screenH = 1080,
            insets = note30Insets,
            scale = KeyboardScale.STANDARD,
            density = 2.75f,
            taskbarClearancePx = 132,
            customWidthRatio = 0.60f,
            customHeightRatio = 0.50f
        )
        val safeW = 2400 - 96 - 144 // 2160
        assertEquals((safeW * 0.60f).toInt(), bounds.width)
        assertEquals((1080 * 0.50f).toInt(), bounds.height)
        assertTrue(bounds.left >= 96 && bounds.right <= 2256)
    }

    @Test
    fun clampBounds_clampsAfterRotationAndInvalidCustomPosition() {
        // Landscape bounds moved onto portrait 1080x2400 with bottom nav 144 and top status 96.
        val portraitInsets = SystemSafeInsets(left = 0, top = 96, right = 0, bottom = 144)
        val clamped = KeyboardBoundsMath.clampBounds(
            rect = PixelRect(left = 900, top = 1900, right = 2500, bottom = 2600),
            screenW = 1080,
            screenH = 2400,
            insets = portraitInsets,
            scale = KeyboardScale.WIDE,
            density = 2.75f
        )
        assertTrue(clamped.left >= 0 && clamped.right <= 1080)
        assertTrue(clamped.top >= 96 && clamped.bottom <= 2256)
        assertTrue(clamped.width <= 1080)
    }
}
