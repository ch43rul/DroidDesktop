package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputInjectionBridgeTest {

    private class RecordingBackend(
        override val isDaemonReady: Boolean = true,
        override val requiresOverlayPassThrough: Boolean = true
    ) : InputBackend {
        val clicks = mutableListOf<Pair<Float, Float>>()
        val doubleClicks = mutableListOf<Pair<Float, Float>>()
        val rightClicks = mutableListOf<Pair<Float, Float>>()
        val scrolls = mutableListOf<Float>()
        val drags = mutableListOf<Triple<Int, Float, Float>>()
        val replayedDrags = mutableListOf<Pair<Pair<Float, Float>, Pair<Float, Float>>>()
        val passThroughSettles = mutableListOf<Long>()

        override fun injectHover(x: Float, y: Float) = Unit
        override fun injectPrimaryClick(x: Float, y: Float) { clicks.add(x to y) }
        override fun injectDoubleClick(x: Float, y: Float) { doubleClicks.add(x to y) }
        override fun injectSecondaryClick(x: Float, y: Float) { rightClicks.add(x to y) }
        override fun injectDrag(action: Int, x: Float, y: Float, downTimeMs: Long) { drags.add(Triple(action, x, y)) }
        override fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float) { scrolls.add(vDelta) }
        override fun performWithPassThrough(durationMs: Long, block: () -> Unit) {
            passThroughSettles.add(0L)
            block()
        }
        override fun performWithPassThrough(durationMs: Long, extraSettleMs: Long, block: () -> Unit) {
            passThroughSettles.add(extraSettleMs)
            block()
        }
        override fun replayInterpolatedDrag(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
            replayedDrags.add((startX to startY) to (endX to endY))
        }
    }

    @Test
    fun leftClickInsideOpenWindowInjectsToAppAndNeverHitsDesktopBehindIt() {
        val registry = OverlayHitTestRegistry()
        var bgClicked = false
        var iconClicked = false
        var focusedSwitched = false

        registry.register(
            OverlayHitTarget(
                id = "desktop:bg",
                rect = PixelRect(0, 0, 2400, 1080),
                zLayer = 0,
                onClick = { bgClicked = true }
            )
        )
        registry.register(
            OverlayHitTarget(
                id = "desktop:icon:yt",
                rect = PixelRect(120, 160, 260, 320),
                zLayer = 10,
                onClick = { iconClicked = true }
            )
        )
        registry.register(
            OverlayHitTarget(
                id = "window:content:yt",
                rect = PixelRect(100, 100, 1000, 900),
                zLayer = 20,
                hoverContext = HoverContext.DEFAULT,
                passThroughToApp = true,
                onBeforePassThroughAction = { isClick ->
                    focusedSwitched = isClick
                    false
                }
            )
        )

        val backend = RecordingBackend()
        val bridge = InputInjectionBridge(registry, backend)

        bridge.dispatch(TrackpadAction.LeftClick(180f, 220f))

        assertFalse(bgClicked)
        assertFalse(iconClicked)
        assertTrue(focusedSwitched)
        assertEquals(listOf(180f to 220f), backend.clicks)
        assertEquals(listOf(0L), backend.passThroughSettles)
    }

    @Test
    fun clickingExposedDesktopIconOutsideWindowOpensIconWithoutInjecting() {
        val registry = OverlayHitTestRegistry()
        var iconClicked = false

        registry.register(
            OverlayHitTarget(
                id = "desktop:icon:settings",
                rect = PixelRect(1200, 200, 1340, 360),
                zLayer = 10,
                onClick = { iconClicked = true }
            )
        )
        registry.register(
            OverlayHitTarget(
                id = "window:content:yt",
                rect = PixelRect(100, 100, 1000, 900),
                zLayer = 20,
                passThroughToApp = true
            )
        )

        val backend = RecordingBackend()
        val bridge = InputInjectionBridge(registry, backend)

        bridge.dispatch(TrackpadAction.LeftClick(1250f, 250f))

        assertTrue(iconClicked)
        assertTrue(backend.clicks.isEmpty())
    }

    @Test
    fun multiLayerClickOnUnfocusedWindowFocusesItWithSettleDelayAndInjects() {
        val registry = OverlayHitTestRegistry()
        var focusedWindow = "gmail"
        val focusEvents = mutableListOf<String>()

        registry.register(
            OverlayHitTarget(
                id = "window:content:yt",
                rect = PixelRect(100, 100, 1200, 900),
                zLayer = 20,
                hoverContext = HoverContext.DEFAULT,
                passThroughToApp = true,
                onBeforePassThroughAction = { _ ->
                    if (focusedWindow != "yt") {
                        focusedWindow = "yt"
                        focusEvents.add("yt")
                        true
                    } else {
                        false
                    }
                }
            )
        )
        registry.register(
            OverlayHitTarget(
                id = "window:content:gmail",
                rect = PixelRect(600, 120, 1600, 880),
                zLayer = 24,
                hoverContext = HoverContext.DEFAULT,
                passThroughToApp = true,
                onBeforePassThroughAction = { _ ->
                    if (focusedWindow != "gmail") {
                        focusedWindow = "gmail"
                        focusEvents.add("gmail")
                        true
                    } else {
                        false
                    }
                }
            )
        )

        val backend = RecordingBackend()
        val bridge = InputInjectionBridge(registry, backend)

        // Click exposed YouTube region.
        bridge.dispatch(TrackpadAction.LeftClick(250f, 400f))
        assertEquals("yt", focusedWindow)
        assertEquals(listOf("yt"), focusEvents)
        assertEquals(listOf(250f to 400f), backend.clicks)
        assertEquals(listOf(45L), backend.passThroughSettles)

        // Click Gmail (currently unfocused after previous switch).
        bridge.dispatch(TrackpadAction.LeftClick(800f, 400f))
        assertEquals("gmail", focusedWindow)
        assertEquals(listOf("yt", "gmail"), focusEvents)
        assertEquals(listOf(45L, 45L), backend.passThroughSettles)

        // Click Gmail again (already focused -> 0ms extra settle).
        bridge.dispatch(TrackpadAction.LeftClick(850f, 420f))
        assertEquals(listOf(45L, 45L, 0L), backend.passThroughSettles)
    }

    @Test
    fun rightClickDoubleClickDragAndScrollInsideWindowRouteToBackend() {
        val registry = OverlayHitTestRegistry()
        var bgRightClicked = false
        var focusCalledOnDrag = false

        registry.register(
            OverlayHitTarget(
                id = "desktop:bg",
                rect = PixelRect(0, 0, 2400, 1080),
                zLayer = 0,
                onRightClick = { _, _ -> bgRightClicked = true }
            )
        )
        registry.register(
            OverlayHitTarget(
                id = "window:content:yt",
                rect = PixelRect(100, 100, 1000, 900),
                zLayer = 20,
                passThroughToApp = true,
                onBeforePassThroughAction = { isClick ->
                    if (!isClick) focusCalledOnDrag = true
                    false
                }
            )
        )

        val ptBackend = RecordingBackend(requiresOverlayPassThrough = true)
        val ptBridge = InputInjectionBridge(registry, ptBackend)

        ptBridge.dispatch(TrackpadAction.RightClick(300f, 300f))
        ptBridge.dispatch(TrackpadAction.DoubleClick(320f, 320f))
        ptBridge.dispatch(TrackpadAction.Scroll(320f, 320f, -2.5f, 0f))
        ptBridge.dispatch(TrackpadAction.DragStart(300f, 500f, 10L, CursorShape.ARROW))
        ptBridge.dispatch(TrackpadAction.DragMove(300f, 300f, 10L, CursorShape.ARROW))
        ptBridge.dispatch(TrackpadAction.DragEnd(300f, 250f, 10L))

        assertFalse(bgRightClicked)
        assertTrue(focusCalledOnDrag)
        assertEquals(listOf(300f to 300f), ptBackend.rightClicks)
        assertEquals(listOf(320f to 320f), ptBackend.doubleClicks)
        assertEquals(listOf(-2.5f), ptBackend.scrolls)
        assertEquals(listOf((300f to 500f) to (300f to 250f)), ptBackend.replayedDrags)

        // Also check direct OTG drag (requiresOverlayPassThrough = false).
        val otgBackend = RecordingBackend(requiresOverlayPassThrough = false)
        val otgBridge = InputInjectionBridge(registry, otgBackend)
        otgBridge.dispatch(TrackpadAction.DragStart(400f, 400f, 20L, CursorShape.ARROW))
        otgBridge.dispatch(TrackpadAction.DragMove(450f, 410f, 20L, CursorShape.ARROW))
        otgBridge.dispatch(TrackpadAction.DragEnd(480f, 420f, 20L))
        assertEquals(3, otgBackend.drags.size)
    }

    @Test
    fun openPopupDismissalInterceptsClickOverPassThroughWindow() {
        val registry = OverlayHitTestRegistry()
        var focusTriggered = false
        var dismissed = false

        registry.register(
            OverlayHitTarget(
                id = "window:content:yt",
                rect = PixelRect(100, 100, 1000, 900),
                zLayer = 20,
                passThroughToApp = true,
                onBeforePassThroughAction = {
                    focusTriggered = true
                    true
                }
            )
        )

        val backend = RecordingBackend()
        val bridge = InputInjectionBridge(
            hitTestRegistry = registry,
            backend = backend,
            onUnroutedClick = { _, _ ->
                dismissed = true
                true
            }
        )

        bridge.dispatch(TrackpadAction.LeftClick(300f, 300f))

        assertTrue(dismissed)
        assertFalse(focusTriggered)
        assertTrue(backend.clicks.isEmpty())
    }
}
