package com.droiddesktop.launcher.input

import android.os.SystemClock
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/**
 * Decoupled backend interface allowing [InputInjectionBridge] to route input through
 * Shizuku (preferred) or Accessibility gesture fallback without circular module dependencies.
 */
interface InputBackend {
    val isShizukuReady: Boolean
    val requiresOverlayPassThrough: Boolean get() = false
    fun injectHover(x: Float, y: Float)
    fun injectPrimaryClick(x: Float, y: Float)
    fun injectSecondaryClick(x: Float, y: Float)
    fun injectDrag(action: Int, x: Float, y: Float, downTimeMs: Long)
    fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float)
    fun performWithPassThrough(durationMs: Long, block: () -> Unit) {
        block()
    }
    fun replayInterpolatedDrag(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        // Optional hook used when overlay pass-through replays a drag on underlying 3rd-party apps.
    }
    fun fallbackTap(x: Float, y: Float)
    fun fallbackLongPress(x: Float, y: Float)
    fun fallbackSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long)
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
    var onCursorMoved: ((Float, Float) -> Unit)? = null
) {
    @Volatile
    private var inputBackend: InputBackend? = backend

    private var activeDragTarget: OverlayHitTarget? = null
    private var activeDragInjectedToBackend: Boolean = false
    private var activePassThroughDrag: Boolean = false
    private var fallbackDragStartX: Float? = null
    private var fallbackDragStartY: Float? = null
    private var pendingFallbackScrollV: Float = 0f
    private var lastFallbackScrollMs: Long = 0L

    fun setInputBackend(backend: InputBackend?) {
        inputBackend = backend
    }

    fun queryHoverContext(x: Float, y: Float): HoverContext {
        return hitTestRegistry.hitTest(x, y)?.hoverContext ?: HoverContext.DEFAULT
    }

    fun setCursorVisible(visible: Boolean) {
        cursorUiState.update { it.copy(visible = visible) }
    }

    fun dispatchAll(actions: List<TrackpadAction>) {
        for (action in actions) {
            dispatch(action)
        }
    }

    fun dispatch(action: TrackpadAction) {
        when (action) {
            TrackpadAction.DelegateDirectTouch -> {
                // Handled directly by DroidDesktopAccessibilityService via requestDelegating().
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
                onCursorMoved?.invoke(action.x, action.y)
                if (hit == null) {
                    val backend = inputBackend
                    if (backend != null && backend.isShizukuReady && !backend.requiresOverlayPassThrough) {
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
                onCursorMoved?.invoke(action.x, action.y)

                if (hit != null) {
                    hit.onClick?.invoke()
                } else {
                    val backend = inputBackend ?: return
                    if (backend.isShizukuReady) {
                        if (backend.requiresOverlayPassThrough) {
                            backend.performWithPassThrough(PASS_THROUGH_CLICK_MS) {
                                backend.injectPrimaryClick(action.x, action.y)
                            }
                        } else {
                            backend.injectPrimaryClick(action.x, action.y)
                        }
                    } else {
                        backend.fallbackTap(action.x, action.y)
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
                onCursorMoved?.invoke(action.x, action.y)

                if (hit != null) {
                    hit.onRightClick?.invoke(action.x, action.y)
                } else {
                    val backend = inputBackend ?: return
                    if (backend.isShizukuReady) {
                        if (backend.requiresOverlayPassThrough) {
                            backend.performWithPassThrough(PASS_THROUGH_CLICK_MS) {
                                backend.injectSecondaryClick(action.x, action.y)
                            }
                        } else {
                            backend.injectSecondaryClick(action.x, action.y)
                        }
                    } else {
                        backend.fallbackLongPress(action.x, action.y)
                    }
                }
            }

            is TrackpadAction.DragStart -> {
                activeDragTarget = null
                activeDragInjectedToBackend = false
                activePassThroughDrag = false
                fallbackDragStartX = null
                fallbackDragStartY = null

                cursorUiState.update {
                    it.copy(
                        x = action.x,
                        y = action.y,
                        visible = true,
                        shape = action.shape,
                        rightClickHoldProgress = 0f
                    )
                }
                onCursorMoved?.invoke(action.x, action.y)

                val hit = hitTestRegistry.hitTest(action.x, action.y)
                if (hit != null && (hit.onDragStart != null || hit.onDragMove != null || hit.onDragEnd != null)) {
                    activeDragTarget = hit
                    hit.onDragStart?.invoke(action.x, action.y)
                } else if (hit == null) {
                    val backend = inputBackend ?: return
                    if (backend.isShizukuReady) {
                        if (backend.requiresOverlayPassThrough) {
                            activePassThroughDrag = true
                            fallbackDragStartX = action.x
                            fallbackDragStartY = action.y
                        } else {
                            activeDragInjectedToBackend = true
                            backend.injectDrag(MotionEvent.ACTION_DOWN, action.x, action.y, action.downTimeMs)
                        }
                    } else {
                        fallbackDragStartX = action.x
                        fallbackDragStartY = action.y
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
                    val startX = fallbackDragStartX
                    val startY = fallbackDragStartY
                    fallbackDragStartX = null
                    fallbackDragStartY = null
                    if (startX != null && startY != null) {
                        val durationMs = (SystemClock.uptimeMillis() - action.downTimeMs).coerceIn(140L, 650L)
                        inputBackend?.replayInterpolatedDrag(startX, startY, action.x, action.y, durationMs)
                    }
                } else {
                    val startX = fallbackDragStartX
                    val startY = fallbackDragStartY
                    fallbackDragStartX = null
                    fallbackDragStartY = null
                    if (startX != null && startY != null) {
                        val durationMs = (SystemClock.uptimeMillis() - action.downTimeMs).coerceIn(120L, 1000L)
                        inputBackend?.fallbackSwipe(startX, startY, action.x, action.y, durationMs)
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

                val backend = inputBackend ?: return
                if (backend.isShizukuReady) {
                    backend.injectScroll(action.x, action.y, action.vDelta, action.hDelta)
                } else {
                    dispatchFallbackScroll(backend, action.x, action.y, action.vDelta)
                }
            }
        }
    }

    private fun dispatchFallbackScroll(backend: InputBackend, x: Float, y: Float, vDelta: Float) {
        pendingFallbackScrollV += vDelta
        val nowMs = SystemClock.uptimeMillis()
        if (abs(pendingFallbackScrollV) < FALLBACK_SCROLL_THRESHOLD) return
        if (nowMs - lastFallbackScrollMs < FALLBACK_SCROLL_MIN_INTERVAL_MS) return

        val swipeDistance = (pendingFallbackScrollV * FALLBACK_SCROLL_PX_PER_UNIT).coerceIn(-420f, 420f)
        pendingFallbackScrollV = 0f
        lastFallbackScrollMs = nowMs

        val startY = y.coerceAtLeast(1f)
        val endY = (startY + swipeDistance).coerceAtLeast(1f)
        backend.fallbackSwipe(x.coerceAtLeast(1f), startY, x.coerceAtLeast(1f), endY, FALLBACK_SCROLL_DURATION_MS)
    }

    private fun shapeForHoverContext(context: HoverContext): CursorShape = when (context) {
        HoverContext.DEFAULT -> CursorShape.ARROW
        HoverContext.CLICKABLE -> CursorShape.HAND_POINTER
        HoverContext.DRAGGABLE_CONTENT -> CursorShape.ARROW
        HoverContext.TRANSFORM_HANDLE -> CursorShape.FREE_TRANSFORM
        HoverContext.TEXT_INPUT -> CursorShape.TEXT_IBEAM
    }

    private companion object {
        const val PASS_THROUGH_CLICK_MS = 110L
        const val FALLBACK_SCROLL_THRESHOLD = 0.8f
        const val FALLBACK_SCROLL_MIN_INTERVAL_MS = 90L
        const val FALLBACK_SCROLL_PX_PER_UNIT = 72f
        const val FALLBACK_SCROLL_DURATION_MS = 120L
    }
}
