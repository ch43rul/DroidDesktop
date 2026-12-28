package com.droiddesktop.launcher.tiling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TilingLayoutEngineTest {

    private val landscape = LayoutConstraints(
        displayWidth = 2400,
        displayHeight = 1080,
        statusBarInsetPx = 48,
        taskbarReservedBottomPx = 108,
        titlebarHeightPx = 64,
        gapPx = 8,
        sidePaddingPx = 8
    )

    private val portrait = LayoutConstraints(
        displayWidth = 1080,
        displayHeight = 2400,
        statusBarInsetPx = 72,
        taskbarReservedBottomPx = 128,
        titlebarHeightPx = 64,
        gapPx = 8,
        sidePaddingPx = 8
    )

    private fun makeWindows(count: Int): List<ManagedWindow> =
        (1..count).map { i ->
            ManagedWindow(
                id = "app-$i",
                taskId = 100 + i,
                packageName = "com.example.app$i",
                className = "com.example.app$i.MainActivity",
                label = "App $i",
                lastFocusedMs = i * 1000L
            )
        }

    private fun assertSlotsValid(
        slots: List<TileSlot>,
        expectedCount: Int,
        constraints: LayoutConstraints
    ) {
        val usable = TilingLayoutEngine.computeUsableArea(constraints)
        assertEquals("Slot count mismatch", expectedCount, slots.size)

        for (slot in slots) {
            // Strictly inside usableArea (and strictly above reserved bottom taskbar).
            assertTrue("Left overflow: $slot vs $usable", slot.fullSlotRect.left >= usable.left)
            assertTrue("Top overflow: $slot vs $usable", slot.fullSlotRect.top >= usable.top)
            assertTrue("Right overflow: $slot vs $usable", slot.fullSlotRect.right <= usable.right)
            assertTrue("Bottom overflow: $slot vs $usable", slot.fullSlotRect.bottom <= usable.bottom)
            assertTrue(
                "Taskbar zone violated: ${slot.fullSlotRect.bottom} vs ${constraints.displayHeight - constraints.taskbarReservedBottomPx}",
                slot.fullSlotRect.bottom <= constraints.displayHeight - constraints.taskbarReservedBottomPx
            )

            // Zero overlap between titlebar and app content.
            assertEquals(
                "Titlebar bottom must equal content top",
                slot.titlebarRect.bottom,
                slot.appContentRect.top
            )
            assertEquals(
                "Titlebar height mismatch",
                constraints.titlebarHeightPx.coerceAtMost(slot.fullSlotRect.height),
                slot.titlebarRect.height
            )
            assertFalse(
                "Titlebar and content must not intersect",
                slot.titlebarRect.intersects(slot.appContentRect)
            )
            assertFalse("Slot rect empty: $slot", slot.fullSlotRect.isEmpty())
            assertFalse("Content rect empty: $slot", slot.appContentRect.isEmpty())
        }

        // Pairwise non-overlapping check.
        for (i in slots.indices) {
            for (j in i + 1 until slots.size) {
                assertFalse(
                    "Slots $i and $j overlap: ${slots[i].fullSlotRect} vs ${slots[j].fullSlotRect}",
                    slots[i].fullSlotRect.intersects(slots[j].fullSlotRect)
                )
            }
        }
    }

    @Test
    fun computeUsableArea_respectsInsetsAndGaps() {
        val landUsable = TilingLayoutEngine.computeUsableArea(landscape)
        assertEquals(8, landUsable.left)
        assertEquals(56, landUsable.top)
        assertEquals(2392, landUsable.right)
        assertEquals(964, landUsable.bottom)

        val portUsable = TilingLayoutEngine.computeUsableArea(portrait)
        assertEquals(8, portUsable.left)
        assertEquals(80, portUsable.top)
        assertEquals(1072, portUsable.right)
        assertEquals(2264, portUsable.bottom)
    }

    @Test
    fun computeSlots_emptyList_returnsEmpty() {
        val slots = TilingLayoutEngine.computeSlots(
            emptyList(),
            TilingLayoutMode.ADAPTIVE_MASTER_STACK,
            landscape
        )
        assertTrue(slots.isEmpty())
    }

    @Test
    fun adaptiveMasterStack_landscape_1to6Windows() {
        for (count in 1..6) {
            val slots = TilingLayoutEngine.computeSlots(
                makeWindows(count),
                TilingLayoutMode.ADAPTIVE_MASTER_STACK,
                landscape
            )
            assertSlotsValid(slots, count, landscape)
        }

        val usable = TilingLayoutEngine.computeUsableArea(landscape)

        // 2 windows: horizontal 50|50.
        val two = TilingLayoutEngine.computeSlots(makeWindows(2), TilingLayoutMode.ADAPTIVE_MASTER_STACK, landscape)
        assertEquals(usable.height, two[0].fullSlotRect.height)
        assertEquals(usable.height, two[1].fullSlotRect.height)
        assertTrue(two[0].fullSlotRect.right <= two[1].fullSlotRect.left)

        // 3 windows: Master left full height + 2 stacked right.
        val three = TilingLayoutEngine.computeSlots(makeWindows(3), TilingLayoutMode.ADAPTIVE_MASTER_STACK, landscape)
        assertEquals(usable.height, three[0].fullSlotRect.height)
        assertEquals(three[1].fullSlotRect.left, three[2].fullSlotRect.left)
        assertTrue(three[1].fullSlotRect.bottom <= three[2].fullSlotRect.top)

        // 4 windows: 2x2 grid.
        val four = TilingLayoutEngine.computeSlots(makeWindows(4), TilingLayoutMode.ADAPTIVE_MASTER_STACK, landscape)
        assertEquals(four[0].fullSlotRect.top, four[1].fullSlotRect.top)
        assertEquals(four[2].fullSlotRect.top, four[3].fullSlotRect.top)
        assertTrue(four[0].fullSlotRect.bottom <= four[2].fullSlotRect.top)

        // 5 windows: top 3 cols + bottom 2 cols.
        val five = TilingLayoutEngine.computeSlots(makeWindows(5), TilingLayoutMode.ADAPTIVE_MASTER_STACK, landscape)
        assertEquals(five[0].fullSlotRect.top, five[1].fullSlotRect.top)
        assertEquals(five[1].fullSlotRect.top, five[2].fullSlotRect.top)
        assertEquals(five[3].fullSlotRect.top, five[4].fullSlotRect.top)
        assertTrue(five[3].fullSlotRect.width > five[0].fullSlotRect.width)

        // 6 windows: 3x2 equal grid.
        val six = TilingLayoutEngine.computeSlots(makeWindows(6), TilingLayoutMode.ADAPTIVE_MASTER_STACK, landscape)
        assertEquals(six[0].fullSlotRect.top, six[1].fullSlotRect.top)
        assertEquals(six[1].fullSlotRect.top, six[2].fullSlotRect.top)
        assertEquals(six[3].fullSlotRect.top, six[4].fullSlotRect.top)
        assertEquals(six[4].fullSlotRect.top, six[5].fullSlotRect.top)
    }

    @Test
    fun adaptiveMasterStack_portrait_1to6Windows() {
        for (count in 1..6) {
            val slots = TilingLayoutEngine.computeSlots(
                makeWindows(count),
                TilingLayoutMode.ADAPTIVE_MASTER_STACK,
                portrait
            )
            assertSlotsValid(slots, count, portrait)
        }

        val usable = TilingLayoutEngine.computeUsableArea(portrait)

        // 2 windows: vertical 50/50.
        val two = TilingLayoutEngine.computeSlots(makeWindows(2), TilingLayoutMode.ADAPTIVE_MASTER_STACK, portrait)
        assertEquals(usable.width, two[0].fullSlotRect.width)
        assertEquals(usable.width, two[1].fullSlotRect.width)
        assertTrue(two[0].fullSlotRect.bottom <= two[1].fullSlotRect.top)

        // 3 windows: Master top full width + 2 bottom columns.
        val three = TilingLayoutEngine.computeSlots(makeWindows(3), TilingLayoutMode.ADAPTIVE_MASTER_STACK, portrait)
        assertEquals(usable.width, three[0].fullSlotRect.width)
        assertEquals(three[1].fullSlotRect.top, three[2].fullSlotRect.top)
        assertTrue(three[1].fullSlotRect.right <= three[2].fullSlotRect.left)

        // 5 windows: rows 2 + 2 + 1.
        val five = TilingLayoutEngine.computeSlots(makeWindows(5), TilingLayoutMode.ADAPTIVE_MASTER_STACK, portrait)
        assertEquals(five[0].fullSlotRect.top, five[1].fullSlotRect.top)
        assertEquals(five[2].fullSlotRect.top, five[3].fullSlotRect.top)
        assertEquals(usable.width, five[4].fullSlotRect.width)

        // 6 windows: 2x3 equal grid.
        val six = TilingLayoutEngine.computeSlots(makeWindows(6), TilingLayoutMode.ADAPTIVE_MASTER_STACK, portrait)
        assertEquals(six[0].fullSlotRect.top, six[1].fullSlotRect.top)
        assertEquals(six[2].fullSlotRect.top, six[3].fullSlotRect.top)
        assertEquals(six[4].fullSlotRect.top, six[5].fullSlotRect.top)
    }

    @Test
    fun equalColumns_landscapeAndPortrait_1to6Windows() {
        for (count in 1..6) {
            val landSlots = TilingLayoutEngine.computeSlots(
                makeWindows(count),
                TilingLayoutMode.EQUAL_COLUMNS,
                landscape
            )
            assertSlotsValid(landSlots, count, landscape)
            val landUsable = TilingLayoutEngine.computeUsableArea(landscape)
            landSlots.forEach { assertEquals(landUsable.height, it.fullSlotRect.height) }

            val portSlots = TilingLayoutEngine.computeSlots(
                makeWindows(count),
                TilingLayoutMode.EQUAL_COLUMNS,
                portrait
            )
            assertSlotsValid(portSlots, count, portrait)
            val portUsable = TilingLayoutEngine.computeUsableArea(portrait)
            portSlots.forEach { assertEquals(portUsable.width, it.fullSlotRect.width) }
        }
    }

    @Test
    fun freeform_clampsOutOfBoundsAndDefaultsInsideUsableArea() {
        val usable = TilingLayoutEngine.computeUsableArea(landscape)
        val windows = listOf(
            ManagedWindow(
                id = "free-default",
                taskId = 1,
                packageName = "com.example.a",
                className = "A",
                label = "Default"
            ),
            ManagedWindow(
                id = "free-oob",
                taskId = 2,
                packageName = "com.example.b",
                className = "B",
                label = "OOB",
                freeformBounds = PixelRect(-500, -300, 300, 260)
            ),
            ManagedWindow(
                id = "free-huge",
                taskId = 3,
                packageName = "com.example.c",
                className = "C",
                label = "Huge",
                freeformBounds = PixelRect(100, 100, 9000, 9000)
            )
        )

        val slots = TilingLayoutEngine.computeSlots(windows, TilingLayoutMode.FREEFORM, landscape)
        assertEquals(3, slots.size)
        for (slot in slots) {
            assertTrue(slot.fullSlotRect.left >= usable.left)
            assertTrue(slot.fullSlotRect.top >= usable.top)
            assertTrue(slot.fullSlotRect.right <= usable.right)
            assertTrue(slot.fullSlotRect.bottom <= usable.bottom)
            assertEquals(slot.titlebarRect.bottom, slot.appContentRect.top)
            assertFalse(slot.titlebarRect.intersects(slot.appContentRect))
        }
    }

    @Test
    fun maximizedWindow_overridesAllModesWithSingleFullSlot() {
        val windows = makeWindows(4).mapIndexed { index, win ->
            if (index == 2) win.copy(isMaximized = true) else win
        }
        val usable = TilingLayoutEngine.computeUsableArea(landscape)

        for (mode in TilingLayoutMode.entries) {
            val slots = TilingLayoutEngine.computeSlots(windows, mode, landscape)
            assertEquals(1, slots.size)
            assertEquals("app-3", slots[0].windowId)
            assertEquals(usable, slots[0].fullSlotRect)
            assertEquals(slots[0].titlebarRect.bottom, slots[0].appContentRect.top)
        }
    }

    @Test
    fun planOpenWindow_underCap_andReopenExisting() {
        val initial = makeWindows(3)
        val newWin = ManagedWindow(
            id = "app-4",
            taskId = 104,
            packageName = "com.example.app4",
            className = "Main",
            label = "App 4",
            lastFocusedMs = 4000L
        )
        val addPlan = TilingLayoutEngine.planOpenWindow(initial, newWin)
        assertEquals(4, addPlan.newVisible.size)
        assertNull(addPlan.evictedWindow)

        val refocus = initial[1].copy(lastFocusedMs = 9999L)
        val refocusPlan = TilingLayoutEngine.planOpenWindow(initial, refocus)
        assertEquals(3, refocusPlan.newVisible.size)
        assertNull(refocusPlan.evictedWindow)
        assertEquals(9999L, refocusPlan.newVisible.first { it.id == "app-2" }.lastFocusedMs)
    }

    @Test
    fun planOpenWindow_seventhWindow_evictsLowestLastFocusedMs() {
        val currentSix = listOf(
            ManagedWindow("a", 1, "pkg.a", "A", "A", lastFocusedMs = 5000L),
            ManagedWindow("b", 2, "pkg.b", "B", "B", lastFocusedMs = 2000L),
            ManagedWindow("oldest", 3, "pkg.o", "O", "Oldest", lastFocusedMs = 100L),
            ManagedWindow("d", 4, "pkg.d", "D", "D", lastFocusedMs = 4000L),
            ManagedWindow("e", 5, "pkg.e", "E", "E", lastFocusedMs = 3000L),
            ManagedWindow("f", 6, "pkg.f", "F", "F", lastFocusedMs = 6000L)
        )
        val seventh = ManagedWindow("g", 7, "pkg.g", "G", "G", lastFocusedMs = 7000L)

        val plan = TilingLayoutEngine.planOpenWindow(currentSix, seventh)
        assertEquals(TilingLayoutEngine.MAX_VISIBLE_TILES, plan.newVisible.size)
        assertNotNull(plan.evictedWindow)
        assertEquals("oldest", plan.evictedWindow?.id)
        assertFalse(plan.newVisible.any { it.id == "oldest" })
        assertTrue(plan.newVisible.any { it.id == "g" })
    }

    @Test
    fun computeSlots_capsExcessVisibleAndIgnoresMinimized() {
        val seven = makeWindows(7).mapIndexed { index, win ->
            if (index == 1) win.copy(isMinimized = true) else win
        }
        val slots = TilingLayoutEngine.computeSlots(seven, TilingLayoutMode.ADAPTIVE_MASTER_STACK, landscape)
        assertSlotsValid(slots, 6, landscape)
        assertFalse(slots.any { it.windowId == "app-2" })
    }
}
