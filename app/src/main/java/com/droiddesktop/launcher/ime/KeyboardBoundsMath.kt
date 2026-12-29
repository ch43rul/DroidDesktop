package com.droiddesktop.launcher.ime

import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.ResizeMath
import com.droiddesktop.launcher.tiling.SystemSafeInsets
import kotlin.math.roundToInt

/**
 * Pure-Kotlin 4-edge safe-area sizing and clamping math for [FloatingFullKeyboardOverlay]
 * so the keyboard (especially the `WIDE` Full Keyboard) never overflows behind landscape
 * navigation bars or display cutouts.
 */
object KeyboardBoundsMath {
    const val MIN_WIDTH_DP = 280f
    const val MIN_HEIGHT_SIMPLE_DP = 168f
    const val MIN_HEIGHT_DP = 186f
    const val MAX_HEIGHT_FRACTION = 0.62f

    fun computeSafeArea(screenW: Int, screenH: Int, insets: SystemSafeInsets): PixelRect {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val rawLeft = insets.left.coerceAtLeast(0)
        val rawRight = insets.right.coerceAtLeast(0)
        val rawTop = insets.top.coerceAtLeast(0)
        val rawBottom = insets.bottom.coerceAtLeast(0)

        val (left, right) = if (rawLeft.toLong() + rawRight.toLong() >= w.toLong()) {
            0 to w
        } else {
            rawLeft to (w - rawRight)
        }
        val (top, bottom) = if (rawTop.toLong() + rawBottom.toLong() >= h.toLong()) {
            0 to h
        } else {
            rawTop to (h - rawBottom)
        }
        return PixelRect(left, top, right, bottom)
    }

    fun minSizePx(safeArea: PixelRect, scale: KeyboardScale, density: Float): Pair<Int, Int> {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val minHeightDp = if (scale == KeyboardScale.COMPACT) MIN_HEIGHT_SIMPLE_DP else MIN_HEIGHT_DP
        val minW = (MIN_WIDTH_DP * safeDensity).roundToInt().coerceIn(1, safeArea.width.coerceAtLeast(1))
        val minH = (minHeightDp * safeDensity).roundToInt().coerceIn(1, safeArea.height.coerceAtLeast(1))
        return minW to minH
    }

    fun maxHeightPx(safeArea: PixelRect, minH: Int): Int {
        val safeH = safeArea.height.coerceAtLeast(1)
        return (safeH * MAX_HEIGHT_FRACTION).roundToInt().coerceIn(minH.coerceIn(1, safeH), safeH)
    }

    fun computeDefaultBounds(
        screenW: Int,
        screenH: Int,
        insets: SystemSafeInsets,
        scale: KeyboardScale,
        density: Float,
        taskbarClearancePx: Int,
        customWidthRatio: Float? = null,
        customHeightRatio: Float? = null
    ): PixelRect {
        val safeArea = computeSafeArea(screenW, screenH, insets)
        val (minW, minH) = minSizePx(safeArea, scale, density)
        val maxH = maxHeightPx(safeArea, minH)

        val widthFraction = if (customWidthRatio != null && customWidthRatio.isFinite() && customWidthRatio > 0f) {
            customWidthRatio.coerceIn(0.20f, 1.0f)
        } else {
            scale.widthFraction.coerceIn(0.75f, 0.98f)
        }
        val heightFraction = if (customHeightRatio != null && customHeightRatio.isFinite() && customHeightRatio > 0f) {
            customHeightRatio.coerceIn(0.15f, MAX_HEIGHT_FRACTION)
        } else {
            (scale.heightFraction * 0.88f).coerceIn(0.22f, 0.40f)
        }

        val width = (safeArea.width * widthFraction).roundToInt().coerceIn(minW, safeArea.width)
        val height = (safeArea.height * heightFraction).roundToInt().coerceIn(minH, maxH)

        val left = safeArea.left + ((safeArea.width - width) / 2).coerceAtLeast(0)
        val clearance = taskbarClearancePx.coerceAtLeast(0)
        val top = (safeArea.bottom - height - clearance).coerceIn(
            safeArea.top,
            (safeArea.bottom - height).coerceAtLeast(safeArea.top)
        )
        return PixelRect(left, top, left + width, top + height)
    }

    fun clampBounds(
        rect: PixelRect,
        screenW: Int,
        screenH: Int,
        insets: SystemSafeInsets,
        scale: KeyboardScale,
        density: Float
    ): PixelRect {
        val safeArea = computeSafeArea(screenW, screenH, insets)
        val (minW, minH) = minSizePx(safeArea, scale, density)
        val maxH = maxHeightPx(safeArea, minH)
        val boundedHeight = rect.height.coerceIn(minH, maxH)
        val preClamped = PixelRect(
            left = rect.left,
            top = rect.top,
            right = rect.left + rect.width.coerceIn(minW, safeArea.width),
            bottom = rect.top + boundedHeight
        )
        return ResizeMath.clampRectToSafeArea(
            rect = preClamped,
            safeArea = safeArea,
            minWidth = minW,
            minHeight = minH
        )
    }
}
