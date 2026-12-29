package com.droiddesktop.launcher.input

import android.os.SystemClock
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Decoupled backend interface allowing [InputInjectionBridge] to route input through
 * the privileged DroidDesktop input daemon without circular module dependencies.
 */
interface InputBackend {
    val isDaemonReady: Boolean
    val requiresOverlayPassThrough: Boolean get() = false
    fun injectHover(x: Float, y: Float)
    fun injectPrimaryClick(x: Float, y: Float)
    fun injectDoubleClick(x: Float, y: Float)
    fun injectSecondaryClick(x: Float, y: Float)
    fun injectDrag(action: Int, x: Float, y: Float, downTimeMs: Long)
    fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float)
    fun performWithPassThrough(durationMs: Long, block: () -> Unit) {
        block()
    }
    fun replayInterpolatedDrag(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        // Optional hook used when overlay pass-through replays a drag on underlying 3rd-party apps.
    }
}

/**
 * Routes pure [TrackpadAction]s emitted by [XfceTrackpadEngine] through
 * [OverlayHitTestRegistry] first (for native DroidDesktop chrome interactions) and then
 * into [InputBackend], while keeping [cursorUiState] synchronized and notifying
 * [onCursorMoved] for the AGSL Fresnel spotlight.
 */
class InputInjectionBridge(
    private val hitTestRegistry: OverlayHitTestRegistry,
    backend: InputBackend? = null,
    val cursorUiState: MutableStateFlow<CursorUiState> = MutableStateFlow(CursorUiState()),
    var onCursorMoved: ((Float, Float) -> Unit)? = null,
    var onThreeFingerTap: (() -> Unit)? = null,
    var onUnroutedClickWithoutDaemon: (() -> Unit)? = null,
    var onUnroutedClick: ((Float, Float) -> Boolean)? = null,
    var onCursorShapeChanged: ((CursorShape) -> Unit)? = null
) {
    @Volatile
    private var inputBackend: InputBackend? = backend

    private var lastNotifiedShape: CursorShape? = null
    private var activeDragTarget: OverlayHitTarget? = null
    private var activeDragInjectedToBackend: Boolean = false
    private var activePassThroughDrag: Boolean = false
    private var passThroughDragStartX: Float? = null
    private var passThroughDragStartY: Float? = null

    fun setInputBackend(backend: InputBackend?) {
        inputBackend = backend
    }

    fun queryHoverContext(x: Float, y: Float): HoverContext {
        return hitTestRegistry.hitTest(x, y)?.hoverContext ?: HoverContext.DEFAULT
    }

    fun setCursorVisible(visible: Boolean) {
        cursorUiState.update { it.copy(visible = visible) }
    }

    fun syncCursorPosition(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        val clampedX = if (x <= 0f) 0f else x
        val clampedY = if (y <= 0f) 0f else y
        cursorUiState.update { current ->
            if (current.x == clampedX && current.y == clampedY) {
                current
            } else {
                current.copy(x = clampedX, y = clampedY)
            }
        }
    }

    fun dispatchAll(actions: List<TrackpadAction>) {
        for (action in actions) {
            dispatch(action)
        }
    }

    fun dispatch(action: TrackpadAction) {
        when (action) {
            TrackpadAction.DelegateDirectTouch -> {
                // Handled directly by OverlayTrackpadController returning false for direct touch.
            }

            is TrackpadAction.MoveCursor -> {
                val hit = hitTestRegistry.hitTest(action.x, action.y)
                val shape = shapeForHoverContext(hit?.hoverContext ?: HoverContext.DEFAULT)
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = shape
                    )
                }
                notifyCursorShape(shape)
                onCursorMoved?.invoke(action.x, action.y)
                if (hit == null) {
                    val backend = inputBackend
                    if (backend != null && backend.isDaemonReady && !backend.requiresOverlayPassThrough) {
                        backend.injectHover(action.x, action.y)
                    }
                }
            }

            is TrackpadAction.HoldProgress -> {
                cursorUiState.update {
                    it.copy(
                        visible = true,
                        rightClickHoldProgress = action.progress.coerceIn(0f, 1f)
                    )
                }
            }

            TrackpadAction.CancelHold -> {
                cursorUiState.update {
                    if (it.rightClickHoldProgress == 0f) it else it.copy(rightClickHoldProgress = 0f)
                }
            }

            is TrackpadAction.LeftClick -> {
                val hit = hitTestRegistry.hitTest(action.x, action.y)
                val shape = shapeForHoverContext(hit?.hoverContext ?: HoverContext.DEFAULT)
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = shape,
                        rightClickHoldProgress = 0f,
                        clickRippleNonce = it.clickRippleNonce + 1L
                    )
                }
                notifyCursorShape(shape)
                onCursorMoved?.invoke(action.x, action.y)

                if (hit != null) {
                    if (hit.onClickAt != null) {
                        hit.onClickAt.invoke(action.x, action.y)
                    } else {
                        hit.onClick?.invoke()
                    }
                } else {
                    if (onUnroutedClick?.invoke(action.x, action.y) == true) return
                    val backend = inputBackend
                    if (backend != null && backend.isDaemonReady) {
                        if (backend.requiresOverlayPassThrough) {
                            backend.performWithPassThrough(PASS_THROUGH_CLICK_MS) {
                                backend.injectPrimaryClick(action.x, action.y)
                            }
                        } else {
                            backend.injectPrimaryClick(action.x, action.y)
                        }
                    } else {
                        onUnroutedClickWithoutDaemon?.invoke()
                    }
                }
            }

            is TrackpadAction.DoubleClick -> {
                val hit = hitTestRegistry.hitTest(action.x, action.y)
                val shape = shapeForHoverContext(hit?.hoverContext ?: HoverContext.DEFAULT)
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = shape,
                        rightClickHoldProgress = 0f,
                        clickRippleNonce = it.clickRippleNonce + 1L
                    )
                }
                notifyCursorShape(shape)
                onCursorMoved?.invoke(action.x, action.y)

                if (hit != null) {
                    if (hit.onClickAt != null) {
                        hit.onClickAt.invoke(action.x, action.y)
                    } else {
                        hit.onClick?.invoke()
                    }
                } else {
                    if (onUnroutedClick?.invoke(action.x, action.y) == true) return
                    val backend = inputBackend
                    if (backend != null && backend.isDaemonReady) {
                        if (backend.requiresOverlayPassThrough) {
                            backend.performWithPassThrough(PASS_THROUGH_DOUBLE_CLICK_MS) {
                                backend.injectDoubleClick(action.x, action.y)
                            }
                        } else {
                            backend.injectDoubleClick(action.x, action.y)
                        }
                    } else {
                        onUnroutedClickWithoutDaemon?.invoke()
                    }
                }
            }

            is TrackpadAction.RightClick -> {
                val hit = hitTestRegistry.hitTest(action.x, action.y)
                val shape = shapeForHoverContext(hit?.hoverContext ?: HoverContext.DEFAULT)
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = shape,
                        rightClickHoldProgress = 0f,
                        clickRippleNonce = it.clickRippleNonce + 1L
                    )
                }
                notifyCursorShape(shape)
                onCursorMoved?.invoke(action.x, action.y)

                if (hit != null) {
                    hit.onRightClick?.invoke(action.x, action.y)
                } else {
                    if (onUnroutedClick?.invoke(action.x, action.y) == true) return
                    val backend = inputBackend
                    if (backend != null && backend.isDaemonReady) {
                        if (backend.requiresOverlayPassThrough) {
                            backend.performWithPassThrough(PASS_THROUGH_CLICK_MS) {
                                backend.injectSecondaryClick(action.x, action.y)
                            }
                        } else {
                            backend.injectSecondaryClick(action.x, action.y)
                        }
                    } else {
                        onUnroutedClickWithoutDaemon?.invoke()
                    }
                }
            }

            is TrackpadAction.DragStart -> {
                activeDragTarget = null
                activeDragInjectedToBackend = false
                activePassThroughDrag = false
                passThroughDragStartX = null
                passThroughDragStartY = null

                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = action.shape,
                        rightClickHoldProgress = 0f
                    )
                }
                notifyCursorShape(action.shape)
                onCursorMoved?.invoke(action.x, action.y)

                val hit = hitTestRegistry.hitTest(action.x, action.y)
                if (hit != null && (hit.onDragStart != null || hit.onDragMove != null || hit.onDragEnd != null)) {
                    activeDragTarget = hit
                    hit.onDragStart?.invoke(action.x, action.y)
                } else if (hit == null) {
                    val backend = inputBackend ?: return
                    if (backend.isDaemonReady) {
                        if (backend.requiresOverlayPassThrough) {
                            activePassThroughDrag = true
                            passThroughDragStartX = action.x
                            passThroughDragStartY = action.y
                        } else {
                            activeDragInjectedToBackend = true
                            backend.injectDrag(MotionEvent.ACTION_DOWN, action.x, action.y, action.downTimeMs)
                        }
                    }
                }
            }

            is TrackpadAction.DragMove -> {
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = action.shape
                    )
                }
                notifyCursorShape(action.shape)
                onCursorMoved?.invoke(action.x, action.y)

                val target = activeDragTarget
                if (target != null) {
                    target.onDragMove?.invoke(action.x, action.y)
                } else if (activeDragInjectedToBackend) {
                    inputBackend?.injectDrag(MotionEvent.ACTION_MOVE, action.x, action.y, action.downTimeMs)
                }
            }

            is TrackpadAction.DragEnd -> {
                val shape = shapeForHoverContext(queryHoverContext(action.x, action.y))
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = shape
                    )
                }
                notifyCursorShape(shape)
                onCursorMoved?.invoke(action.x, action.y)

                val target = activeDragTarget
                if (target != null) {
                    activeDragTarget = null
                    target.onDragEnd?.invoke(action.x, action.y)
                } else if (activeDragInjectedToBackend) {
                    activeDragInjectedToBackend = false
                    inputBackend?.injectDrag(MotionEvent.ACTION_UP, action.x, action.y, action.downTimeMs)
                } else if (activePassThroughDrag) {
                    activePassThroughDrag = false
                    val startX = passThroughDragStartX
                    val startY = passThroughDragStartY
                    passThroughDragStartX = null
                    passThroughDragStartY = null
                    if (startX != null && startY != null) {
                        val durationMs = (SystemClock.uptimeMillis() - action.downTimeMs).coerceIn(140L, 650L)
                        inputBackend?.replayInterpolatedDrag(startX, startY, action.x, action.y, durationMs)
                    }
                }
            }

            is TrackpadAction.Scroll -> {
                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = CursorShape.SCROLL_BADGE
                    )
                }
                notifyCursorShape(CursorShape.SCROLL_BADGE)

                val hit = hitTestRegistry.hitTest(action.x, action.y)
                val backend = inputBackend ?: return
                if (hit == null && backend.isDaemonReady) {
                    // OverlayTrackpadController shrinks captureView bounds during scroll instead of
                    // toggling FLAG_NOT_TOUCHABLE mid-gesture.
                    backend.injectScroll(action.x, action.y, action.vDelta, action.hDelta)
                }
            }

            TrackpadAction.ThreeFingerTap -> {
                onThreeFingerTap?.invoke()
            }
        }
    }

    private fun notifyCursorShape(shape: CursorShape) {
        if (shape != lastNotifiedShape) {
            lastNotifiedShape = shape
            onCursorShapeChanged?.invoke(shape)
        }
    }

    private fun shapeForHoverContext(context: HoverContext): CursorShape = when (context) {
        HoverContext.DEFAULT -> CursorShape.ARROW
        HoverContext.CLICKABLE -> CursorShape.HAND_POINTER
        HoverContext.DRAGGABLE_CONTENT -> CursorShape.ARROW
        HoverContext.TRANSFORM_HANDLE -> CursorShape.FREE_TRANSFORM
        HoverContext.TEXT_INPUT -> CursorShape.TEXT_IBEAM
        HoverContext.RESIZE_EW -> CursorShape.RESIZE_EW
        HoverContext.RESIZE_NS -> CursorShape.RESIZE_NS
        HoverContext.RESIZE_NWSE -> CursorShape.RESIZE_NWSE
        HoverContext.RESIZE_NESW -> CursorShape.RESIZE_NESW
    }

    private companion object {
        const val PASS_THROUGH_CLICK_MS = 65L
        const val PASS_THROUGH_DOUBLE_CLICK_MS = 155L
    }
}
