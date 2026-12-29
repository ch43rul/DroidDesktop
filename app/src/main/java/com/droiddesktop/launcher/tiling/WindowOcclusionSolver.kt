package com.droiddesktop.launcher.tiling

/**
 * Titlebar geometry paired with its back-to-front z-order rank, visible unoccluded strips,
 * and higher-z occluding window rectangles.
 */
data class ClippedTitlebar(
    val slot: TileSlot,
    val zRank: Int,
    val visibleRects: List<PixelRect>,
    val occluderRects: List<PixelRect>
) {
    val isFullyOccluded: Boolean
        get() = visibleRects.isEmpty()
}

/**
 * Pure-Kotlin exact 2D occlusion solver keeping `TYPE_APPLICATION_OVERLAY` window titlebars
 * and resize handles strictly ordered and clipped beneath higher-z focused windows.
 */
object WindowOcclusionSolver {

    fun sortBackToFront(
        slots: List<TileSlot>,
        windowsById: Map<String, ManagedWindow>,
        focusedWindowId: String?,
        platformOrderTaskIds: List<Int>
    ): List<TileSlot> {
        if (slots.size <= 1) return slots
        val platformRankMap = HashMap<Int, Int>(platformOrderTaskIds.size)
        platformOrderTaskIds.forEachIndexed { index, taskId ->
            if (taskId >= 0 && taskId !in platformRankMap) {
                platformRankMap[taskId] = index
            }
        }
        return slots.withIndex()
            .sortedWith(
                compareBy<IndexedValue<TileSlot>> { if (it.value.windowId == focusedWindowId) 1 else 0 }
                    .thenBy { platformRankMap[it.value.taskId]?.let { rank -> -rank } ?: (Int.MIN_VALUE / 2) }
                    .thenBy { windowsById[it.value.windowId]?.lastFocusedMs ?: 0L }
                    .thenBy { it.index }
            )
            .map { it.value }
    }

    fun subtractHigherRects(subject: PixelRect, occluders: List<PixelRect>): List<PixelRect> {
        if (subject.isEmpty()) return emptyList()
        if (occluders.isEmpty()) return listOf(subject)

        var remaining = mutableListOf(subject)
        for (occ in occluders) {
            if (occ.isEmpty()) continue
            val next = ArrayList<PixelRect>(remaining.size + 3)
            for (piece in remaining) {
                if (!piece.intersects(occ)) {
                    next.add(piece)
                    continue
                }
                val interLeft = maxOf(piece.left, occ.left)
                val interTop = maxOf(piece.top, occ.top)
                val interRight = minOf(piece.right, occ.right)
                val interBottom = minOf(piece.bottom, occ.bottom)

                // Top strip.
                if (piece.top < interTop) {
                    val topRect = PixelRect(piece.left, piece.top, piece.right, interTop)
                    if (!topRect.isEmpty()) next.add(topRect)
                }
                // Bottom strip.
                if (interBottom < piece.bottom) {
                    val bottomRect = PixelRect(piece.left, interBottom, piece.right, piece.bottom)
                    if (!bottomRect.isEmpty()) next.add(bottomRect)
                }
                // Left middle strip.
                if (piece.left < interLeft) {
                    val leftRect = PixelRect(piece.left, interTop, interLeft, interBottom)
                    if (!leftRect.isEmpty()) next.add(leftRect)
                }
                // Right middle strip.
                if (interRight < piece.right) {
                    val rightRect = PixelRect(interRight, interTop, piece.right, interBottom)
                    if (!rightRect.isEmpty()) next.add(rightRect)
                }
            }
            remaining = next
            if (remaining.isEmpty()) {
                return emptyList()
            }
        }
        return remaining
    }

    fun computeClippedTitlebars(orderedSlotsBackToFront: List<TileSlot>): List<ClippedTitlebar> {
        if (orderedSlotsBackToFront.isEmpty()) return emptyList()
        val result = ArrayList<ClippedTitlebar>(orderedSlotsBackToFront.size)
        for (i in orderedSlotsBackToFront.indices) {
            val slot = orderedSlotsBackToFront[i]
            val higherOccluders = ArrayList<PixelRect>()
            for (j in (i + 1) until orderedSlotsBackToFront.size) {
                val higher = orderedSlotsBackToFront[j].fullSlotRect
                if (!higher.isEmpty() && higher.intersects(slot.titlebarRect)) {
                    higherOccluders.add(higher)
                }
            }
            val visibleRects = subtractHigherRects(slot.titlebarRect, higherOccluders)
            result.add(
                ClippedTitlebar(
                    slot = slot,
                    zRank = i,
                    visibleRects = visibleRects,
                    occluderRects = higherOccluders
                )
            )
        }
        return result
    }
}
