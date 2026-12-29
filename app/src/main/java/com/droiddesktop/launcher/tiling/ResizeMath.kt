package com.droiddesktop.launcher.tiling

/**
 * Resize edges and corners supported for freeform windows and the floating keyboard.
 */
enum class ResizeEdge {
    NONE,
    LEFT,
    RIGHT,
    TOP,
    BOTTOM,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}

/**
 * Pure-Kotlin geometry helpers for freeform resize hit-testing, anchored edge/corner resizing,
 * and 4-edge safe-area clamping (zero Android imports).
 */
object ResizeMath {

    fun hitTestResizeEdge(
        x: Float,
        y: Float,
        bounds: PixelRect,
        edgeThicknessPx: Int,
        cornerSizePx: Int,
        excludeRects: List<PixelRect> = emptyList()
    ): ResizeEdge {
        if (!x.isFinite() || !y.isFinite() || bounds.isEmpty() || edgeThicknessPx <= 0) {
            return ResizeEdge.NONE
        }
        if (!bounds.contains(x, y)) {
            return ResizeEdge.NONE
        }
        for (excluded in excludeRects) {
            if (!excluded.isEmpty() && excluded.contains(x, y)) {
                return ResizeEdge.NONE
            }
        }

        val halfMinDim = minOf(bounds.width, bounds.height) / 2
        val effectiveEdge = edgeThicknessPx.coerceIn(1, maxOf(1, halfMinDim))
        val effectiveCorner = cornerSizePx.coerceIn(effectiveEdge, maxOf(effectiveEdge, halfMinDim))

        val distLeft = x - bounds.left
        val distRight = bounds.right - x
        val distTop = y - bounds.top
        val distBottom = bounds.bottom - y

        val inLeftCorner = distLeft <= effectiveCorner
        val inRightCorner = distRight <= effectiveCorner
        val inTopCorner = distTop <= effectiveCorner
        val inBottomCorner = distBottom <= effectiveCorner

        val onLeftEdge = distLeft <= effectiveEdge
        val onRightEdge = distRight <= effectiveEdge
        val onTopEdge = distTop <= effectiveEdge
        val onBottomEdge = distBottom <= effectiveEdge

        return when {
            (inLeftCorner && onTopEdge) || (inTopCorner && onLeftEdge) -> ResizeEdge.TOP_LEFT
            (inRightCorner && onTopEdge) || (inTopCorner && onRightEdge) -> ResizeEdge.TOP_RIGHT
            (inLeftCorner && onBottomEdge) || (inBottomCorner && onLeftEdge) -> ResizeEdge.BOTTOM_LEFT
            (inRightCorner && onBottomEdge) || (inBottomCorner && onRightEdge) -> ResizeEdge.BOTTOM_RIGHT
            onLeftEdge -> ResizeEdge.LEFT
            onRightEdge -> ResizeEdge.RIGHT
            onTopEdge -> ResizeEdge.TOP
            onBottomEdge -> ResizeEdge.BOTTOM
            else -> ResizeEdge.NONE
        }
    }

