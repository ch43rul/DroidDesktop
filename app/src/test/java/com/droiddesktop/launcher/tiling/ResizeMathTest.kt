package com.droiddesktop.launcher.tiling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResizeMathTest {

    private val safeArea = PixelRect(left = 96, top = 48, right = 2256, bottom = 980)

    @Test
    fun hitTestResizeEdge_detectsCornersEdgesAndExclusions() {
        val bounds = PixelRect(200, 150, 800, 650)
        val closeBtn = PixelRect(750, 150, 800, 200)

        assertEquals(ResizeEdge.TOP_LEFT, ResizeMath.hitTestResizeEdge(205f, 155f, bounds, 12, 28))
        assertEquals(ResizeEdge.TOP_RIGHT, ResizeMath.hitTestResizeEdge(795f, 155f, bounds, 12, 28))
        assertEquals(ResizeEdge.BOTTOM_LEFT, ResizeMath.hitTestResizeEdge(205f, 645f, bounds, 12, 28))
        assertEquals(ResizeEdge.BOTTOM_RIGHT, ResizeMath.hitTestResizeEdge(795f, 645f, bounds, 12, 28))

        assertEquals(ResizeEdge.LEFT, ResizeMath.hitTestResizeEdge(204f, 400f, bounds, 12, 28))
        assertEquals(ResizeEdge.RIGHT, ResizeMath.hitTestResizeEdge(796f, 400f, bounds, 12, 28))
        assertEquals(ResizeEdge.TOP, ResizeMath.hitTestResizeEdge(500f, 155f, bounds, 12, 28))
        assertEquals(ResizeEdge.BOTTOM, ResizeMath.hitTestResizeEdge(500f, 645f, bounds, 12, 28))

        assertEquals(ResizeEdge.NONE, ResizeMath.hitTestResizeEdge(500f, 400f, bounds, 12, 28))
        assertEquals(ResizeEdge.NONE, ResizeMath.hitTestResizeEdge(100f, 100f, bounds, 12, 28))
        assertEquals(
            ResizeEdge.NONE,
            ResizeMath.hitTestResizeEdge(790f, 160f, bounds, 12, 28, excludeRects = listOf(closeBtn))
        )
    }

    @Test
    fun applyResizeDelta_enforcesMinWidthWithoutOppositeEdgeCreep() {
        val initial = PixelRect(400, 200, 1000, 700)
        // Drag LEFT edge way past minWidth (500px): right edge must remain anchored at 1000.
        val shrunkLeft = ResizeMath.applyResizeDelta(
            initialBounds = initial,
            edge = ResizeEdge.LEFT,
            dx = 900,
            dy = 0,
            safeArea = safeArea,
            minWidth = 500,
            minHeight = 300
        )
        assertEquals(1000, shrunkLeft.right)
        assertEquals(500, shrunkLeft.left)
        assertEquals(500, shrunkLeft.width)

        // Drag TOP edge way past minHeight (300px): bottom edge must remain anchored at 700.
        val shrunkTop = ResizeMath.applyResizeDelta(
            initialBounds = initial,
            edge = ResizeEdge.TOP,
            dx = 0,
            dy = 600,
            safeArea = safeArea,
            minWidth = 500,
            minHeight = 300
        )
        assertEquals(700, shrunkTop.bottom)
        assertEquals(400, shrunkTop.top)
        assertEquals(300, shrunkTop.height)
    }

    @Test
    fun applyResizeDelta_clampsToFourEdgeSafeAreaAndTranslatesWhenEdgeNone() {
        val initial = PixelRect(2000, 800, 2240, 960)
        val expanded = ResizeMath.applyResizeDelta(
            initialBounds = initial,
            edge = ResizeEdge.BOTTOM_RIGHT,
            dx = 400,
            dy = 400,
            safeArea = safeArea,
            minWidth = 200,
            minHeight = 140
        )
        assertEquals(safeArea.right, expanded.right)
        assertEquals(safeArea.bottom, expanded.bottom)
        assertEquals(2000, expanded.left)
        assertEquals(800, expanded.top)

        val movedLeft = ResizeMath.applyResizeDelta(
            initialBounds = PixelRect(120, 80, 420, 380),
            edge = ResizeEdge.NONE,
            dx = -300,
            dy = -300,
            safeArea = safeArea,
            minWidth = 200,
            minHeight = 140
        )
        assertEquals(safeArea.left, movedLeft.left)
        assertEquals(safeArea.top, movedLeft.top)
        assertTrue(movedLeft.width == 300 && movedLeft.height == 300)
    }
}
