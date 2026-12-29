package com.droiddesktop.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopContextMenuBoundsTest {

    private val density = 2.75f
    private val screenW = 2400
    private val screenH = 1080
    private val bottomReservedPx = 120

    private fun sampleActions(count: Int = 4): List<ContextMenuAction> =
        (1..count).map { index ->
            ContextMenuAction(label = "Action $index", onClick = {})
        }

    @Test
    fun anchorAbove_centersHorizontallyAndClampsAboveBottomReserved() {
        val anchorX = 1200f
        val request = ContextMenuRequest(
            x = anchorX,
            y = screenH - 20f, // Inside bottom reserved area (taskbar)
            title = "Window",
            actions = sampleActions(4),
            anchorAbove = true
        )

        val bounds = computeContextMenuBounds(
            request = request,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = 0.80f
        )

        val centerX = (bounds.left + bounds.right) * 0.5f
        assertEquals(anchorX, centerX, 1.0f)
        assertTrue(
            "Expected bottom (${bounds.bottom}) <= safe taskbar top (${screenH - bottomReservedPx})",
            bounds.bottom <= screenH - bottomReservedPx
        )
        assertTrue("Expected top (${bounds.top}) >= 0", bounds.top >= 0)
    }

    @Test
    fun anchorAbove_aboveReservedArea_keepsBottomAtAnchorY() {
        val anchorY = 600f
        val request = ContextMenuRequest(
            x = 800f,
            y = anchorY,
            title = "App",
            actions = sampleActions(3),
            anchorAbove = true
        )

        val bounds = computeContextMenuBounds(
            request = request,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = 1.0f
        )

        assertEquals(anchorY.toInt(), bounds.bottom)
        assertTrue(bounds.bottom <= screenH - bottomReservedPx)
    }

    @Test
    fun leftAndRightEdgeClamping_keepsMenuInsideScreenBounds() {
        val scale = 0.80f
        val expectedMargin = (6f * density * scale).toInt()

        val leftAbove = computeContextMenuBounds(
            request = ContextMenuRequest(x = 0f, y = 700f, actions = sampleActions(3), anchorAbove = true),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = scale
        )
        val rightAbove = computeContextMenuBounds(
            request = ContextMenuRequest(x = screenW.toFloat(), y = 700f, actions = sampleActions(3), anchorAbove = true),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = scale
        )
        val leftStandard = computeContextMenuBounds(
            request = ContextMenuRequest(x = -40f, y = 200f, actions = sampleActions(3), anchorAbove = false),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = scale
        )
        val rightStandard = computeContextMenuBounds(
            request = ContextMenuRequest(x = screenW + 100f, y = 200f, actions = sampleActions(3), anchorAbove = false),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = scale
        )

        assertTrue("leftAbove.left (${leftAbove.left}) should be >= margin ($expectedMargin)", leftAbove.left >= expectedMargin)
        assertTrue("rightAbove.right (${rightAbove.right}) should be <= screenW - margin (${screenW - expectedMargin})", rightAbove.right <= screenW - expectedMargin)
        assertTrue("leftStandard.left (${leftStandard.left}) should be >= margin ($expectedMargin)", leftStandard.left >= expectedMargin)
        assertTrue("rightStandard.right (${rightStandard.right}) should be <= screenW - margin (${screenW - expectedMargin})", rightStandard.right <= screenW - expectedMargin)
    }

    @Test
    fun uiScale_scalesWidthAndHeightMonotonicallyAndClampsRange() {
        val request = ContextMenuRequest(
            x = 1200f,
            y = 500f,
            title = "Menu",
            actions = sampleActions(4),
            anchorAbove = false
        )

        val small = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 0.50f)
        val medium = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 0.80f)
        val large = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 1.25f)

        assertTrue("Expected width(0.50)=${small.width} < width(0.80)=${medium.width}", small.width < medium.width)
        assertTrue("Expected width(0.80)=${medium.width} < width(1.25)=${large.width}", medium.width < large.width)
        assertTrue("Expected height(0.50)=${small.height} < height(0.80)=${medium.height}", small.height < medium.height)
        assertTrue("Expected height(0.80)=${medium.height} < height(1.25)=${large.height}", medium.height < large.height)

        val clampedLow = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 0.10f)
        val clampedHigh = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 3.00f)
        assertEquals(small, clampedLow)
        assertEquals(large, clampedHigh)
    }

    @Test
    fun standardRightClickNearBottom_clampsStrictlyAboveBottomReserved() {
        val request = ContextMenuRequest(
            x = 1000f,
            y = screenH - 10f,
            title = "Desktop",
            actions = sampleActions(5),
            anchorAbove = false
        )

        val bounds = computeContextMenuBounds(
            request = request,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = 1.0f
        )

        assertTrue(
            "Expected bottom (${bounds.bottom}) < taskbar top (${screenH - bottomReservedPx})",
            bounds.bottom < screenH - bottomReservedPx
        )
        assertTrue("Expected top (${bounds.top}) >= 0", bounds.top >= 0)
    }
}
