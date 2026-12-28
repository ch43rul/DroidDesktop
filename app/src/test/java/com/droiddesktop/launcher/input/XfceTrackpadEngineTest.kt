package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class XfceTrackpadEngineTest {

    private fun createEngine(
        width: Int = 1920,
        height: Int = 1080,
        edgeStripPx: Float = 60f,
        tapSlopPx: Float = 18f
    ): XfceTrackpadEngine {
        return XfceTrackpadEngine().apply {
            setDisplaySize(width, height)
            setEdgeScrollStripPx(edgeStripPx)
            setTapSlopPx(tapSlopPx)
            setCursorPosition(500f, 500f)
        }
    }

    @Test
    fun physics_nonlinearScalingAndNoNanOnZeroOrNegativeDt() {
        val physicsSlow = XfcePointerPhysics(sensitivity = 1.35f, acceleration = 1.25f)
        val physicsFast = XfcePointerPhysics(sensitivity = 1.35f, acceleration = 1.25f)

        val (slowDx, slowDy) = physicsSlow.computeDelta(rawDx = 1f, rawDy = 0f, dtMs = 16L)
        val (fastDx, fastDy) = physicsFast.computeDelta(rawDx = 40f, rawDy = 0f, dtMs = 16L)

        assertTrue("Slow delta should remain pixel-precise (> 0)", slowDx >= 1f)
        assertEquals(0f, slowDy, 0.001f)
        assertEquals(0f, fastDy, 0.001f)

        val slowGain = slowDx / 1f
        val fastGain = fastDx / 40f
        assertTrue(
            "Fast sweep effective gain ($fastGain) must exceed slow gain ($slowGain)",
            fastGain > slowGain * 2f
        )

        val (zeroDtDx, zeroDtDy) = physicsFast.computeDelta(5f, -5f, 0L)
        val (negDtDx, negDtDy) = physicsFast.computeDelta(5f, -5f, -12L)
        val (nanDx, nanDy) = physicsFast.computeDelta(Float.NaN, Float.POSITIVE_INFINITY, 16L)
        assertTrue(zeroDtDx.isFinite() && zeroDtDy.isFinite())
        assertTrue(negDtDx.isFinite() && negDtDy.isFinite())
        assertEquals(0f, nanDx, 0.0f)
        assertEquals(0f, nanDy, 0.0f)
    }

    @Test
    fun physics_preservesSubPixelRemainderAndResetsCleanly() {
        val physics = XfcePointerPhysics(sensitivity = 1.0f, acceleration = 0.0f)

        val d1 = physics.computeDelta(0.4f, 0f, 16L).first
        val d2 = physics.computeDelta(0.4f, 0f, 16L).first
        val d3 = physics.computeDelta(0.4f, 0f, 16L).first

        assertEquals(0f, d1, 0.001f)
        assertEquals(0f, d2, 0.001f)
        assertEquals("Accumulated fractional deltas should emit 1px", 1f, d3, 0.001f)

        physics.resetRemainder()
        val afterReset = physics.computeDelta(0.4f, 0f, 16L).first
        assertEquals(0f, afterReset, 0.001f)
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
    fun engine_singleTapEmitsLeftClick() {
        val engine = createEngine()
        assertTrue(engine.onPointerDown(400f, 400f, 100L).isEmpty())
        assertTrue(engine.needsTick)

        val upActions = engine.onPointerUp(404f, 402f, 160L)
        assertFalse(engine.needsTick)
        assertEquals(
            listOf(
                TrackpadAction.CancelHold,
                TrackpadAction.LeftClick(500f, 500f)
            ),
            upActions
        )
    }

    @Test
    fun engine_stationary500msHoldShowsProgressAndFiresRightClick() {
        val engine = createEngine()
        engine.onPointerDown(400f, 400f, 1000L)

        assertTrue(engine.tick(1100L).isEmpty())
        assertTrue(engine.tick(1179L).isEmpty())

        // Sub-slop micro-jitter should NOT cancel hold timer.
        assertTrue(engine.onPointerMove(405f, 403f, 1175L).isEmpty())

        val pStart = engine.tick(1180L)
        assertEquals(1, pStart.size)
        assertEquals(0f, (pStart[0] as TrackpadAction.HoldProgress).progress, 0.001f)

        val pMid = engine.tick(1340L)
        assertEquals(1, pMid.size)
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
        assertFalse(engine.needsTick)

        // Jitter while finger remains down after right-click is ignored.
        assertTrue(engine.onPointerMove(450f, 450f, 1520L).isEmpty())
        // Releasing does NOT emit a stray LeftClick.
        assertTrue(engine.onPointerUp(450f, 450f, 1600L).isEmpty())
    }

    @Test
    fun engine_movePastSlopCancelsHoldAndMovesCursor() {
        val engine = createEngine(tapSlopPx = 18f)
        engine.onPointerDown(300f, 300f, 0L)

        val moveActions = engine.onPointerMove(330f, 300f, 20L)
        assertEquals(2, moveActions.size)
        assertEquals(TrackpadAction.CancelHold, moveActions[0])
        assertTrue(moveActions[1] is TrackpadAction.MoveCursor)
        assertTrue(engine.cursorX > 500f)
        assertFalse(engine.needsTick)

        // Subsequent tick past 500ms must NOT fire right click.
        assertTrue(engine.tick(700L).isEmpty())

        val nextMove = engine.onPointerMove(360f, 310f, 36L)
        assertEquals(1, nextMove.size)
        assertTrue(nextMove[0] is TrackpadAction.MoveCursor)

        assertTrue(engine.onPointerUp(360f, 310f, 50L).isEmpty())
    }

    @Test
    fun engine_doubleTapHoldMoveStartsHandGrabDrag() {
        val engine = createEngine()

        // First quick tap completed at 100ms.
        engine.onPointerDown(400f, 400f, 40L)
        engine.onPointerUp(400f, 400f, 100L)

        // Second touch within 250ms window.
        assertTrue(engine.onPointerDown(400f, 400f, 220L, HoverContext.DRAGGABLE_CONTENT).isEmpty())
        val dragActions = engine.onPointerMove(430f, 410f, 240L, HoverContext.DRAGGABLE_CONTENT)

        assertTrue(engine.isDragging)
        val dragStart = dragActions.first() as TrackpadAction.DragStart
        assertEquals(CursorShape.HAND_GRAB, dragStart.shape)
        assertEquals(220L, dragStart.downTimeMs)
        assertTrue(dragActions.any { it is TrackpadAction.DragMove })

        val moveMore = engine.onPointerMove(460f, 420f, 256L, HoverContext.DRAGGABLE_CONTENT)
        assertEquals(1, moveMore.size)
        val dm = moveMore[0] as TrackpadAction.DragMove
        assertEquals(CursorShape.HAND_GRAB, dm.shape)
        assertEquals(220L, dm.downTimeMs)

        val endActions = engine.onPointerUp(460f, 420f, 280L)
        assertFalse(engine.isDragging)
        assertEquals(1, endActions.size)
        assertTrue(endActions[0] is TrackpadAction.DragEnd)
    }

    @Test
    fun engine_doubleTapHoldOnTransformHandleUsesFreeTransformShape() {
        val engine = createEngine()

        engine.onPointerDown(400f, 400f, 0L, HoverContext.TRANSFORM_HANDLE)
        engine.onPointerUp(400f, 400f, 60L)

        engine.onPointerDown(400f, 400f, 180L, HoverContext.TRANSFORM_HANDLE)
        val promoted = engine.tick(300L, HoverContext.TRANSFORM_HANDLE)

        assertTrue(engine.isDragging)
        assertEquals(1, promoted.size)
        val dragStart = promoted[0] as TrackpadAction.DragStart
        assertEquals(CursorShape.FREE_TRANSFORM, dragStart.shape)
        assertEquals(180L, dragStart.downTimeMs)

        val end = engine.onPointerCancel()
        assertFalse(engine.isDragging)
        assertEquals(1, end.size)
        assertTrue(end[0] is TrackpadAction.DragEnd)
    }

    @Test
    fun engine_doubleTapReleasedQuicklyEmitsLeftClickAndLateTapDoesNotDrag() {
        val engine = createEngine()

        // Quick double tap -> LeftClick.
        engine.onPointerDown(400f, 400f, 0L)
        engine.onPointerUp(400f, 400f, 50L)
        engine.onPointerDown(400f, 400f, 150L)
        val secondUp = engine.onPointerUp(400f, 400f, 190L)
        assertEquals(listOf(TrackpadAction.LeftClick(500f, 500f)), secondUp)
        assertFalse(engine.isDragging)

        // Touch arriving outside 250ms window behaves as normal cursor move, not drag.
        engine.onPointerDown(400f, 400f, 500L)
        val moveActions = engine.onPointerMove(440f, 400f, 520L)
        assertFalse(engine.isDragging)
        assertTrue(moveActions.any { it is TrackpadAction.MoveCursor })
    }

    @Test
    fun engine_rightEdgeStripScrollsVerticallyWithoutMovingCursor() {
        val engine = createEngine(width = 1920, height = 1080, edgeStripPx = 60f)
        engine.setCursorPosition(700f, 400f)

        // Touch lands inside right-edge strip (x >= 1860).
        assertTrue(engine.onPointerDown(1890f, 600f, 0L).isEmpty())

        val scrollUp = engine.onPointerMove(1890f, 500f, 16L)
        val scrollDown = engine.onPointerMove(1890f, 580f, 32L)

        assertEquals(1, scrollUp.size)
        assertEquals(1, scrollDown.size)

        val s1 = scrollUp[0] as TrackpadAction.Scroll
        val s2 = scrollDown[0] as TrackpadAction.Scroll

        assertTrue("Vertical scroll delta must be non-zero", abs(s1.vDelta) > 0f)
        assertTrue("Up and down swipes must produce opposite scroll signs", s1.vDelta * s2.vDelta < 0f)
        assertEquals(700f, engine.cursorX, 0.001f)
        assertEquals(400f, engine.cursorY, 0.001f)
        assertEquals(700f, s1.x, 0.001f)
        assertEquals(400f, s1.y, 0.001f)

        assertTrue(engine.onPointerUp(1890f, 580f, 48L).isEmpty())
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
}
