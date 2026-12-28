package com.canvalite.desktop.tabs

enum class SplitOrientation {
    AUTO,
    HORIZONTAL,
    VERTICAL
}

enum class HitPane {
    PRIMARY,
    SECONDARY,
    NONE
}

data class PaneRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun contains(x: Float, y: Float): Boolean {
        return x >= left && x <= right && y >= top && y <= bottom
    }
}

data class SplitGeometry(
    val orientation: SplitOrientation,
    val primaryRect: PaneRect,
    val dividerRect: PaneRect?,
    val secondaryRect: PaneRect?
)

data class PaneHitResult(
    val pane: HitPane,
    val localX: Float,
    val localY: Float
)

object SplitLayoutMath {
    const val MIN_RATIO = 0.25f
    const val MAX_RATIO = 0.75f

    fun resolveEffectiveOrientation(
        preference: SplitOrientation,
        width: Float,
        height: Float
    ): SplitOrientation {
        return when (preference) {
            SplitOrientation.HORIZONTAL -> SplitOrientation.HORIZONTAL
            SplitOrientation.VERTICAL -> SplitOrientation.VERTICAL
            SplitOrientation.AUTO ->
                if (width >= height) SplitOrientation.HORIZONTAL else SplitOrientation.VERTICAL
        }
    }

    fun computeGeometry(
        totalWidth: Float,
        totalHeight: Float,
        isSplitActive: Boolean,
        preference: SplitOrientation,
        splitRatio: Float,
        dividerThickness: Float
    ): SplitGeometry {
        val w = totalWidth.coerceAtLeast(0f)
        val h = totalHeight.coerceAtLeast(0f)
        val effective = resolveEffectiveOrientation(preference, w, h)

        if (!isSplitActive) {
            return SplitGeometry(
                orientation = effective,
                primaryRect = PaneRect(0f, 0f, w, h),
                dividerRect = null,
                secondaryRect = null
            )
        }

        val ratio = splitRatio.coerceIn(MIN_RATIO, MAX_RATIO)
        val div = dividerThickness.coerceAtLeast(0f)

        return if (effective == SplitOrientation.HORIZONTAL) {
            val usableW = (w - div).coerceAtLeast(0f)
            val pW = usableW * ratio
            val primary = PaneRect(0f, 0f, pW, h)
            val divider = PaneRect(pW, 0f, pW + div, h)
            val secondary = PaneRect(pW + div, 0f, w, h)
            SplitGeometry(effective, primary, divider, secondary)
        } else {
            val usableH = (h - div).coerceAtLeast(0f)
            val pH = usableH * ratio
            val primary = PaneRect(0f, 0f, w, pH)
            val divider = PaneRect(0f, pH, w, pH + div)
            val secondary = PaneRect(0f, pH + div, w, h)
            SplitGeometry(effective, primary, divider, secondary)
        }
    }

    fun hitTest(geometry: SplitGeometry, x: Float, y: Float): PaneHitResult {
        if (geometry.primaryRect.contains(x, y)) {
            return PaneHitResult(
                HitPane.PRIMARY,
                x - geometry.primaryRect.left,
                y - geometry.primaryRect.top
            )
        }
        val sec = geometry.secondaryRect
        if (sec != null && sec.contains(x, y)) {
            return PaneHitResult(
                HitPane.SECONDARY,
                x - sec.left,
                y - sec.top
            )
        }
        return PaneHitResult(HitPane.NONE, x, y)
    }
}
