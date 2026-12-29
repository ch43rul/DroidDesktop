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
        val maxCompensated = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 3.20f)

        assertTrue("Expected width(0.50)=${small.width} < width(0.80)=${medium.width}", small.width < medium.width)
        assertTrue("Expected width(0.80)=${medium.width} < width(1.25)=${large.width}", medium.width < large.width)
        assertTrue("Expected height(0.50)=${small.height} < height(0.80)=${medium.height}", small.height < medium.height)
        assertTrue("Expected height(0.80)=${medium.height} < height(1.25)=${large.height}", medium.height < large.height)

        val clampedLow = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 0.10f)
        val clampedHigh = computeContextMenuBounds(request, screenW, screenH, density, bottomReservedPx, uiScale = 5.00f)
        assertEquals(small, clampedLow)
        assertEquals(maxCompensated, clampedHigh)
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

    @Test
    fun asymmetricSideAndTopInsets_clampMenuStrictlyInsideSafeArea() {
        val leftInset = 96
        val rightInset = 144
        val topInset = 72
        val scale = 1.0f
        val margin = (6f * density * scale).toInt()

        val nearRight = computeContextMenuBounds(
            request = ContextMenuRequest(x = screenW - 10f, y = 20f, actions = sampleActions(4), anchorAbove = false),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = scale,
            leftInsetPx = leftInset,
            rightInsetPx = rightInset,
            topInsetPx = topInset
        )
        assertTrue("right=${nearRight.right} must clear right nav bar", nearRight.right <= screenW - rightInset - margin)
        assertTrue("top=${nearRight.top} must clear status bar/cutout", nearRight.top >= topInset + margin)

        val nearLeftAbove = computeContextMenuBounds(
            request = ContextMenuRequest(x = 0f, y = 40f, actions = sampleActions(4), anchorAbove = true),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density,
            bottomReservedPx = bottomReservedPx,
            uiScale = scale,
            leftInsetPx = leftInset,
            rightInsetPx = rightInset,
            topInsetPx = topInset
        )
        assertTrue("left=${nearLeftAbove.left} must clear left cutout", nearLeftAbove.left >= leftInset + margin)
        assertTrue("top=${nearLeftAbove.top} must clear top inset", nearLeftAbove.top >= topInset + margin)
    }

    @Test
    fun narrowAndShortHighScaleScreens_neverCrossExcludedEdges() {
        val narrowHighScale = computeContextMenuBounds(
            request = ContextMenuRequest(x = 400f, y = 100f, title = "Win", actions = sampleActions(4), anchorAbove = false),
            screenWidthPx = 480,
            screenHeightPx = 480,
            density = 3.0f,
            bottomReservedPx = 144,
            uiScale = 1.25f,
            leftInsetPx = 96,
            rightInsetPx = 144,
            topInsetPx = 72
        )
        assertTrue("left=${narrowHighScale.left} < 96", narrowHighScale.left >= 96)
        assertTrue("right=${narrowHighScale.right} > 336", narrowHighScale.right <= 480 - 144)
        assertTrue("top=${narrowHighScale.top} < 72", narrowHighScale.top >= 72)
        assertTrue("bottom=${narrowHighScale.bottom} > 336", narrowHighScale.bottom <= 480 - 144)

        val tinyWidth = computeContextMenuBounds(
            request = ContextMenuRequest(x = 300f, y = 100f, title = "Win", actions = sampleActions(4), anchorAbove = false),
            screenWidthPx = 320,
            screenHeightPx = 640,
            density = 3.0f,
            bottomReservedPx = 144,
            uiScale = 1.0f,
            leftInsetPx = 96,
            rightInsetPx = 144,
            topInsetPx = 72
        )
        assertTrue("left=${tinyWidth.left} < 96", tinyWidth.left >= 96)
        assertTrue("right=${tinyWidth.right} > 176", tinyWidth.right <= 320 - 144)
        assertTrue("width must remain positive", tinyWidth.width >= 1)

        val symmetricTight = computeContextMenuBounds(
            request = ContextMenuRequest(x = 240f, y = 100f, title = "Win", actions = sampleActions(4), anchorAbove = false),
            screenWidthPx = 480,
            screenHeightPx = 720,
            density = 3.0f,
            bottomReservedPx = 180,
            uiScale = 1.25f,
            leftInsetPx = 200,
            rightInsetPx = 200,
            topInsetPx = 72
        )
        assertTrue("right=${symmetricTight.right} > 280", symmetricTight.right <= 480 - 200)
        assertTrue("bottom=${symmetricTight.bottom} > 540", symmetricTight.bottom <= 720 - 180)
    }
}
