package com.droiddesktop.launcher.ui

import kotlin.math.roundToInt

/**
 * Grid-aligned desktop shortcut position emitted by [DesktopIconGridLayout].
 */
data class PlacedDesktopIcon(
    val key: String,
    val x: Float,
    val y: Float,
    val col: Int,
    val row: Int
)

/**
 * Pure-Kotlin collision-free desktop icon grid solver.
 *
 * Zero Android imports keep all placement and orientation-reflow math 100% JVM unit-testable.
 * Saved coordinates strictly inside the current orientation's grid bounds snap to their nearest
 * cell first; any remaining or colliding icons flow deterministically in column-major order so
 * zero icons ever overlap across Portrait and Landscape rotations.
 */
object DesktopIconGridLayout {
    fun computeLayout(
        keys: List<String>,
        savedPositions: Map<String, Pair<Float, Float>>,
        displayWidthPx: Int,
        displayHeightPx: Int,
        leftMarginPx: Float,
        rightMarginPx: Float,
        topMarginPx: Float,
        bottomReservedPx: Float,
        cellWidthPx: Float,
        cellHeightPx: Float
    ): List<PlacedDesktopIcon> {
        if (keys.isEmpty() || cellWidthPx <= 0f || cellHeightPx <= 0f) {
            return emptyList()
        }

        val cols = ((displayWidthPx - leftMarginPx - rightMarginPx) / cellWidthPx)
            .toInt()
            .coerceAtLeast(1)
        val rows = ((displayHeightPx - topMarginPx - bottomReservedPx) / cellHeightPx)
            .toInt()
            .coerceAtLeast(1)
        val maxItems = cols * rows
        val cappedKeys = keys.take(maxItems)

        val maxSavedX = leftMarginPx + cols * cellWidthPx - cellWidthPx * 0.25f
        val maxSavedY = topMarginPx + rows * cellHeightPx - cellHeightPx * 0.25f

        val occupied = HashSet<Pair<Int, Int>>(cappedKeys.size)
        val placed = arrayOfNulls<PlacedDesktopIcon>(cappedKeys.size)
        val unplacedIndices = ArrayList<Int>()

        // Pass 1: snap icons with valid in-bounds saved coordinates to unique grid cells.
        for (index in cappedKeys.indices) {
            val key = cappedKeys[index]
            val saved = savedPositions[key]
            if (saved != null) {
                val (sx, sy) = saved
                if (sx.isFinite() && sy.isFinite() &&
                    sx in leftMarginPx..maxSavedX &&
                    sy in topMarginPx..maxSavedY
                ) {
                    val col = ((sx - leftMarginPx) / cellWidthPx).roundToInt().coerceIn(0, cols - 1)
                    val row = ((sy - topMarginPx) / cellHeightPx).roundToInt().coerceIn(0, rows - 1)
                    if (occupied.add(col to row)) {
                        placed[index] = PlacedDesktopIcon(
                            key = key,
                            x = leftMarginPx + col * cellWidthPx,
                            y = topMarginPx + row * cellHeightPx,
                            col = col,
                            row = row
                        )
                        continue
                    }
                }
            }
            unplacedIndices.add(index)
        }

        // Pass 2: assign remaining icons in column-major order (col outer, row inner).
        var nextCol = 0
        var nextRow = 0
        for (index in unplacedIndices) {
            while (nextCol < cols && !occupied.add(nextCol to nextRow)) {
                nextRow++
                if (nextRow >= rows) {
                    nextRow = 0
                    nextCol++
                }
            }
            if (nextCol >= cols) break
            placed[index] = PlacedDesktopIcon(
                key = cappedKeys[index],
                x = leftMarginPx + nextCol * cellWidthPx,
                y = topMarginPx + nextRow * cellHeightPx,
                col = nextCol,
                row = nextRow
            )
            nextRow++
            if (nextRow >= rows) {
                nextRow = 0
                nextCol++
            }
        }

        return placed.filterNotNull()
    }
}
