package com.droiddesktop.launcher.tiling

/**
 * Supported desktop auto-tiling and freeform layouts selectable from the Taskbar
 * Layout Switcher and Control Panel.
 */
enum class TilingLayoutMode(val displayName: String) {
    ADAPTIVE_MASTER_STACK("Adaptive Grid"),
    EQUAL_COLUMNS("Columns"),
    FREEFORM("Freeform");

    fun next(): TilingLayoutMode = when (this) {
        ADAPTIVE_MASTER_STACK -> EQUAL_COLUMNS
        EQUAL_COLUMNS -> FREEFORM
        FREEFORM -> ADAPTIVE_MASTER_STACK
    }
}

/**
 * Pure-Kotlin integer screen rectangle so layout solvers remain 100% JVM unit-testable
 * without depending on android.graphics.Rect stubs.
 */
data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right.toLong() - left.toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val height: Int get() = (bottom.toLong() - top.toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val centerX: Float get() = left + width * 0.5f
    val centerY: Float get() = top + height * 0.5f

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom

    fun intersects(other: PixelRect): Boolean =
        !isEmpty() && !other.isEmpty() &&
            left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun isEmpty(): Boolean = width <= 0 || height <= 0
}

/**
 * Computed screen coordinates for a single visible desktop window slot.
 * [titlebarRect] sits strictly above [appContentRect] so custom Liquid Glass chrome
 * never occludes the underlying Android app's top header.
 */
data class TileSlot(
    val windowId: String,
    val taskId: Int,
    val titlebarRect: PixelRect,
    val appContentRect: PixelRect,
    val fullSlotRect: PixelRect
)

/**
 * Tracked state of a launched or detected native Android app window.
 */
data class ManagedWindow(
    val id: String,
    val taskId: Int,
    val packageName: String,
    val className: String,
    val label: String,
    val isMinimized: Boolean = false,
    val isMaximized: Boolean = false,
    val lastFocusedMs: Long = 0L,
    val freeformBounds: PixelRect? = null,
    val taskbarIconCenter: Pair<Float, Float>? = null
)

/**
 * Result of planning the addition of a new window under the [TilingLayoutEngine.MAX_VISIBLE_TILES] cap.
 * If 6 windows are already visible, [evictedWindow] holds the oldest LRU window to auto-minimize.
 */
data class OpenWindowPlan(
    val newVisible: List<ManagedWindow>,
    val evictedWindow: ManagedWindow?
)

/**
 * Safe insets for all four screen edges combining `statusBars()`, `navigationBars()`,
 * and `displayCutout()` (excluding IME).
 */
data class SystemSafeInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0
)

/**
 * Geometry constraints fed into the pure layout solver.
 */
data class LayoutConstraints(
    val displayWidth: Int,
    val displayHeight: Int,
    val statusBarInsetPx: Int,
    val taskbarReservedBottomPx: Int,
    val titlebarHeightPx: Int,
    val gapPx: Int,
    val sidePaddingPx: Int = gapPx,
    val leftInsetPx: Int = 0,
    val rightInsetPx: Int = 0,
    val bottomInsetPx: Int = 0,
    val minTileWidthPx: Int = TilingLayoutEngine.DEFAULT_MIN_FREEFORM_WIDTH,
    val minTileHeightPx: Int = TilingLayoutEngine.DEFAULT_MIN_FREEFORM_HEIGHT
)
