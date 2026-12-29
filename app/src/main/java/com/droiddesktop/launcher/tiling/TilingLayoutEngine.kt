package com.droiddesktop.launcher.tiling

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin deterministic layout solver for DroidDesktop.
 *
 * Zero Android framework imports keep all tiling math 100% JVM unit-testable.
 * Every computed [TileSlot] reserves [LayoutConstraints.titlebarHeightPx] strictly
 * above [TileSlot.appContentRect] and fits strictly inside [computeUsableArea].
 */
object TilingLayoutEngine {

    const val MAX_VISIBLE_TILES: Int = 6
    const val MIN_TILE_WIDTH_DP: Float = 240f
    const val MIN_TILE_HEIGHT_DP: Float = 180f

    const val DEFAULT_MIN_FREEFORM_WIDTH = 240
    const val DEFAULT_MIN_FREEFORM_HEIGHT = 180

    /**
     * Computes the safe desktop viewport excluding the status bar inset,
     * left/right navigation bar and display cutout insets, the reserved bottom
     * region for the floating taskbar (or bottom inset, whichever is larger),
     * and outer gaps.
     */
    fun computeUsableArea(constraints: LayoutConstraints): PixelRect {
        val displayW = constraints.displayWidth.coerceAtLeast(0)
        val displayH = constraints.displayHeight.coerceAtLeast(0)
        val gap = constraints.gapPx.coerceAtLeast(0)
        val sidePadding = constraints.sidePaddingPx.coerceAtLeast(0)
        val statusBar = constraints.statusBarInsetPx.coerceAtLeast(0)
        val leftInset = constraints.leftInsetPx.coerceAtLeast(0)
        val rightInset = constraints.rightInsetPx.coerceAtLeast(0)
        val bottomInset = constraints.bottomInsetPx.coerceAtLeast(0)
        val taskbarBottom = max(bottomInset, constraints.taskbarReservedBottomPx.coerceAtLeast(0))

        val left = (leftInset + sidePadding).coerceAtMost(displayW)
        val right = (displayW - rightInset - sidePadding).coerceAtLeast(left)
        val top = (statusBar + gap).coerceAtMost(displayH)
        val bottom = (displayH - taskbarBottom - gap).coerceAtLeast(top)

        return PixelRect(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Solves exact screen rectangles for up to [MAX_VISIBLE_TILES] visible windows.
     *
     * If any visible window has [ManagedWindow.isMaximized] set, a single slot
     * occupying the entire usable area is returned for that window.
     */
    fun computeSlots(
        visibleWindows: List<ManagedWindow>,
        layoutMode: TilingLayoutMode,
        constraints: LayoutConstraints
    ): List<TileSlot> {
        val candidates = visibleWindows
            .filterNot { it.isMinimized }
            .take(MAX_VISIBLE_TILES)
        if (candidates.isEmpty()) return emptyList()

        val usableArea = computeUsableArea(constraints)
        val titlebarH = constraints.titlebarHeightPx.coerceAtLeast(0)

        // Single maximized window takes the entire safe desktop area.
        val maximized = candidates
            .filter { it.isMaximized }
            .maxByOrNull { it.lastFocusedMs }
        if (maximized != null) {
            return listOf(makeSlot(maximized, usableArea, titlebarH))
        }

        val isLandscape = constraints.displayWidth >= constraints.displayHeight
        val gap = constraints.gapPx.coerceAtLeast(0)
        val minTileW = constraints.minTileWidthPx.coerceAtLeast(1)
        val minTileH = constraints.minTileHeightPx.coerceAtLeast(1)

        val rects = when (layoutMode) {
            TilingLayoutMode.ADAPTIVE_MASTER_STACK ->
                solveAdaptiveMasterStack(candidates.size, usableArea, isLandscape, gap, minTileW)

            TilingLayoutMode.EQUAL_COLUMNS ->
                solveEqualColumns(candidates.size, usableArea, isLandscape, gap, minTileW)

            TilingLayoutMode.FREEFORM ->
                candidates.mapIndexed { index, window ->
                    val raw = window.freeformBounds
                        ?: defaultFreeformBounds(index, candidates.size, constraints)
                    clampToUsableArea(raw, usableArea, minWidth = minTileW, minHeight = minTileH)
                }
        }

        return candidates.mapIndexed { index, window ->
            makeSlot(window, rects[index], titlebarH)
        }
    }

    /**
     * Plans adding or focusing [newWindow] under the strict [MAX_VISIBLE_TILES] cap.
     *
     * - If [newWindow] is already present in [currentVisible], refreshes its metadata
     *   and focus timestamp in place with `evictedWindow = null`.
     * - If [currentVisible] already holds [MAX_VISIBLE_TILES] windows, evicts the
     *   oldest window (lowest [ManagedWindow.lastFocusedMs]) so `newVisible.size == 6`.
     */
    fun planOpenWindow(
        currentVisible: List<ManagedWindow>,
        newWindow: ManagedWindow
    ): OpenWindowPlan {
        val existingIdx = currentVisible.indexOfFirst { existing ->
            existing.id == newWindow.id ||
                (newWindow.taskId >= 0 && existing.taskId == newWindow.taskId)
        }

        if (existingIdx >= 0) {
            val existing = currentVisible[existingIdx]
            val merged = existing.copy(
                taskId = if (newWindow.taskId >= 0) newWindow.taskId else existing.taskId,
                className = newWindow.className.ifBlank { existing.className },
                label = newWindow.label.ifBlank { existing.label },
                isMinimized = false,
                isMaximized = existing.isMaximized || newWindow.isMaximized,
                lastFocusedMs = max(existing.lastFocusedMs, newWindow.lastFocusedMs),
                freeformBounds = newWindow.freeformBounds ?: existing.freeformBounds,
                taskbarIconCenter = newWindow.taskbarIconCenter ?: existing.taskbarIconCenter
            )
            val updated = currentVisible.toMutableList()
            updated[existingIdx] = merged
            return OpenWindowPlan(newVisible = updated, evictedWindow = null)
        }

        val normalized = newWindow.copy(isMinimized = false)
        if (currentVisible.size < MAX_VISIBLE_TILES) {
            return OpenWindowPlan(
                newVisible = currentVisible + normalized,
                evictedWindow = null
            )
        }

        val evicted = currentVisible.minByOrNull { it.lastFocusedMs }
        val retained = if (evicted != null) {
            val withoutEvicted = currentVisible.filterNot { it.id == evicted.id }
            if (withoutEvicted.size >= MAX_VISIBLE_TILES) {
                val keepIds = withoutEvicted
                    .sortedByDescending { it.lastFocusedMs }
                    .take(MAX_VISIBLE_TILES - 1)
                    .map { it.id }
                    .toSet()
                withoutEvicted.filter { it.id in keepIds }
            } else {
                withoutEvicted
            }
        } else {
            currentVisible.takeLast(MAX_VISIBLE_TILES - 1)
        }

        return OpenWindowPlan(
            newVisible = retained + normalized,
            evictedWindow = evicted
        )
    }

    /**
     * Computes a clean cascaded freeform window rectangle centered inside [usableArea].
     */
    fun defaultFreeformBounds(
        index: Int,
        totalCount: Int,
        constraints: LayoutConstraints
    ): PixelRect {
        val usableArea = computeUsableArea(constraints)
        if (usableArea.isEmpty()) return usableArea

        val isLandscape = constraints.displayWidth >= constraints.displayHeight
        val widthRatio = if (isLandscape) 0.56f else 0.86f
        val heightRatio = if (isLandscape) 0.74f else 0.46f

        val minW = constraints.minTileWidthPx.coerceAtLeast(1)
        val minH = constraints.minTileHeightPx.coerceAtLeast(1)
        val windowW = (usableArea.width * widthRatio).roundToInt()
            .coerceIn(min(minW, usableArea.width), usableArea.width)
        val windowH = (usableArea.height * heightRatio).roundToInt()
            .coerceIn(min(minH, usableArea.height), usableArea.height)

        val baseStep = max(56, constraints.titlebarHeightPx).coerceAtMost(96)
        val maxOffsetX = ((usableArea.width - windowW) / 2).coerceAtLeast(0)
        val maxOffsetY = ((usableArea.height - windowH) / 2).coerceAtLeast(0)
        val centerOffset = index - (totalCount.coerceAtLeast(1) - 1) * 0.5f

        val rawDx = (centerOffset * baseStep).roundToInt().coerceIn(-maxOffsetX, maxOffsetX)
        val rawDy = (centerOffset * baseStep).roundToInt().coerceIn(-maxOffsetY, maxOffsetY)

        val left = usableArea.left + (usableArea.width - windowW) / 2 + rawDx
        val top = usableArea.top + (usableArea.height - windowH) / 2 + rawDy

        return clampToUsableArea(
            PixelRect(left, top, left + windowW, top + windowH),
            usableArea,
            minWidth = minW,
            minHeight = minH
        )
    }

    /**
     * Clamps [rect] strictly inside [usableArea] while preserving usable dimensions
     * whenever [usableArea] is large enough.
     */
    fun clampToUsableArea(
        rect: PixelRect,
        usableArea: PixelRect,
        minWidth: Int = DEFAULT_MIN_FREEFORM_WIDTH,
        minHeight: Int = DEFAULT_MIN_FREEFORM_HEIGHT
    ): PixelRect {
        if (usableArea.isEmpty()) return usableArea

        val effectiveMinW = min(minWidth.coerceAtLeast(0), usableArea.width)
        val effectiveMinH = min(minHeight.coerceAtLeast(0), usableArea.height)

        val clampedW = rect.width.coerceIn(effectiveMinW, usableArea.width)
        val clampedH = rect.height.coerceIn(effectiveMinH, usableArea.height)

        val maxLeft = usableArea.right - clampedW
        val maxTop = usableArea.bottom - clampedH

        val left = rect.left.coerceIn(usableArea.left, maxLeft)
        val top = rect.top.coerceIn(usableArea.top, maxTop)

        return PixelRect(left = left, top = top, right = left + clampedW, bottom = top + clampedH)
    }

    private fun makeSlot(
        window: ManagedWindow,
        slotRect: PixelRect,
        titlebarHeightPx: Int
    ): TileSlot {
        val tbHeight = titlebarHeightPx.coerceIn(0, slotRect.height)
        val titlebarRect = PixelRect(
            left = slotRect.left,
            top = slotRect.top,
            right = slotRect.right,
            bottom = slotRect.top + tbHeight
        )
        val appContentRect = PixelRect(
            left = slotRect.left,
            top = titlebarRect.bottom,
            right = slotRect.right,
            bottom = slotRect.bottom
        )
        return TileSlot(
            windowId = window.id,
            taskId = window.taskId,
            titlebarRect = titlebarRect,
            appContentRect = appContentRect,
            fullSlotRect = slotRect
        )
    }

    private fun solveAdaptiveMasterStack(
        count: Int,
        area: PixelRect,
        isLandscape: Boolean,
        gap: Int,
        minTileWidthPx: Int
    ): List<PixelRect> {
        if (count >= 2) {
            val maxCols = maxColumnsFor(area.width, gap, minTileWidthPx)
            val requiredCols = when (count) {
                2 -> if (isLandscape) 2 else 1
                3, 4 -> 2
                else -> if (isLandscape) 3 else 2
            }
            if (maxCols < requiredCols) {
                return solveBalancedRows(count, area, gap, minTileWidthPx)
            }
        }
        return when (count) {
            1 -> listOf(area)

            2 -> if (isLandscape) {
                splitGrid(area, listOf(2), gap)
            } else {
                splitGrid(area, listOf(1, 1), gap)
            }

            3 -> if (isLandscape) {
                // Master left 50% full height + 2 stacked right.
                val cols = splitRange(area.left, area.right, 2, gap)
                val rightRows = splitRange(area.top, area.bottom, 2, gap)
                listOf(
                    PixelRect(cols[0].first, area.top, cols[0].second, area.bottom),
                    PixelRect(cols[1].first, rightRows[0].first, cols[1].second, rightRows[0].second),
                    PixelRect(cols[1].first, rightRows[1].first, cols[1].second, rightRows[1].second)
                )
            } else {
                // Master top 50% full width + 2 side-by-side bottom columns.
                val rows = splitRange(area.top, area.bottom, 2, gap)
                val bottomCols = splitRange(area.left, area.right, 2, gap)
                listOf(
                    PixelRect(area.left, rows[0].first, area.right, rows[0].second),
                    PixelRect(bottomCols[0].first, rows[1].first, bottomCols[0].second, rows[1].second),
                    PixelRect(bottomCols[1].first, rows[1].first, bottomCols[1].second, rows[1].second)
                )
            }

            4 -> splitGrid(area, listOf(2, 2), gap)

            5 -> if (isLandscape) {
                splitGrid(area, listOf(3, 2), gap)
            } else {
                splitGrid(area, listOf(2, 2, 1), gap)
            }

            else -> if (isLandscape) {
                splitGrid(area, listOf(3, 3), gap)
            } else {
                splitGrid(area, listOf(2, 2, 2), gap)
            }
        }
    }

    private fun solveEqualColumns(
        count: Int,
        area: PixelRect,
        isLandscape: Boolean,
        gap: Int,
        minTileWidthPx: Int
    ): List<PixelRect> = if (isLandscape) {
        solveBalancedRows(count, area, gap, minTileWidthPx)
    } else {
        splitGrid(area, List(count) { 1 }, gap)
    }

    private fun maxColumnsFor(areaWidth: Int, gap: Int, minTileWidthPx: Int): Int {
        val effectiveMinW = minTileWidthPx.coerceAtLeast(1)
        val safeW = areaWidth.coerceAtLeast(0)
        val safeGap = gap.coerceAtLeast(0)
        return ((safeW + safeGap) / (effectiveMinW + safeGap)).coerceAtLeast(1)
    }

    private fun solveBalancedRows(
        count: Int,
        area: PixelRect,
        gap: Int,
        minTileWidthPx: Int
    ): List<PixelRect> {
        val cols = min(count, maxColumnsFor(area.width, gap, minTileWidthPx))
        return if (cols >= count) {
            splitGrid(area, listOf(count), gap)
        } else {
            val rows = (count + cols - 1) / cols
            val base = count / rows
            val rem = count % rows
            val rowCounts = List(rows) { r -> base + if (r < rem) 1 else 0 }
            splitGrid(area, rowCounts, gap)
        }
    }

    private fun splitGrid(
        area: PixelRect,
        rowColumnCounts: List<Int>,
        gap: Int
    ): List<PixelRect> {
        val rowBounds = splitRange(area.top, area.bottom, rowColumnCounts.size, gap)
        val result = ArrayList<PixelRect>(rowColumnCounts.sum())
        rowColumnCounts.forEachIndexed { rowIndex, colCount ->
            val (top, bottom) = rowBounds[rowIndex]
            val colBounds = splitRange(area.left, area.right, colCount, gap)
            for ((left, right) in colBounds) {
                result.add(PixelRect(left = left, top = top, right = right, bottom = bottom))
            }
        }
        return result
    }

    private fun splitRange(
        start: Int,
        end: Int,
        count: Int,
        gap: Int
    ): List<Pair<Int, Int>> {
        if (count <= 0) return emptyList()
        val total = (end - start).coerceAtLeast(0)
        val effectiveGap = if (count > 1) {
            gap.coerceAtLeast(0).coerceAtMost(total / (count - 1))
        } else {
            0
        }
        val available = (total - effectiveGap * (count - 1)).coerceAtLeast(0)
        val base = available / count
        val remainder = available % count

        val segments = ArrayList<Pair<Int, Int>>(count)
        var cursor = start
        for (i in 0 until count) {
            val size = base + if (i < remainder) 1 else 0
            val segEnd = (cursor + size).coerceAtMost(end)
            segments.add(cursor to segEnd)
            cursor = (segEnd + effectiveGap).coerceAtMost(end)
        }
        return segments
    }
}
