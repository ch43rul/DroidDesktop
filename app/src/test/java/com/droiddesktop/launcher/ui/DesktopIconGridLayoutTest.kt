package com.droiddesktop.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopIconGridLayoutTest {

    private val density = 2.75f
    private val leftMargin = 10f * density
    private val rightMargin = 10f * density
    private val topMargin = 82f * density
    private val bottomReserved = 48f * density
    private val cellW = 56f * density
    private val cellH = 64f * density

    @Test
    fun portrait1080x2400_placesIconsWithoutOverlap() {
        val keys = (1..24).map { "app.$it" }
        val result = DesktopIconGridLayout.computeLayout(
            keys = keys,
            savedPositions = emptyMap(),
            displayWidthPx = 1080,
            displayHeightPx = 2400,
            leftMarginPx = leftMargin,
            rightMarginPx = rightMargin,
            topMarginPx = topMargin,
            bottomReservedPx = bottomReserved,
            cellWidthPx = cellW,
            cellHeightPx = cellH
        )

        val cols = ((1080 - leftMargin - rightMargin) / cellW).toInt().coerceAtLeast(1)
        val rows = ((2400 - topMargin - bottomReserved) / cellH).toInt().coerceAtLeast(1)
        assertEquals(minOf(keys.size, cols * rows), result.size)
        assertNoOverlapAndInBounds(result, 1080, 2400)
    }

    @Test
    fun landscape2400x1080_placesIconsWithoutOverlap() {
        val keys = (1..24).map { "app.$it" }
        val result = DesktopIconGridLayout.computeLayout(
            keys = keys,
            savedPositions = emptyMap(),
            displayWidthPx = 2400,
            displayHeightPx = 1080,
            leftMarginPx = leftMargin,
            rightMarginPx = rightMargin,
            topMarginPx = topMargin,
            bottomReservedPx = bottomReserved,
            cellWidthPx = cellW,
            cellHeightPx = cellH
        )

        val cols = ((2400 - leftMargin - rightMargin) / cellW).toInt().coerceAtLeast(1)
        val rows = ((1080 - topMargin - bottomReserved) / cellH).toInt().coerceAtLeast(1)
        assertEquals(minOf(keys.size, cols * rows), result.size)
        assertNoOverlapAndInBounds(result, 2400, 1080)
        // Column-major placement fills row 0..rows-1 in col 0 before advancing to col 1.
        assertEquals(0, result[0].col)
        assertEquals(0, result[0].row)
        if (rows > 1) {
            assertEquals(0, result[1].col)
            assertEquals(1, result[1].row)
        }
        assertEquals(1, result[rows].col)
        assertEquals(0, result[rows].row)
    }

    @Test
    fun smallLandscape1600x720_capsToGridAndAvoidsOverlap() {
        val keys = (1..24).map { "app.$it" }
        val result = DesktopIconGridLayout.computeLayout(
            keys = keys,
            savedPositions = emptyMap(),
            displayWidthPx = 1600,
            displayHeightPx = 720,
            leftMarginPx = leftMargin,
            rightMarginPx = rightMargin,
            topMarginPx = topMargin,
            bottomReservedPx = bottomReserved,
            cellWidthPx = cellW,
            cellHeightPx = cellH
        )

        val cols = ((1600 - leftMargin - rightMargin) / cellW).toInt().coerceAtLeast(1)
        val rows = ((720 - topMargin - bottomReserved) / cellH).toInt().coerceAtLeast(1)
        assertEquals(minOf(24, cols * rows), result.size)
        assertNoOverlapAndInBounds(result, 1600, 720)
    }

    @Test
    fun stalePortraitSavedCoordinates_rotatedToLandscape_reflowWithoutOverlap() {
        val keys = (1..16).map { "app.$it" }
        val stalePortraitPositions = mapOf(
            // Deep portrait Y positions far outside landscape 1080px height
            "app.1" to (leftMargin + 4f to 1350f),
            "app.2" to (leftMargin + 8f to 1600f),
            "app.3" to (leftMargin + 12f to 1900f),
            "app.4" to (leftMargin + 16f to 2150f),
            // Two icons saved onto the exact same in-bounds cell
            "app.5" to (leftMargin + cellW * 2f to topMargin + cellH * 1f),
            "app.6" to (leftMargin + cellW * 2f + 3f to topMargin + cellH * 1f + 2f),
            // Invalid / negative / NaN coordinates
            "app.7" to (-50f to topMargin + 10f),
            "app.8" to (Float.NaN to Float.POSITIVE_INFINITY)
        )

        val result = DesktopIconGridLayout.computeLayout(
            keys = keys,
            savedPositions = stalePortraitPositions,
            displayWidthPx = 2400,
            displayHeightPx = 1080,
            leftMarginPx = leftMargin,
            rightMarginPx = rightMargin,
            topMarginPx = topMargin,
            bottomReservedPx = bottomReserved,
            cellWidthPx = cellW,
            cellHeightPx = cellH
        )

        assertEquals(keys.size, result.size)
        assertNoOverlapAndInBounds(result, 2400, 1080)

        // Valid saved position for app.5 snaps cleanly to (col=2, row=1).
        val app5 = result.first { it.key == "app.5" }
        assertEquals(2, app5.col)
        assertEquals(1, app5.row)

        // Colliding app.6 must be pushed to a distinct cell.
        val app6 = result.first { it.key == "app.6" }
        assertTrue(app6.col != app5.col || app6.row != app5.row)
    }

    private fun assertNoOverlapAndInBounds(
        placed: List<PlacedDesktopIcon>,
        displayWidthPx: Int,
        displayHeightPx: Int
    ) {
        val seenCells = HashSet<Pair<Int, Int>>()
        for (icon in placed) {
            assertTrue(
                "Duplicate grid cell (${icon.col}, ${icon.row}) for ${icon.key}",
                seenCells.add(icon.col to icon.row)
            )
            assertTrue("x below left margin for ${icon.key}", icon.x >= leftMargin - 0.01f)
            assertTrue("y below top margin for ${icon.key}", icon.y >= topMargin - 0.01f)
            assertTrue(
                "right edge exceeds display width for ${icon.key}",
                icon.x + cellW <= displayWidthPx - rightMargin + 0.01f
            )
            assertTrue(
                "bottom edge intrudes reserved bottom for ${icon.key}",
                icon.y + cellH <= displayHeightPx - bottomReserved + 0.01f
            )
        }

        for (i in placed.indices) {
            val a = placed[i]
            for (j in i + 1 until placed.size) {
                val b = placed[j]
                val overlapX = a.x < b.x + cellW - 0.01f && a.x + cellW > b.x + 0.01f
                val overlapY = a.y < b.y + cellH - 0.01f && a.y + cellH > b.y + 0.01f
                assertTrue(
                    "Icons ${a.key} and ${b.key} overlap at (${a.x}, ${a.y}) vs (${b.x}, ${b.y})",
                    !(overlapX && overlapY)
                )
            }
        }
    }
}
