package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class XfceTrackpadEngineTest {

    private fun createEngine(
        width: Int = 1920,
        height: Int = 1080,
        edgeStripPx: Float = 64f,
        density: Float = 2f,
        touchSlopPx: Float = 16f
    ): XfceTrackpadEngine {
        return XfceTrackpadEngine().apply {
            setDisplaySize(width, height)
            setDensityAndTouchSlop(density, touchSlopPx)
            setEdgeScrollStripPx(edgeStripPx)
            setCursorPosition(500f, 500f)
        }
    }

    @Test
    fun physics_canvaLiteCurveDefaultsAndFiniteGuards() {
        val physics = XfcePointerPhysics()
        assertEquals(1.45f, physics.sensitivity, 0.001f)
        assertEquals(1.1f, physics.accelerationPower, 0.001f)

        // dist < 0.01 returns zero.
        assertEquals(0f to 0f, physics.computeDelta(0.005f, 0.005f, 16L))
        assertEquals(0f to 0f, physics.computeDelta(Float.NaN, Float.POSITIVE_INFINITY, 16L))

        val slow = XfcePointerPhysics(sensitivity = 1.45f, accelerationPower = 1.1f)
        val fast = XfcePointerPhysics(sensitivity = 1.45f, accelerationPower = 1.1f)
        val (slowDx, slowDy) = slow.computeDelta(1f, 0f, 16L)
        val (fastDx, fastDy) = fast.computeDelta(40f, 0f, 16L)

        // Slow: (1 + (1/24)^1.1) * 1.45 ~= 1.49 -> truncates to 1f.
        // Fast: (1 + 1.25^1.1) * 1.45 ~= 3.303 -> 40 * 3.303 = 132.1 -> 132f.
        val expectedFast = kotlin.math.truncate(40f * (1.0f + 1.25f.pow(1.1f)) * 1.45f)
        assertEquals(1f, slowDx, 0.001f)
        assertEquals(0f, slowDy, 0.001f)
        assertEquals(expectedFast, fastDx, 0.001f)
        assertEquals(0f, fastDy, 0.001f)
        assertTrue(fastDx / 40f > (slowDx / 1f) * 2f)

        // setAcceleration scales exponent cleanly within 0.8f..1.6f.
        physics.setAcceleration(0.5f)
        assertEquals(0.8f, physics.accelerationPower, 0.001f)
        physics.setAcceleration(3.0f)
        assertEquals(1.6f, physics.accelerationPower, 0.001f)
        physics.setAcceleration(Float.NaN)
        assertEquals(1.1f, physics.accelerationPower, 0.001f)
        assertEquals(0f, fast.computeDelta(0f, 0f, 0L).first, 0.001f)
        assertTrue(fast.computeDelta(5f, -5f, -10L).first.isFinite())
    }

    @Test
    fun physics_preservesSubPixelRemainderAndResetsCleanly() {
        val physics = XfcePointerPhysics(sensitivity = 1.0f, accelerationPower = 1.1f)
        val d1 = physics.computeDelta(0.4f, 0f, 16L).first
        val d2 = physics.computeDelta(0.4f, 0f, 16L).first
        val d3 = physics.computeDelta(0.4f, 0f, 16L).first

        assertEquals(0f, d1, 0.001f)
        assertEquals(0f, d2, 0.001f)
        assertEquals("Accumulated fractional deltas should emit 1px", 1f, d3, 0.001f)

        physics.resetRemainder()
        assertEquals(0f, physics.computeDelta(0.4f, 0f, 16L).first, 0.001f)
    }

    @Test
    fun engine_clampsCursorToDisplayBounds() {
        val engine = createEngine(width = 1200, height = 800)
        engine.setCursorPosition(1190f, 790f)

        engine.onPointerDown(200f, 200f, 0L)
        engine.onPointerMove(1000f, 1000f, 16L)

        assertEquals(1199f, engine.cursorX, 0.001f)
        assertEquals(799f, engine.cursorY, 0.001f)

        engine.onPointerMove(-1500f, -1500f, 32L)
        assertEquals(0f, engine.cursorX, 0.001f)
        assertEquals(0f, engine.cursorY, 0.001f)
    }

    @Test
    fun engine_singleTapWaitsSingleTapWindowBeforeLeftClick() {
        val engine = createEngine()
        assertTrue(engine.onPointerDown(400f, 400f, 100L).isEmpty())
        assertTrue(engine.needsTick)

        val upActions = engine.onPointerUp(404f, 402f, 160L)
        assertTrue("Single tap waits for double-tap window", upActions.isEmpty())
        assertTrue("needsTick must stay true during single-tap window", engine.needsTick)

        val windowMs = XfceTrackpadEngine.SINGLE_TAP_DOUBLE_WINDOW_MS
        assertEquals(125L, windowMs)
        assertTrue(engine.tick(160L + windowMs - 1L).isEmpty())
        assertTrue(engine.needsTick)

        val fired = engine.tick(160L + windowMs)
        assertEquals(listOf(TrackpadAction.LeftClick(500f, 500f)), fired)
        assertFalse(engine.needsTick)
    }

    @Test
    fun engine_quickTapAcceptsLargerQuickTapSlop() {
        val engine = createEngine(density = 2f, touchSlopPx = 16f)
        // tapSlop = max(25.6, 26) = 26f; quickTapSlop = max(32, 36) = 36f.
        engine.onPointerDown(400f, 400f, 0L)
        engine.onPointerMove(428f, 400f, 40L) // dist = 28f (between tapSlop and quickTapSlop)
        val up = engine.onPointerUp(428f, 400f, 120L) // duration = 120ms <= 160ms
        assertTrue(up.isEmpty())
        assertTrue(engine.needsTick)

        val fired = engine.tick(120L + XfceTrackpadEngine.SINGLE_TAP_DOUBLE_WINDOW_MS)
        assertEquals(1, fired.size)
        assertTrue(fired[0] is TrackpadAction.LeftClick)
    }

    @Test
    fun engine_doubleTapWithinWindowEmitsDoubleClickWithoutLeftClick() {
        val engine = createEngine()
        engine.onPointerDown(400f, 400f, 0L)
        assertTrue(engine.onPointerUp(400f, 400f, 50L).isEmpty())
        assertTrue(engine.needsTick)

        // Second tap lands 90ms after first lift (within SINGLE_TAP_DOUBLE_WINDOW_MS = 125ms).
        assertTrue(engine.onPointerDown(402f, 400f, 140L).isEmpty())
        assertTrue("needsTick must be true for tap-and-a-half 135ms engage timer", engine.needsTick)

        val secondUp = engine.onPointerUp(402f, 400f, 200L)
        assertEquals(listOf(TrackpadAction.DoubleClick(500f, 500f)), secondUp)
        assertFalse(engine.isDragging)
        assertFalse(engine.needsTick)
        assertTrue(engine.tick(400L).isEmpty())
    }

    @Test
    fun engine_tapAndHalfDragViaSlideWithin440msEmitsHandGrabDrag() {
        val engine = createEngine(density = 2f, touchSlopPx = 16f)
        // tapAndHalfDragSlop = 16f * 0.45f = 7.2f.

        // First quick tap lifts at 60ms.
        engine.onPointerDown(400f, 400f, 10L)
        engine.onPointerUp(400f, 400f, 60L)

        // Single-tap window fires LeftClick after SINGLE_TAP_DOUBLE_WINDOW_MS.
        assertEquals(
            listOf(TrackpadAction.LeftClick(500f, 500f)),
            engine.tick(60L + XfceTrackpadEngine.SINGLE_TAP_DOUBLE_WINDOW_MS)
        )

        // Second touch lands at 300ms (240ms after first lift, inside 440ms arm window).
        assertTrue(engine.onPointerDown(400f, 400f, 300L, HoverContext.DRAGGABLE_CONTENT).isEmpty())
        assertTrue(engine.needsTick)

        // Sub-slop movement does not start drag yet.
        assertTrue(engine.onPointerMove(405f, 400f, 310L, HoverContext.DRAGGABLE_CONTENT).isEmpty())
        assertFalse(engine.isDragging)

        // Moving >= 7.2px engages DRAGGING immediately.
        val dragActions = engine.onPointerMove(409f, 400f, 320L, HoverContext.DRAGGABLE_CONTENT)
        assertTrue(engine.isDragging)
        val dragStart = dragActions.first() as TrackpadAction.DragStart
        assertEquals(CursorShape.HAND_GRAB, dragStart.shape)
        assertEquals(300L, dragStart.downTimeMs)
        assertTrue(dragActions.any { it is TrackpadAction.DragMove })

        val moveMore = engine.onPointerMove(440f, 412f, 336L, HoverContext.DRAGGABLE_CONTENT)
        assertEquals(1, moveMore.size)
        val dm = moveMore[0] as TrackpadAction.DragMove
        assertEquals(CursorShape.HAND_GRAB, dm.shape)
        assertEquals(300L, dm.downTimeMs)

        val endActions = engine.onPointerUp(440f, 412f, 360L)
        assertFalse(engine.isDragging)
        assertEquals(1, endActions.size)
        assertTrue(endActions[0] is TrackpadAction.DragEnd)
    }

    @Test
    fun engine_tapAndHalfDragVia135msHoldUsesFreeTransformOnHandle() {
        val engine = createEngine()

        engine.onPointerDown(400f, 400f, 0L, HoverContext.TRANSFORM_HANDLE)
        engine.onPointerUp(400f, 400f, 60L)

        engine.onPointerDown(400f, 400f, 180L, HoverContext.TRANSFORM_HANDLE)
        assertTrue(engine.needsTick)
        assertTrue(engine.tick(314L, HoverContext.TRANSFORM_HANDLE).isEmpty())
        assertFalse(engine.isDragging)

        val promoted = engine.tick(315L, HoverContext.TRANSFORM_HANDLE)
        assertTrue(engine.isDragging)
        assertEquals(1, promoted.size)
        val dragStart = promoted[0] as TrackpadAction.DragStart
        assertEquals(CursorShape.FREE_TRANSFORM, dragStart.shape)
        assertEquals(180L, dragStart.downTimeMs)

        val end = engine.onPointerCancel()
        assertFalse(engine.isDragging)
        assertEquals(listOf(TrackpadAction.DragEnd(500f, 500f, 180L)), end)
    }

    @Test
    fun engine_tapAndHalfQuickLiftAfterSingleClickEmitsLeftClick() {
        val engine = createEngine()

        engine.onPointerDown(400f, 400f, 0L)
        engine.onPointerUp(400f, 400f, 50L)
        assertEquals(
            listOf(TrackpadAction.LeftClick(500f, 500f)),
            engine.tick(50L + XfceTrackpadEngine.SINGLE_TAP_DOUBLE_WINDOW_MS)
        )

        // Inside 440ms arm window (250 - 50 = 200ms), lifted before 135ms without dragging -> LeftClick.
        engine.onPointerDown(400f, 400f, 250L)
        val lift = engine.onPointerUp(400f, 400f, 300L)
        assertEquals(listOf(TrackpadAction.LeftClick(500f, 500f)), lift)
        assertFalse(engine.isDragging)
    }

    @Test
    fun engine_stationary500msHoldShowsProgressAndFiresHoldRightClick() {
        val engine = createEngine()
        engine.onPointerDown(400f, 400f, 1000L)

        assertTrue(engine.tick(1100L).isEmpty())
        assertTrue(engine.tick(1179L).isEmpty())

        // Sub-moveSlop jitter (moveSlop = 11.2f) should NOT cancel hold timer.
        assertTrue(engine.onPointerMove(405f, 403f, 1175L).isEmpty())

        val pStart = engine.tick(1180L)
        assertEquals(0f, (pStart[0] as TrackpadAction.HoldProgress).progress, 0.001f)

        val pMid = engine.tick(1340L)
        assertEquals(0.5f, (pMid[0] as TrackpadAction.HoldProgress).progress, 0.01f)

        val fired = engine.tick(1500L)
        assertEquals(
            listOf(
                TrackpadAction.HoldProgress(1f),
                TrackpadAction.CancelHold,
                TrackpadAction.RightClick(500f, 500f)
            ),
            fired
        )
        assertTrue(engine.lastRightClickWasHold)
        assertFalse(engine.needsTick)

        assertTrue(engine.onPointerMove(450f, 450f, 1520L).isEmpty())
        assertTrue(engine.onPointerUp(450f, 450f, 1600L).isEmpty())
    }

    @Test
    fun engine_movePastMoveSlopCancelsHoldAndMovesCursor() {
        val engine = createEngine(density = 2f, touchSlopPx = 16f)
        // moveSlop = 11.2f.
        engine.onPointerDown(300f, 300f, 0L)

        val moveActions = engine.onPointerMove(330f, 300f, 20L)
        assertEquals(2, moveActions.size)
        assertEquals(TrackpadAction.CancelHold, moveActions[0])
        assertTrue(moveActions[1] is TrackpadAction.MoveCursor)
        assertTrue(engine.cursorX > 500f)
        assertFalse(engine.needsTick)

        assertTrue(engine.tick(700L).isEmpty())

        val nextMove = engine.onPointerMove(360f, 310f, 36L)
        assertEquals(1, nextMove.size)
        assertTrue(nextMove[0] is TrackpadAction.MoveCursor)

        // Total distance 60.8f > quickTapSlop 36f -> no tap emitted on release.
        assertTrue(engine.onPointerUp(360f, 310f, 50L).isEmpty())
    }

    @Test
    fun engine_twoFingerTapEmitsInstantRightClickWithoutHoldFlag() {
        val engine = createEngine()
        engine.onPointerDown(400f, 400f, 100L)
        assertTrue(engine.onSecondaryPointerDown(120L).isEmpty())
        assertFalse(engine.needsTick)

        val secondaryUp = engine.onSecondaryPointerUp(210L)
        assertEquals(listOf(TrackpadAction.RightClick(500f, 500f)), secondaryUp)
        assertFalse(engine.lastRightClickWasHold)

        // Final finger release does not duplicate RightClick or emit LeftClick.
        assertTrue(engine.onPointerUp(400f, 400f, 230L).isEmpty())
    }

    @Test
    fun engine_twoFingerTapTooSlowDoesNotEmitRightClick() {
        val engine = createEngine()
        engine.onPointerDown(400f, 400f, 0L)
        engine.onSecondaryPointerDown(20L)
        assertTrue(engine.onSecondaryPointerUp(350L).isEmpty())
        assertTrue(engine.onPointerUp(400f, 400f, 370L).isEmpty())
    }

    @Test
    fun engine_twoFingerSlideEmits2DScrollAndSuppressesRightClick() {
        val engine = createEngine(density = 2f, touchSlopPx = 16f)
        // scrollScale = 1f / (12f * 2f) = 1f / 24f; twoFingerScrollSlop = 12f.
        engine.setCursorPosition(600f, 450f)

        engine.onPointerDown(400f, 400f, 0L)
        engine.onSecondaryPointerDown(15L)

        // Tiny sub-slop jitter does not scroll yet.
        assertTrue(engine.onTwoFingerMove(3f, 4f).isEmpty())
        assertFalse(engine.isTwoFingerScrolling)

        // Exceeds slop (accum = (15, 24), dist = 28.3f > 12f).
        val first = engine.onTwoFingerMove(12f, 20f)
        assertTrue(engine.isTwoFingerScrolling)
        assertEquals(1, first.size)
        val s1 = first[0] as TrackpadAction.Scroll
        assertEquals(600f, s1.x, 0.001f)
        assertEquals(450f, s1.y, 0.001f)
        assertEquals(24f / 24f, s1.vDelta, 0.001f)
        assertEquals(15f / 24f, s1.hDelta, 0.001f)

        val second = engine.onTwoFingerMove(-6f, -12f)
        assertEquals(1, second.size)
        val s2 = second[0] as TrackpadAction.Scroll
        assertEquals(-12f / 24f, s2.vDelta, 0.001f)
        assertEquals(-6f / 24f, s2.hDelta, 0.001f)

        // Cursor position must remain stationary during 2-finger scroll.
        assertEquals(600f, engine.cursorX, 0.001f)
        assertEquals(450f, engine.cursorY, 0.001f)

        // Releasing after scroll must NOT emit RightClick.
        assertTrue(engine.onSecondaryPointerUp(100L).isEmpty())
        assertTrue(engine.onPointerUp(400f, 400f, 120L).isEmpty())
    }

    @Test
    fun engine_threeFingerTapEmitsThreeFingerTapOnce() {
        val engine = createEngine()
        engine.onPointerDown(300f, 300f, 100L)
        engine.onSecondaryPointerDown(115L)
        engine.onThirdPointerDown(130L)

        val thirdUp = engine.onThirdPointerUp(220L)
        assertEquals(listOf(TrackpadAction.ThreeFingerTap), thirdUp)
        assertTrue(engine.onSecondaryPointerUp(235L).isEmpty())
        assertTrue(engine.onPointerUp(300f, 300f, 250L).isEmpty())
    }

    @Test
    fun engine_rightEdgeStripScrollsVerticallyWithoutMovingCursor() {
        val engine = createEngine(width = 1920, height = 1080, edgeStripPx = 64f, density = 2f)
        engine.setCursorPosition(700f, 400f)

        // Touch lands inside right-edge strip (x >= 1856).
        assertTrue(engine.onPointerDown(1890f, 600f, 0L).isEmpty())
        assertTrue(engine.isEdgeScrolling)

        val scrollUp = engine.onPointerMove(1890f, 500f, 16L)
        val scrollDown = engine.onPointerMove(1890f, 580f, 32L)

        assertEquals(1, scrollUp.size)
        assertEquals(1, scrollDown.size)

        val s1 = scrollUp[0] as TrackpadAction.Scroll
        val s2 = scrollDown[0] as TrackpadAction.Scroll

        assertTrue("Vertical scroll delta must be non-zero", abs(s1.vDelta) > 0f)
        assertEquals(0f, s1.hDelta, 0.001f)
        assertEquals(0f, s2.hDelta, 0.001f)
        assertTrue("Up and down swipes must produce opposite scroll signs", s1.vDelta * s2.vDelta < 0f)
        assertEquals(700f, engine.cursorX, 0.001f)
        assertEquals(400f, engine.cursorY, 0.001f)
        assertEquals(700f, s1.x, 0.001f)
        assertEquals(400f, s1.y, 0.001f)

        assertTrue(engine.onPointerUp(1890f, 580f, 48L).isEmpty())
        assertFalse(engine.isEdgeScrolling)
    }

    @Test
    fun engine_setEdgeScrollRightEdgePxUsesSafeEdgeAndSanitizesInvalidValues() {
        val engine = createEngine(width = 1920, height = 1080, edgeStripPx = 64f, density = 2f)
        engine.setCursorPosition(700f, 400f)

        // With safe right edge at 1860f and strip width 64f, edge strip starts at x = 1796f.
        engine.setEdgeScrollRightEdgePx(1860f)

        assertTrue(engine.onPointerDown(1790f, 500f, 0L).isEmpty())
        assertFalse("x left of safe strip must not enter edge scrolling", engine.isEdgeScrolling)
        engine.onPointerUp(1790f, 500f, 20L)

        assertTrue(engine.onPointerDown(1800f, 500f, 40L).isEmpty())
        assertTrue("x inside safe strip must enter edge scrolling", engine.isEdgeScrolling)
        val scroll = engine.onPointerMove(1800f, 440f, 56L)
        assertEquals(1, scroll.size)
        assertTrue(scroll[0] is TrackpadAction.Scroll)
        assertEquals(700f, engine.cursorX, 0.001f)
        assertEquals(400f, engine.cursorY, 0.001f)
        engine.onPointerUp(1800f, 440f, 72L)

        // Invalid values and null fall back to displayWidth (strip starts at 1856f).
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, -10f, null)) {
            engine.setEdgeScrollRightEdgePx(invalid)
            engine.onPointerDown(1800f, 500f, 100L)
            assertFalse("invalid=$invalid must fall back to displayWidth", engine.isEdgeScrolling)
            engine.onPointerUp(1800f, 500f, 120L)
        }

        engine.onPointerDown(1860f, 500f, 140L)
        assertTrue(engine.isEdgeScrolling)
        engine.onPointerUp(1860f, 500f, 160L)
    }

    @Test
    fun engine_floatingKeyboardBoundsDelegatesDirectTouch() {
        val engine = createEngine()
        engine.setFloatingKeyboardBounds(PixelRect(left = 100, top = 700, right = 900, bottom = 1020))

        val down = engine.onPointerDown(450f, 820f, 0L)
        val move = engine.onPointerMove(470f, 825f, 16L)
        val up = engine.onPointerUp(470f, 825f, 40L)

        assertEquals(listOf(TrackpadAction.DelegateDirectTouch), down)
        assertEquals(listOf(TrackpadAction.DelegateDirectTouch), move)
        assertTrue(up.isEmpty())
        assertEquals(500f, engine.cursorX, 0.001f)
        assertEquals(500f, engine.cursorY, 0.001f)

        // Touch outside keyboard bounds resumes normal trackpad behavior.
        assertTrue(engine.onPointerDown(200f, 200f, 100L).isEmpty())
        assertTrue(engine.onPointerMove(260f, 200f, 116L).any { it is TrackpadAction.MoveCursor })
    }

    @Test
    fun engine_cancelDuringHoldEmitsCancelHold() {
        val engine = createEngine()
        engine.onPointerDown(400f, 400f, 0L)
        engine.tick(250L)

        val cancelled = engine.onPointerCancel()
        assertEquals(listOf(TrackpadAction.CancelHold), cancelled)
        assertFalse(engine.needsTick)
    }

    @Test
    fun hitTestRegistry_respectsZLayerAndPrefixUnregister() {
        val registry = OverlayHitTestRegistry()
        registry.register(OverlayHitTarget("desktop:bg", PixelRect(0, 0, 1920, 1080), zLayer = 0))
        registry.register(OverlayHitTarget("win:1:bar", PixelRect(100, 100, 600, 160), zLayer = 2))
        registry.register(OverlayHitTarget("menu:item:1", PixelRect(120, 110, 300, 150), zLayer = 5))

        assertEquals("menu:item:1", registry.hitTest(150f, 125f)?.id)
        assertEquals("win:1:bar", registry.hitTest(400f, 125f)?.id)
        assertEquals("desktop:bg", registry.hitTest(900f, 500f)?.id)

        registry.unregisterByPrefix("menu:")
        assertEquals("win:1:bar", registry.hitTest(150f, 125f)?.id)

        registry.clear()
        assertNull(registry.hitTest(150f, 125f))
        assertNotNull("Registry should remain usable after clear", registry.apply {
            register(OverlayHitTarget("taskbar:start", PixelRect(0, 1000, 120, 1080), zLayer = 3))
        }.hitTest(50f, 1040f))
    }

    @Test
    fun inputBridge_syncCursorPositionUpdatesCoordsWithoutShowingCursorAndIgnoresInvalidValues() {
        val bridge = InputInjectionBridge(hitTestRegistry = OverlayHitTestRegistry())
        assertEquals(0f, bridge.cursorUiState.value.x, 0.001f)
        assertEquals(0f, bridge.cursorUiState.value.y, 0.001f)
        assertFalse(bridge.cursorUiState.value.visible)

        bridge.syncCursorPosition(540f, 1200f)
        assertEquals(540f, bridge.cursorUiState.value.x, 0.001f)
        assertEquals(1200f, bridge.cursorUiState.value.y, 0.001f)
        assertFalse(bridge.cursorUiState.value.visible)

        bridge.syncCursorPosition(Float.NaN, 100f)
        assertEquals(540f, bridge.cursorUiState.value.x, 0.001f)
        assertEquals(1200f, bridge.cursorUiState.value.y, 0.001f)
        assertFalse(bridge.cursorUiState.value.visible)

        bridge.syncCursorPosition(200f, Float.POSITIVE_INFINITY)
        assertEquals(540f, bridge.cursorUiState.value.x, 0.001f)
        assertEquals(1200f, bridge.cursorUiState.value.y, 0.001f)
        assertFalse(bridge.cursorUiState.value.visible)

        bridge.syncCursorPosition(-25f, -10f)
        assertEquals(0f, bridge.cursorUiState.value.x, 0.001f)
        assertEquals(0f, bridge.cursorUiState.value.y, 0.001f)
        assertFalse(bridge.cursorUiState.value.visible)
    }

    @Test
    fun inputBridge_onUnroutedClickConsumesClickWithoutForwardingToBackend() {
        var primaryClicks = 0
        var doubleClicks = 0
        var secondaryClicks = 0
        var lastClickCoords: Pair<Float, Float>? = null
        var consumeUnrouted = true
        var callbackCoords: Pair<Float, Float>? = null

        val backend = object : InputBackend {
            override val isDaemonReady: Boolean = true
            override fun injectHover(x: Float, y: Float) = Unit
            override fun injectPrimaryClick(x: Float, y: Float) {
                primaryClicks++
                lastClickCoords = x to y
            }
            override fun injectDoubleClick(x: Float, y: Float) {
                doubleClicks++
            }
            override fun injectSecondaryClick(x: Float, y: Float) {
                secondaryClicks++
            }
            override fun injectDrag(action: Int, x: Float, y: Float, downTimeMs: Long) = Unit
            override fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float) = Unit
        }

        val bridge = InputInjectionBridge(
            hitTestRegistry = OverlayHitTestRegistry(),
            backend = backend,
            onUnroutedClick = { x, y ->
                callbackCoords = x to y
                consumeUnrouted
            }
        )

        bridge.dispatch(TrackpadAction.LeftClick(320f, 640f))
        bridge.dispatch(TrackpadAction.DoubleClick(320f, 640f))
        bridge.dispatch(TrackpadAction.RightClick(320f, 640f))
        assertEquals(320f to 640f, callbackCoords)
        assertEquals(0, primaryClicks)
        assertEquals(0, doubleClicks)
        assertEquals(0, secondaryClicks)

        consumeUnrouted = false
        bridge.dispatch(TrackpadAction.LeftClick(410f, 510f))
        assertEquals(410f to 510f, callbackCoords)
        assertEquals(1, primaryClicks)
        assertEquals(410f to 510f, lastClickCoords)
    }

    @Test
    fun engine_resizeHoverContextsEmitDirectionalDoubleArrowDragShapes() {
        val cases = listOf(
            HoverContext.RESIZE_EW to CursorShape.RESIZE_EW,
            HoverContext.RESIZE_NS to CursorShape.RESIZE_NS,
            HoverContext.RESIZE_NWSE to CursorShape.RESIZE_NWSE,
            HoverContext.RESIZE_NESW to CursorShape.RESIZE_NESW
        )
        for ((hover, expectedShape) in cases) {
            val engine = createEngine()
            engine.onPointerDown(400f, 400f, 0L, hover)
            engine.onPointerUp(400f, 400f, 40L)
            engine.onPointerDown(400f, 400f, 160L, hover)
            val promoted = engine.tick(295L, hover)
            assertTrue("Expected DragStart for $hover", promoted.isNotEmpty())
            val start = promoted.first() as TrackpadAction.DragStart
            assertEquals(expectedShape, start.shape)
        }
    }

    @Test
    fun engine_clickableHoverContextEmitsLeftClickImmediatelyWithout125msWait() {
        val engine = createEngine()
        assertTrue(engine.onPointerDown(400f, 400f, 100L, HoverContext.CLICKABLE).isEmpty())
        val upActions = engine.onPointerUp(400f, 400f, 140L)
        assertEquals(1, upActions.size)
        assertTrue(upActions[0] is TrackpadAction.LeftClick)
        assertFalse(engine.needsTick)
    }
}