    fun applyResizeDelta(
        initialBounds: PixelRect,
        edge: ResizeEdge,
        dx: Int,
        dy: Int,
        safeArea: PixelRect,
        minWidth: Int,
        minHeight: Int,
        maxWidth: Int = safeArea.width,
        maxHeight: Int = safeArea.height
    ): PixelRect {
        if (safeArea.isEmpty() || initialBounds.isEmpty()) {
            return initialBounds
        }

        val effMaxW = maxWidth.coerceIn(1, safeArea.width)
        val effMaxH = maxHeight.coerceIn(1, safeArea.height)
        val effMinW = minWidth.coerceIn(1, effMaxW)
        val effMinH = minHeight.coerceIn(1, effMaxH)

        if (edge == ResizeEdge.NONE) {
            val translated = PixelRect(
                left = (initialBounds.left.toLong() + dx.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                top = (initialBounds.top.toLong() + dy.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                right = (initialBounds.right.toLong() + dx.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                bottom = (initialBounds.bottom.toLong() + dy.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            )
            return clampRectToSafeArea(
                rect = translated,
                safeArea = safeArea,
                minWidth = effMinW,
                minHeight = effMinH
            )
        }

        val movesLeft = edge == ResizeEdge.LEFT || edge == ResizeEdge.TOP_LEFT || edge == ResizeEdge.BOTTOM_LEFT
        val movesRight = edge == ResizeEdge.RIGHT || edge == ResizeEdge.TOP_RIGHT || edge == ResizeEdge.BOTTOM_RIGHT
        val movesTop = edge == ResizeEdge.TOP || edge == ResizeEdge.TOP_LEFT || edge == ResizeEdge.TOP_RIGHT
        val movesBottom = edge == ResizeEdge.BOTTOM || edge == ResizeEdge.BOTTOM_LEFT || edge == ResizeEdge.BOTTOM_RIGHT

        val outLeft: Int
        val outRight: Int
        when {
            movesLeft -> {
                val anchorRight = initialBounds.right.coerceIn(safeArea.left + effMinW, safeArea.right)
                val minLeft = maxOf(safeArea.left, anchorRight - effMaxW)
                val maxLeft = (anchorRight - effMinW).coerceAtLeast(minLeft)
                val candidate = (initialBounds.left.toLong() + dx.toLong()).coerceIn(minLeft.toLong(), maxLeft.toLong()).toInt()
                outLeft = candidate
                outRight = anchorRight
            }
            movesRight -> {
                val anchorLeft = initialBounds.left.coerceIn(safeArea.left, safeArea.right - effMinW)
                val minRight = anchorLeft + effMinW
                val maxRight = minOf(safeArea.right, anchorLeft + effMaxW).coerceAtLeast(minRight)
                val candidate = (initialBounds.right.toLong() + dx.toLong()).coerceIn(minRight.toLong(), maxRight.toLong()).toInt()
                outLeft = anchorLeft
                outRight = candidate
            }
            else -> {
                val w = initialBounds.width.coerceIn(effMinW, effMaxW)
                val maxLeft = (safeArea.right - w).coerceAtLeast(safeArea.left)
                outLeft = initialBounds.left.coerceIn(safeArea.left, maxLeft)
                outRight = outLeft + w
            }
        }

        val outTop: Int
        val outBottom: Int
        when {
            movesTop -> {
                val anchorBottom = initialBounds.bottom.coerceIn(safeArea.top + effMinH, safeArea.bottom)
                val minTop = maxOf(safeArea.top, anchorBottom - effMaxH)
                val maxTop = (anchorBottom - effMinH).coerceAtLeast(minTop)
                val candidate = (initialBounds.top.toLong() + dy.toLong()).coerceIn(minTop.toLong(), maxTop.toLong()).toInt()
                outTop = candidate
                outBottom = anchorBottom
            }
            movesBottom -> {
                val anchorTop = initialBounds.top.coerceIn(safeArea.top, safeArea.bottom - effMinH)
                val minBottom = anchorTop + effMinH
                val maxBottom = minOf(safeArea.bottom, anchorTop + effMaxH).coerceAtLeast(minBottom)
                val candidate = (initialBounds.bottom.toLong() + dy.toLong()).coerceIn(minBottom.toLong(), maxBottom.toLong()).toInt()
                outTop = anchorTop
                outBottom = candidate
            }
            else -> {
                val h = initialBounds.height.coerceIn(effMinH, effMaxH)
                val maxTop = (safeArea.bottom - h).coerceAtLeast(safeArea.top)
                outTop = initialBounds.top.coerceIn(safeArea.top, maxTop)
                outBottom = outTop + h
            }
        }

        return PixelRect(outLeft, outTop, outRight, outBottom)
    }

    fun clampRectToSafeArea(
        rect: PixelRect,
        safeArea: PixelRect,
        minWidth: Int,
        minHeight: Int
    ): PixelRect {
        if (safeArea.isEmpty()) return rect
        val effMinW = minWidth.coerceIn(1, safeArea.width)
        val effMinH = minHeight.coerceIn(1, safeArea.height)
        val width = rect.width.coerceIn(effMinW, safeArea.width)
        val height = rect.height.coerceIn(effMinH, safeArea.height)
        val maxLeft = (safeArea.right - width).coerceAtLeast(safeArea.left)
        val maxTop = (safeArea.bottom - height).coerceAtLeast(safeArea.top)
        val left = rect.left.coerceIn(safeArea.left, maxLeft)
        val top = rect.top.coerceIn(safeArea.top, maxTop)
        return PixelRect(left, top, left + width, top + height)
    }
}
