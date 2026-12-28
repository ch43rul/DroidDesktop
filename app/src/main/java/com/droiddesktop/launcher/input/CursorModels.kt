package com.droiddesktop.launcher.input

/**
 * Visual desktop cursor silhouettes rendered by [LiquidCursorOverlay].
 */
enum class CursorShape {
    ARROW,
    HAND_POINTER,
    HAND_GRAB,
    FREE_TRANSFORM,
    TEXT_IBEAM,
    SCROLL_BADGE
}

/**
 * Surface context currently beneath the desktop cursor, used to pick the right
 * cursor shape during hover and double-tap-hold-drag operations.
 */
enum class HoverContext {
    DEFAULT,
    CLICKABLE,
    DRAGGABLE_CONTENT,
    TRANSFORM_HANDLE,
    TEXT_INPUT
}

/**
 * Observable cursor state consumed by [LiquidCursorOverlay] and [LiquidGlassShaderEngine].
 */
data class CursorUiState(
    val x: Float = 0f,
    val y: Float = 0f,
    val visible: Boolean = false,
    val shape: CursorShape = CursorShape.ARROW,
    val rightClickHoldProgress: Float = 0f,
    val clickRippleNonce: Long = 0L
)

/**
 * Active pointer input mode (ported from CanvaLite).
 */
enum class InputMode {
    TOUCH,
    TRACKPAD,
    OTG
}

/**
 * Pure actions emitted by [XfceTrackpadEngine] for [InputInjectionBridge] and
 * [OverlayTrackpadController] to execute.
 */
sealed class TrackpadAction {
    /** Finger landed inside floating 100% keyboard bounds; delegate native touch directly. */
    data object DelegateDirectTouch : TrackpadAction()

    /** Relative XFCE/CanvaLite cursor movement update. */
    data class MoveCursor(val x: Float, val y: Float) : TrackpadAction()

    /** Single tap completed after double-tap window -> primary click (LMB). */
    data class LeftClick(val x: Float, val y: Float) : TrackpadAction()

    /** Double tap within 145ms window -> double click. */
    data class DoubleClick(val x: Float, val y: Float) : TrackpadAction()

    /** Stationary hold reached 500ms OR 2-finger tap -> secondary click (RMB) / context menu. */
    data class RightClick(val x: Float, val y: Float) : TrackpadAction()

    /** Progress update [0f..1f] while holding stationary toward 500ms right click. */
    data class HoldProgress(val progress: Float) : TrackpadAction()

    /** Clears active right-click hold progress ring. */
    data object CancelHold : TrackpadAction()

    /** Tap-and-a-half drag started; cursor switches to HAND_GRAB or FREE_TRANSFORM. */
    data class DragStart(val x: Float, val y: Float, val downTimeMs: Long, val shape: CursorShape) : TrackpadAction()

    /** Ongoing drag update. */
    data class DragMove(val x: Float, val y: Float, val downTimeMs: Long, val shape: CursorShape) : TrackpadAction()

    /** Drag released; cursor returns to hover shape / ARROW. */
    data class DragEnd(val x: Float, val y: Float, val downTimeMs: Long) : TrackpadAction()

    /** 2-finger slide or invisible right-edge vertical scroll delta injected at current cursor position. */
    data class Scroll(val x: Float, val y: Float, val vDelta: Float, val hDelta: Float = 0f) : TrackpadAction()

    /** 3-finger tap -> toggle Control Panel. */
    data object ThreeFingerTap : TrackpadAction()
}
