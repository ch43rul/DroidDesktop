package com.droiddesktop.launcher.tiling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowOcclusionSolverTest {

    private fun slot(id: String, taskId: Int, l: Int, t: Int, r: Int, b: Int, tbH: Int = 40): TileSlot =
        TileSlot(
            windowId = id,
            taskId = taskId,
            titlebarRect = PixelRect(l, t, r, t + tbH),
            appContentRect = PixelRect(l, t + tbH, r, b),
            fullSlotRect = PixelRect(l, t, r, b)
        )

    @Test
    fun sortBackToFront_focusedWindowAlwaysTopmost() {
        val w1 = ManagedWindow("w1", 10, "a", "", "A", lastFocusedMs = 100L)
        val w2 = ManagedWindow("w2", 20, "b", "", "B", lastFocusedMs = 200L)
        val w3 = ManagedWindow("w3", 30, "c", "", "C", lastFocusedMs = 300L)
        val s1 = slot("w1", 10, 0, 0, 500, 400)
        val s2 = slot("w2", 20, 100, 0, 600, 400)
        val s3 = slot("w3", 30, 200, 0, 700, 400)

        // Platform order front-to-back: [20, 10, 30]; focused override: w1.
        val ordered = WindowOcclusionSolver.sortBackToFront(
            slots = listOf(s1, s2, s3),
            windowsById = mapOf("w1" to w1, "w2" to w2, "w3" to w3),
            focusedWindowId = "w1",
            platformOrderTaskIds = listOf(20, 10, 30)
        )
        assertEquals(listOf("w3", "w2", "w1"), ordered.map { it.windowId })
    }

    @Test
    fun subtractHigherRects_handlesFullPartialAndCenterSplit() {
        val bar = PixelRect(100, 100, 500, 140)

        // Full occlusion.
        assertTrue(WindowOcclusionSolver.subtractHigherRects(bar, listOf(PixelRect(0, 0, 600, 400))).isEmpty())

        // Center split leaves left and right strips.
        val split = WindowOcclusionSolver.subtractHigherRects(bar, listOf(PixelRect(250, 80, 350, 300)))
        assertEquals(2, split.size)
        assertTrue(PixelRect(100, 100, 250, 140) in split)
        assertTrue(PixelRect(350, 100, 500, 140) in split)

        // Partial right overlap leaves left strip.
        val partial = WindowOcclusionSolver.subtractHigherRects(bar, listOf(PixelRect(300, 90, 700, 400)))
        assertEquals(listOf(PixelRect(100, 100, 300, 140)), partial)
    }

    @Test
    fun computeClippedTitlebars_higherFocusedWindowOccludesLowerBars() {
        // Simulates screenshot: lower File Manager & Recorder behind higher focused Drive.
        val fileManager = slot("fm", 1, 100, 100, 900, 700)
        val recorder = slot("rec", 2, 700, 100, 1500, 700)
        val driveFocused = slot("drive", 3, 250, 80, 1300, 820)

        val clipped = WindowOcclusionSolver.computeClippedTitlebars(listOf(fileManager, recorder, driveFocused))
        val fmClip = clipped[0]
        val recClip = clipped[1]
        val driveClip = clipped[2]

        assertFalse(fmClip.isFullyOccluded)
        assertEquals(listOf(PixelRect(100, 100, 250, 140)), fmClip.visibleRects)
        assertEquals(listOf(PixelRect(1300, 100, 1500, 140)), recClip.visibleRects)
        assertEquals(listOf(driveFocused.titlebarRect), driveClip.visibleRects)
        assertTrue(driveClip.occluderRects.isEmpty())
    }
}
