package com.droiddesktop.launcher.tiling

import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.daemon.DaemonTaskInfo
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

    private class FakeTilingPlatformActions : TilingPlatformActions {
        var visibleTasks: List<DaemonTaskInfo> = emptyList()
        val resizedTasks: MutableList<Pair<Int, PixelRect>> = ArrayList()
        val launchedApps: MutableList<Triple<String, String, PixelRect>> = ArrayList()
        val minimizedTaskIds: MutableList<Int> = ArrayList()
        val closedTaskIds: MutableList<Int> = ArrayList()
        val focusedTaskIds: MutableList<Int> = ArrayList()

        override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) {
            launchedApps.add(Triple(pkg, cls, bounds))
        }

        override fun resizeTask(taskId: Int, bounds: PixelRect) {
            resizedTasks.add(taskId to bounds)
        }

        override fun focusTask(taskId: Int) {
            focusedTaskIds.add(taskId)
        }

        override fun minimizeTask(taskId: Int) {
            minimizedTaskIds.add(taskId)
        }

        override fun closeTask(taskId: Int) {
            closedTaskIds.add(taskId)
        }

        override fun queryVisibleTasks(onResult: (tasks: List<DaemonTaskInfo>) -> Unit) {
            onResult(visibleTasks)
        }

        override fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit

        override fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit

        override fun onDesktopVisibilityChanged(isDesktopVisible: Boolean) = Unit
    }

    @Test
    fun chromeEligibleSlots_alwaysEmptyWhenPrivilegedTilingInactive() {
        val actions = FakeTilingPlatformActions()
        val nowMs = 1_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            clockMs = { nowMs }
        )

        val chrome = AppInfo("com.android.chrome", "Main", "Chrome")
        val notes = AppInfo("com.example.notes", "NotesActivity", "Catatan")

        coordinator.launchApp(chrome)
        coordinator.launchApp(notes)

        assertFalse(coordinator.isPrivilegedTilingActive.value)
        assertEquals(2, coordinator.activeSlots.value.size)
        assertTrue(
            "No fake titlebars may be emitted when privileged tiling is inactive",
            coordinator.chromeEligibleSlots.value.isEmpty()
        )
    }

    @Test
    fun chromeEligibleSlots_showsForFreeformAndHidesForFullscreenAndDisconnect() {
        val actions = FakeTilingPlatformActions()
        var nowMs = 5_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val chrome = AppInfo("com.android.chrome", "Main", "Chrome")
        coordinator.launchApp(chrome)

        // Immediately after launch under active daemon, 3000ms grace window allows chrome.
        assertEquals(1, coordinator.chromeEligibleSlots.value.size)

        // Daemon confirms Chrome is actually in Freeform mode (windowingMode = 5).
        nowMs += 200L
        actions.visibleTasks = listOf(
            DaemonTaskInfo(
                taskId = 42,
                packageName = "com.android.chrome",
                bounds = PixelRect(8, 120, 2392, 964),
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
            )
        )
        coordinator.syncFromPlatform()
        assertEquals(1, coordinator.chromeEligibleSlots.value.size)
        assertEquals(42, coordinator.chromeEligibleSlots.value.first().taskId)

        // Task switches to fullscreen covering the entire display (windowingMode = 1) -> hide chrome.
        actions.visibleTasks = listOf(
            DaemonTaskInfo(
                taskId = 42,
                packageName = "com.android.chrome",
                bounds = PixelRect(0, 0, landscape.displayWidth, landscape.displayHeight),
                windowingMode = 1
            )
        )
        coordinator.syncFromPlatform()
        assertTrue(
            "Chrome overlay must hide for fullscreen windowingMode=1 tasks",
            coordinator.chromeEligibleSlots.value.isEmpty()
        )

        // Grace window stays cleared once rejected, even before next poll.
        assertTrue(coordinator.activeSlots.value.size == 1)

        // Returning to freeform re-enables chrome immediately.
        actions.visibleTasks = listOf(
            DaemonTaskInfo(
                taskId = 42,
                packageName = "com.android.chrome",
                bounds = PixelRect(8, 120, 1196, 964),
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
            )
        )
        coordinator.syncFromPlatform()
        assertEquals(1, coordinator.chromeEligibleSlots.value.size)

        // Disconnecting daemon clears chrome immediately.
        coordinator.setPrivilegedTilingActive(false)
        assertTrue(coordinator.chromeEligibleSlots.value.isEmpty())
    }

    @Test
    fun updateConstraints_portraitToLandscape_immediatelyRecalculatesSlots() {
        val actions = FakeTilingPlatformActions()
        val nowMs = 1_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = portrait,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app1 = AppInfo("com.example.one", "Main", "One")
        val app2 = AppInfo("com.example.two", "Main", "Two")
        coordinator.launchApp(app1)
        coordinator.launchApp(app2)

        actions.visibleTasks = listOf(
            DaemonTaskInfo(11, app1.packageName, PixelRect(8, 144, 1072, 1168), DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(12, app2.packageName, PixelRect(8, 1240, 1072, 2264), DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        actions.resizedTasks.clear()

        val portraitSlots = coordinator.activeSlots.value
        assertSlotsValid(portraitSlots, 2, portrait)
        assertEquals(portraitSlots[0].fullSlotRect.width, portraitSlots[1].fullSlotRect.width)
        assertTrue(portraitSlots[0].fullSlotRect.bottom <= portraitSlots[1].fullSlotRect.top)

        // Rotate Portrait (1080x2400) -> Landscape (2400x1080).
        coordinator.updateConstraints(landscape)

        val landscapeSlots = coordinator.activeSlots.value
        assertSlotsValid(landscapeSlots, 2, landscape)
        assertEquals(2, coordinator.chromeEligibleSlots.value.size)
        val landscapeUsable = TilingLayoutEngine.computeUsableArea(landscape)
        assertEquals(landscapeUsable.height, landscapeSlots[0].fullSlotRect.height)
        assertEquals(landscapeUsable.height, landscapeSlots[1].fullSlotRect.height)
        assertTrue(landscapeSlots[0].fullSlotRect.right <= landscapeSlots[1].fullSlotRect.left)
        assertTrue(landscapeSlots[0].fullSlotRect.width > portraitSlots[0].fullSlotRect.width)
        assertTrue(landscapeSlots[0].fullSlotRect.height < portraitSlots[0].fullSlotRect.height)
        assertEquals(2, actions.resizedTasks.size)
    }

    @Test
    fun chromeEligibleSlots_graceWindowExpiresAfter3000ms() {
        val actions = FakeTilingPlatformActions()
        var nowMs = 10_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)
        coordinator.launchApp(AppInfo("com.example.pending", "Main", "Pending"))
        assertEquals(1, coordinator.chromeEligibleSlots.value.size)

        // Advance past PENDING_CONFIRM_GRACE_MS without daemon confirming the task.
        nowMs += AutoTilingCoordinator.PENDING_CONFIRM_GRACE_MS + 1L
        coordinator.syncFromPlatform()
        assertTrue(coordinator.chromeEligibleSlots.value.isEmpty())
    }

    @Test
    fun syncFromPlatform_freeformMode_neverShrinksWindowAcrossRepeatedPolls() {
        val actions = FakeTilingPlatformActions()
        var nowMs = 2_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.FREEFORM,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app1 = AppInfo("com.example.freeform", "Main", "FreeformApp")
        coordinator.launchApp(app1)

        val initialSlot = coordinator.activeSlots.value.single()
        val expectedFull = initialSlot.fullSlotRect
        val expectedContent = initialSlot.appContentRect
        assertTrue(expectedFull.height > expectedContent.height)

        // Initial poll attaches taskId=101; clear the bind resize before repeating polls.
        actions.visibleTasks = listOf(
            DaemonTaskInfo(
                taskId = 101,
                packageName = app1.packageName,
                bounds = expectedContent,
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
            )
        )
        coordinator.syncFromPlatform()
        actions.resizedTasks.clear()

        // 5 repeated polls reporting Android's appContentRect must never shrink or re-resize.
        repeat(5) {
            nowMs += 500L
            val currentContent = coordinator.activeSlots.value.single().appContentRect
            actions.visibleTasks = listOf(
                DaemonTaskInfo(
                    taskId = 101,
                    packageName = app1.packageName,
                    bounds = currentContent,
                    windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
                )
            )
            coordinator.syncFromPlatform()
            val slot = coordinator.activeSlots.value.single()
            assertEquals(expectedFull, slot.fullSlotRect)
            assertEquals(expectedContent, slot.appContentRect)
            assertTrue("Freeform poll must not trigger resize loop", actions.resizedTasks.isEmpty())
        }
    }

    @Test
    fun syncFromPlatform_tilingMode_enforcesSplitBoundsUpToMaxRetriesWithoutLooping() {
        val actions = FakeTilingPlatformActions()
        var nowMs = 3_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.ADAPTIVE_MASTER_STACK,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app1 = AppInfo("com.example.left", "Main", "Left")
        val app2 = AppInfo("com.example.right", "Main", "Right")
        coordinator.launchApp(app1)
        coordinator.launchApp(app2)

        val slots = coordinator.activeSlots.value
        assertEquals(2, slots.size)
        val leftSlot = slots[0]
        val rightSlot = slots[1]

        // Bind both tasks at their proper split bounds first.
        actions.visibleTasks = listOf(
            DaemonTaskInfo(201, app1.packageName, leftSlot.appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(202, app2.packageName, rightSlot.appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        actions.resizedTasks.clear()

        // Simulate XOS 14 repeatedly reporting wrong centered bounds for task 202.
        val wrongCentered = PixelRect(300, 200, 900, 800)
        actions.visibleTasks = listOf(
            DaemonTaskInfo(201, app1.packageName, leftSlot.appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(202, app2.packageName, wrongCentered, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )

        repeat(5) {
            nowMs += 500L
            coordinator.syncFromPlatform()
        }

        val enforcedForRight = actions.resizedTasks.filter { it.first == 202 }
        val enforcedForLeft = actions.resizedTasks.filter { it.first == 201 }
        assertEquals(AutoTilingCoordinator.MAX_SPLIT_ENFORCE_RETRIES, enforcedForRight.size)
        assertTrue(enforcedForRight.all { it.second == rightSlot.appContentRect })
        assertTrue(enforcedForLeft.isEmpty())
    }

    @Test
    fun launchAndMinimize_focusesRemainingVisibleTiledWindows() {
        val eventLog = ArrayList<String>()
        val focusBoundsLog = ArrayList<Pair<Int, PixelRect>>()
        val recordingActions = object : TilingPlatformActions {
            var visibleTasks: List<DaemonTaskInfo> = emptyList()

            override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) {
                eventLog.add("launch:$pkg")
            }

            override fun resizeTask(taskId: Int, bounds: PixelRect) {
                eventLog.add("resize:$taskId")
            }

            override fun focusTask(taskId: Int) {
                eventLog.add("focus:$taskId")
            }

            override fun focusTaskWithBounds(taskId: Int, bounds: PixelRect) {
                eventLog.add("focusBounds:$taskId")
                focusBoundsLog.add(taskId to bounds)
            }

            override fun minimizeTask(taskId: Int) {
                eventLog.add("minimize:$taskId")
            }

            override fun closeTask(taskId: Int) {
                eventLog.add("close:$taskId")
            }

            override fun queryVisibleTasks(onResult: (tasks: List<DaemonTaskInfo>) -> Unit) {
                onResult(visibleTasks)
            }

            override fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit

            override fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit

            override fun onDesktopVisibilityChanged(isDesktopVisible: Boolean) {
                eventLog.add("desktop:$isDesktopVisible")
            }
        }

        var nowMs = 4_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = recordingActions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.ADAPTIVE_MASTER_STACK,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app1 = AppInfo("com.example.one", "Main", "One")
        val app2 = AppInfo("com.example.two", "Main", "Two")
        val app3 = AppInfo("com.example.three", "Main", "Three")

        coordinator.launchApp(app1)
        nowMs += 100L
        recordingActions.visibleTasks = listOf(
            DaemonTaskInfo(301, app1.packageName, PixelRect(8, 120, 2392, 964), DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        eventLog.clear()
        focusBoundsLog.clear()

        // Launching App2 must resize already-confirmed App1 without needlessly re-focusing it.
        coordinator.launchApp(app2)
        val resizeApp1Idx = eventLog.indexOf("resize:301")
        val launchApp2Idx = eventLog.indexOf("launch:${app2.packageName}")
        assertTrue("Expected App1 resize before App2 launch: $eventLog", resizeApp1Idx >= 0 && launchApp2Idx > resizeApp1Idx)
        assertFalse("Confirmed sibling App1 must not be re-focused on launch: $eventLog", eventLog.any { it == "focus:301" || it == "focusBounds:301" })

        // Bind App2 as fullscreen (unconfirmed freeform) while App1 stays confirmed freeform.
        nowMs += 100L
        val twoSlots = coordinator.activeSlots.value
        recordingActions.visibleTasks = listOf(
            DaemonTaskInfo(301, app1.packageName, twoSlots[0].appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(302, app2.packageName, PixelRect(0, 0, landscape.displayWidth, landscape.displayHeight), 1)
        )
        coordinator.syncFromPlatform()
        eventLog.clear()
        focusBoundsLog.clear()

        // Launching App3 skips confirmed sibling App1 (unchanged master rect, not re-focused)
        // and resizes/re-focuses unconfirmed App2 (whose right-column rect splits) with bounds.
        coordinator.launchApp(app3)
        val beforeLaunch = eventLog.takeWhile { !it.startsWith("launch:") }
        val threeSlots = coordinator.activeSlots.value
        assertEquals(twoSlots[0].appContentRect, threeSlots[0].appContentRect)
        assertFalse("Confirmed sibling App1 must not be re-focused on App3 launch: $eventLog", beforeLaunch.any { it == "focus:301" || it == "focusBounds:301" })
        assertTrue("Expected App2 resize before App3 launch: $eventLog", beforeLaunch.contains("resize:302"))
        val focusCallsBeforeLaunch = beforeLaunch.filter { it.startsWith("focus") }
        assertEquals(listOf("focusBounds:302"), focusCallsBeforeLaunch)
        assertEquals(listOf(302 to threeSlots[1].appContentRect), focusBoundsLog)

        nowMs += 100L
        recordingActions.visibleTasks = listOf(
            DaemonTaskInfo(301, app1.packageName, threeSlots[0].appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(302, app2.packageName, threeSlots[1].appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(303, app3.packageName, threeSlots[2].appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        eventLog.clear()
        focusBoundsLog.clear()

        // Minimizing App3 re-focuses App1 then App2 (ending on nextFocused without duplicates).
        coordinator.minimizeWindow(app3.componentKey)
        val minimize3Idx = eventLog.indexOf("minimize:303")
        assertTrue(minimize3Idx >= 0)
        val focusCallsAfterMinimize3 = eventLog.drop(minimize3Idx + 1).filter { it.startsWith("focus") }
        assertEquals(listOf("focusBounds:301", "focusBounds:302"), focusCallsAfterMinimize3)

        // Minimizing App2 re-focuses App1.
        nowMs += 100L
        val afterMin3Slots = coordinator.activeSlots.value
        recordingActions.visibleTasks = listOf(
            DaemonTaskInfo(301, app1.packageName, afterMin3Slots[0].appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM),
            DaemonTaskInfo(302, app2.packageName, afterMin3Slots[1].appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        eventLog.clear()
        focusBoundsLog.clear()

        coordinator.minimizeWindow(app2.componentKey)
        val minimize2Idx = eventLog.indexOf("minimize:302")
        assertTrue(minimize2Idx >= 0)
        val focusCallsAfterMinimize2 = eventLog.drop(minimize2Idx + 1).filter { it.startsWith("focus") }
        assertEquals(listOf("focusBounds:301"), focusCallsAfterMinimize2)
    }

    @Test
    fun syncFromPlatform_marksVanishedTaskMinimizedAfterTwoMissingPolls() {
        val desktopChanges = ArrayList<Boolean>()
        val actions = object : TilingPlatformActions {
            var visibleTasks: List<DaemonTaskInfo> = emptyList()
            val minimizedTaskIds: MutableList<Int> = ArrayList()

            override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) = Unit
            override fun resizeTask(taskId: Int, bounds: PixelRect) = Unit
            override fun focusTask(taskId: Int) = Unit
            override fun minimizeTask(taskId: Int) {
                minimizedTaskIds.add(taskId)
            }
            override fun closeTask(taskId: Int) = Unit
            override fun queryVisibleTasks(onResult: (tasks: List<DaemonTaskInfo>) -> Unit) {
                onResult(visibleTasks)
            }
            override fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit
            override fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit
            override fun onDesktopVisibilityChanged(isDesktopVisible: Boolean) {
                desktopChanges.add(isDesktopVisible)
            }
        }

        var nowMs = 6_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app = AppInfo("com.example.vanish", "Main", "Vanish")
        coordinator.launchApp(app)

        actions.visibleTasks = listOf(
            DaemonTaskInfo(401, app.packageName, PixelRect(8, 120, 2392, 964), DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        assertEquals(1, coordinator.visibleWindows.value.size)
        desktopChanges.clear()

        // First missing poll starts rate-limited counter; rapid polls (< 1000ms apart) must NOT minimize.
        nowMs += 500L
        actions.visibleTasks = emptyList()
        coordinator.syncFromPlatform()
        repeat(4) {
            nowMs += 200L
            coordinator.syncFromPlatform()
            assertEquals(1, coordinator.visibleWindows.value.size)
            assertTrue(coordinator.minimizedWindows.value.isEmpty())
            assertTrue(desktopChanges.isEmpty())
        }

        // Reappearing resets missing count and timestamp.
        nowMs += 200L
        actions.visibleTasks = listOf(
            DaemonTaskInfo(401, app.packageName, PixelRect(8, 120, 2392, 964), DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        assertEquals(1, coordinator.visibleWindows.value.size)

        // 4 spaced missing polls (>= 1000ms apart) mark the window minimized without calling minimizeTask.
        actions.visibleTasks = emptyList()
        repeat(AutoTilingCoordinator.MISSING_POLLS_TO_MINIMIZE - 1) {
            nowMs += AutoTilingCoordinator.MISSING_POLL_MIN_INTERVAL_MS
            coordinator.syncFromPlatform()
            assertEquals(1, coordinator.visibleWindows.value.size)
            assertTrue(coordinator.minimizedWindows.value.isEmpty())
            assertTrue(desktopChanges.isEmpty())
        }

        // Rapid poll before the 4th interval elapses still does not minimize.
        nowMs += AutoTilingCoordinator.MISSING_POLL_MIN_INTERVAL_MS - 1L
        coordinator.syncFromPlatform()
        assertEquals(1, coordinator.visibleWindows.value.size)

        // 4th spaced poll minimizes the vanished window.
        nowMs += 1L
        coordinator.syncFromPlatform()
        assertTrue(coordinator.visibleWindows.value.isEmpty())
        assertEquals(1, coordinator.minimizedWindows.value.size)
        assertTrue(coordinator.minimizedWindows.value.single().isMinimized)
        assertTrue(coordinator.activeSlots.value.isEmpty())
        assertNull(coordinator.focusedWindowId.value)
        assertTrue(actions.minimizedTaskIds.isEmpty())
        assertEquals(listOf(true), desktopChanges)
    }

    @Test
    fun setFreeformPosition_movesWindowToExactClampedCoordinates() {
        val actions = FakeTilingPlatformActions()
        val nowMs = 8_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.FREEFORM,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app1 = AppInfo("com.example.freeform.pos", "Main", "FreeformPos")
        coordinator.launchApp(app1)
        val initialSlot = coordinator.activeSlots.value.single()
        val width = initialSlot.fullSlotRect.width
        val height = initialSlot.fullSlotRect.height
        val usable = TilingLayoutEngine.computeUsableArea(landscape)

        actions.visibleTasks = listOf(
            DaemonTaskInfo(501, app1.packageName, initialSlot.appContentRect, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        actions.resizedTasks.clear()

        // Valid coordinates inside usable area.
        coordinator.setFreeformPosition(app1.componentKey, 300, 200)
        val moved = coordinator.activeSlots.value.single()
        assertEquals(300, moved.fullSlotRect.left)
        assertEquals(200, moved.fullSlotRect.top)
        assertEquals(width, moved.fullSlotRect.width)
        assertEquals(height, moved.fullSlotRect.height)
        assertEquals(listOf(501 to moved.appContentRect), actions.resizedTasks)

        // Out-of-bounds top-left clamps to usable origin.
        actions.resizedTasks.clear()
        coordinator.setFreeformPosition(app1.componentKey, -500, -400)
        val clampedMin = coordinator.activeSlots.value.single()
        assertEquals(usable.left, clampedMin.fullSlotRect.left)
        assertEquals(usable.top, clampedMin.fullSlotRect.top)
        assertEquals(width, clampedMin.fullSlotRect.width)
        assertEquals(height, clampedMin.fullSlotRect.height)
        assertEquals(listOf(501 to clampedMin.appContentRect), actions.resizedTasks)

        // Out-of-bounds bottom-right clamps to usable right/bottom.
        actions.resizedTasks.clear()
        coordinator.setFreeformPosition(app1.componentKey, 5000, 5000)
        val clampedMax = coordinator.activeSlots.value.single()
        assertEquals(usable.right, clampedMax.fullSlotRect.right)
        assertEquals(usable.bottom, clampedMax.fullSlotRect.bottom)
        assertEquals(width, clampedMax.fullSlotRect.width)
        assertEquals(height, clampedMax.fullSlotRect.height)
        assertEquals(listOf(501 to clampedMax.appContentRect), actions.resizedTasks)
    }

    @Test
    fun syncFromPlatform_freeformMode_enforcesBoundsWhenNotDraggingAndSkipsWhileDragging() {
        val actions = FakeTilingPlatformActions()
        var nowMs = 9_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.FREEFORM,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val app1 = AppInfo("com.example.freeform.drift", "Main", "FreeformDrift")
        coordinator.launchApp(app1)
        val expectedContent = coordinator.activeSlots.value.single().appContentRect

        actions.visibleTasks = listOf(
            DaemonTaskInfo(601, app1.packageName, expectedContent, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.syncFromPlatform()
        actions.resizedTasks.clear()

        // While actively dragging, drift enforcement must be skipped.
        val driftedBounds = PixelRect(500, 400, 1200, 900)
        actions.visibleTasks = listOf(
            DaemonTaskInfo(601, app1.packageName, driftedBounds, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)
        )
        coordinator.setWindowDragging(app1.componentKey, true)
        repeat(3) {
            nowMs += 500L
            coordinator.syncFromPlatform()
        }
        assertTrue("Drift enforcement must be skipped while dragging", actions.resizedTasks.isEmpty())

        // Releasing drag emits one final resize to the slot's appContentRect.
        coordinator.setWindowDragging(app1.componentKey, false)
        assertEquals(listOf(601 to expectedContent), actions.resizedTasks)

        // When not dragging, drift enforcement applies in FREEFORM mode up to MAX_SPLIT_ENFORCE_RETRIES.
        actions.resizedTasks.clear()
        repeat(5) {
            nowMs += 500L
            coordinator.syncFromPlatform()
        }
        assertEquals(AutoTilingCoordinator.MAX_SPLIT_ENFORCE_RETRIES, actions.resizedTasks.size)
        assertTrue(actions.resizedTasks.all { it == (601 to expectedContent) })
    }

    @Test
    fun showDesktop_thenRestoreMultipleWindows_usesRestoreFreeformAndAutoSplits() {
        data class RestoreCall(
            val taskId: Int,
            val pkg: String,
            val cls: String,
            val bounds: PixelRect
        )

        val restoredFreeforms = ArrayList<RestoreCall>()
        val resizedTasks = ArrayList<Pair<Int, PixelRect>>()
        val minimizedTaskIds = ArrayList<Int>()
        var platformVisibleTasks: List<DaemonTaskInfo> = emptyList()

        val actions = object : TilingPlatformActions {
            override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) = Unit
            override fun resizeTask(taskId: Int, bounds: PixelRect) {
                resizedTasks.add(taskId to bounds)
            }
            override fun focusTask(taskId: Int) = Unit
            override fun restoreFreeform(taskId: Int, pkg: String, cls: String, bounds: PixelRect) {
                restoredFreeforms.add(RestoreCall(taskId, pkg, cls, bounds))
            }
            override fun minimizeTask(taskId: Int) {
                minimizedTaskIds.add(taskId)
            }
            override fun closeTask(taskId: Int) = Unit
            override fun queryVisibleTasks(onResult: (tasks: List<DaemonTaskInfo>) -> Unit) {
                onResult(platformVisibleTasks)
            }
            override fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit
            override fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit
            override fun onDesktopVisibilityChanged(isDesktopVisible: Boolean) = Unit
        }

        val nowMs = 10_000L
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.ADAPTIVE_MASTER_STACK,
            clockMs = { nowMs }
        )
        coordinator.setPrivilegedTilingActive(true)

        val apps = (1..4).map { i ->
            AppInfo("com.example.multi$i", "com.example.multi$i.MainActivity", "Multi $i")
        }
        val taskIds = apps.mapIndexed { idx, _ -> 701 + idx }
        apps.forEach { coordinator.launchApp(it) }

        val initialSlots = coordinator.activeSlots.value
        assertSlotsValid(initialSlots, 4, landscape)
        platformVisibleTasks = apps.mapIndexed { idx, app ->
            DaemonTaskInfo(
                taskId = taskIds[idx],
                packageName = app.packageName,
                bounds = initialSlots[idx].appContentRect,
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
            )
        }
        coordinator.syncFromPlatform()

        coordinator.showDesktop()
        assertTrue(coordinator.visibleWindows.value.isEmpty())
        assertTrue(coordinator.activeSlots.value.isEmpty())
        assertEquals(4, coordinator.minimizedWindows.value.size)
        assertTrue(coordinator.minimizedWindows.value.all { it.isMinimized })
        assertEquals(taskIds.toSet(), minimizedTaskIds.toSet())

        restoredFreeforms.clear()
        resizedTasks.clear()

        apps.forEachIndexed { idx, app ->
            val restoresBefore = restoredFreeforms.size
            val resizesBefore = resizedTasks.size
            val prevSlotsById = coordinator.activeSlots.value.associateBy { it.windowId }

            coordinator.restoreWindow(app.componentKey)

            val currentSlots = coordinator.activeSlots.value
            assertSlotsValid(currentSlots, idx + 1, landscape)
            val restoredSlot = currentSlots.single { it.windowId == app.componentKey }
            val newRestores = restoredFreeforms.drop(restoresBefore)
            val newResizes = resizedTasks.drop(resizesBefore)

            assertTrue("Expected restoreFreeform call for ${app.packageName}", newRestores.isNotEmpty())
            assertTrue(
                "All restoreFreeform calls must have non-blank pkg and cls: $newRestores",
                newRestores.all { it.pkg.isNotBlank() && it.cls.isNotBlank() }
            )
            assertEquals(
                RestoreCall(taskIds[idx], app.packageName, app.className, restoredSlot.appContentRect),
                newRestores.last()
            )

            val changedPriorSlots = currentSlots.filter { slot ->
                val prev = prevSlotsById[slot.windowId]
                prev != null && prev.appContentRect != slot.appContentRect
            }
            if (idx > 0) {
                assertTrue("Expected prior visible windows to auto-split on restore #${idx + 1}", changedPriorSlots.isNotEmpty())
            }
            for (prior in changedPriorSlots) {
                assertTrue(
                    "Expected prior task ${prior.taskId} to resize to ${prior.appContentRect}, got $newResizes",
                    newResizes.contains(prior.taskId to prior.appContentRect)
                )
            }
        }

        assertEquals(4, coordinator.visibleWindows.value.size)
        assertTrue(coordinator.minimizedWindows.value.isEmpty())
        assertSlotsValid(coordinator.activeSlots.value, 4, landscape)
    }

    @Test
    fun computeUsableArea_respectsAsymmetricFourEdgeInsets() {
        val rightNavBar = LayoutConstraints(
            displayWidth = 2400,
            displayHeight = 1080,
            statusBarInsetPx = 72,
            taskbarReservedBottomPx = 120,
            titlebarHeightPx = 72,
            gapPx = 12,
            sidePaddingPx = 12,
            leftInsetPx = 0,
            rightInsetPx = 144,
            bottomInsetPx = 0
        )
        val usableRight = TilingLayoutEngine.computeUsableArea(rightNavBar)
        assertEquals(12, usableRight.left)
        assertEquals(84, usableRight.top)
        assertEquals(2244, usableRight.right)
        assertEquals(948, usableRight.bottom)

        val leftCutoutAndTallBottomInset = LayoutConstraints(
            displayWidth = 2400,
            displayHeight = 1080,
            statusBarInsetPx = 64,
            taskbarReservedBottomPx = 100,
            titlebarHeightPx = 72,
            gapPx = 10,
            sidePaddingPx = 10,
            leftInsetPx = 96,
            rightInsetPx = 144,
            bottomInsetPx = 160
        )
        val usableBoth = TilingLayoutEngine.computeUsableArea(leftCutoutAndTallBottomInset)
        assertEquals(106, usableBoth.left)
        assertEquals(74, usableBoth.top)
        assertEquals(2246, usableBoth.right)
        assertEquals(910, usableBoth.bottom)
    }

    @Test
    fun equalColumns_landscapeWrapsToBalancedRowsRespecting240dpMinTileWidth() {
        val densityCases = listOf(
            720 to 15, // 240dp @ 3.0x
            660 to 14  // 240dp @ 2.75x
        )
        for ((minW, gap) in densityCases) {
            val constraints = LayoutConstraints(
                displayWidth = 2400,
                displayHeight = 1080,
                statusBarInsetPx = 64,
                taskbarReservedBottomPx = 128,
                titlebarHeightPx = 72,
                gapPx = gap,
                sidePaddingPx = gap,
                leftInsetPx = 0,
                rightInsetPx = 144,
                bottomInsetPx = 0,
                minTileWidthPx = minW,
                minTileHeightPx = (minW * 0.75f).toInt()
            )
            val usable = TilingLayoutEngine.computeUsableArea(constraints)

            // 4 apps -> [2, 2]
            val four = TilingLayoutEngine.computeSlots(makeWindows(4), TilingLayoutMode.EQUAL_COLUMNS, constraints)
            assertSlotsValid(four, 4, constraints)
            assertEquals(four[0].fullSlotRect.top, four[1].fullSlotRect.top)
            assertEquals(four[2].fullSlotRect.top, four[3].fullSlotRect.top)
            assertTrue(four[0].fullSlotRect.bottom <= four[2].fullSlotRect.top)
            four.forEach { assertTrue("minW=$minW violated: ${it.fullSlotRect}", it.fullSlotRect.width >= minW) }

            // 5 apps -> [3, 2]
            val five = TilingLayoutEngine.computeSlots(makeWindows(5), TilingLayoutMode.EQUAL_COLUMNS, constraints)
            assertSlotsValid(five, 5, constraints)
            assertEquals(five[0].fullSlotRect.top, five[1].fullSlotRect.top)
            assertEquals(five[1].fullSlotRect.top, five[2].fullSlotRect.top)
            assertEquals(five[3].fullSlotRect.top, five[4].fullSlotRect.top)
            assertTrue(five[0].fullSlotRect.bottom <= five[3].fullSlotRect.top)
            five.forEach {
                assertTrue("minW=$minW violated for 5 apps: ${it.fullSlotRect}", it.fullSlotRect.width >= minW)
                assertTrue("Right nav bar overlap: ${it.fullSlotRect.right} > ${usable.right}", it.fullSlotRect.right <= usable.right)
            }

            // 6 apps -> [3, 3]
            val six = TilingLayoutEngine.computeSlots(makeWindows(6), TilingLayoutMode.EQUAL_COLUMNS, constraints)
            assertSlotsValid(six, 6, constraints)
            assertEquals(six[0].fullSlotRect.top, six[1].fullSlotRect.top)
            assertEquals(six[1].fullSlotRect.top, six[2].fullSlotRect.top)
            assertEquals(six[3].fullSlotRect.top, six[4].fullSlotRect.top)
            assertEquals(six[4].fullSlotRect.top, six[5].fullSlotRect.top)
            six.forEach {
                assertTrue("minW=$minW violated for 6 apps: ${it.fullSlotRect}", it.fullSlotRect.width >= minW)
                assertTrue("Right nav bar overlap: ${it.fullSlotRect.right} > ${usable.right}", it.fullSlotRect.right <= usable.right)
            }
        }
    }

    @Test
    fun equalColumns_degenerateNarrowDisplay_stacksVerticallyWithoutNegativeRects() {
        val narrow = LayoutConstraints(
            displayWidth = 500,
            displayHeight = 400,
            statusBarInsetPx = 10,
            taskbarReservedBottomPx = 20,
            titlebarHeightPx = 16,
            gapPx = 8,
            sidePaddingPx = 8,
            minTileWidthPx = 720,
            minTileHeightPx = 540
        )
        val slots = TilingLayoutEngine.computeSlots(makeWindows(4), TilingLayoutMode.EQUAL_COLUMNS, narrow)
        assertSlotsValid(slots, 4, narrow)
        val usable = TilingLayoutEngine.computeUsableArea(narrow)
        for (i in slots.indices) {
            assertEquals(usable.width, slots[i].fullSlotRect.width)
            if (i > 0) {
                assertTrue(slots[i - 1].fullSlotRect.bottom <= slots[i].fullSlotRect.top)
            }
        }
    }

    @Test
    fun adaptiveMasterStack_narrowLandscape_wrapsBeforeViolatingMinTileWidth() {
        val tight = LayoutConstraints(
            displayWidth = 1800,
            displayHeight = 1080,
            statusBarInsetPx = 48,
            taskbarReservedBottomPx = 108,
            titlebarHeightPx = 64,
            gapPx = 12,
            sidePaddingPx = 12,
            leftInsetPx = 0,
            rightInsetPx = 144,
            minTileWidthPx = 720,
            minTileHeightPx = 540
        )
        val five = TilingLayoutEngine.computeSlots(makeWindows(5), TilingLayoutMode.ADAPTIVE_MASTER_STACK, tight)
        assertSlotsValid(five, 5, tight)
        // usableW = 1632 -> maxCols = 2 -> [2, 2, 1]
        assertEquals(five[0].fullSlotRect.top, five[1].fullSlotRect.top)
        assertEquals(five[2].fullSlotRect.top, five[3].fullSlotRect.top)
        assertTrue(five[3].fullSlotRect.bottom <= five[4].fullSlotRect.top)
        five.forEach { assertTrue("width=${it.fullSlotRect.width} < 720", it.fullSlotRect.width >= 720) }
    }

    @Test
    fun freeform_clampsUsingDpAwareMinTileDimensions() {
        val constraints = LayoutConstraints(
            displayWidth = 2400,
            displayHeight = 1080,
            statusBarInsetPx = 48,
            taskbarReservedBottomPx = 108,
            titlebarHeightPx = 64,
            gapPx = 8,
            sidePaddingPx = 8,
            rightInsetPx = 144,
            minTileWidthPx = 720,
            minTileHeightPx = 540
        )
        val tiny = ManagedWindow(
            id = "tiny",
            taskId = 1,
            packageName = "com.example.tiny",
            className = "Main",
            label = "Tiny",
            freeformBounds = PixelRect(100, 100, 200, 200)
        )
        val slot = TilingLayoutEngine.computeSlots(listOf(tiny), TilingLayoutMode.FREEFORM, constraints).single()
        assertEquals(720, slot.fullSlotRect.width)
        assertEquals(540, slot.fullSlotRect.height)
        assertTrue(slot.fullSlotRect.right <= 2400 - 144 - 8)
    }

    @Test
    fun syncFromPlatform_tracksFrontToBackZOrderAndFocusAndClearsOnEmpty() {
        var visibleTasks: List<DaemonTaskInfo> = emptyList()
        val coordinator = AutoTilingCoordinator(
            platformActions = object : TilingPlatformActions {
                override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) = Unit
                override fun resizeTask(taskId: Int, bounds: PixelRect) = Unit
                override fun focusTask(taskId: Int) = Unit
                override fun minimizeTask(taskId: Int) = Unit
                override fun closeTask(taskId: Int) = Unit
                override fun queryVisibleTasks(onResult: (tasks: List<DaemonTaskInfo>) -> Unit) {
                    onResult(visibleTasks)
                }
                override fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit
                override fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String) = Unit
                override fun onDesktopVisibilityChanged(isDesktopVisible: Boolean) = Unit
            },
            initialConstraints = landscape
        )
        coordinator.setPrivilegedTilingActive(true)

        visibleTasks = listOf(
            DaemonTaskInfo(11, "com.example.back", PixelRect(0, 60, 1000, 900), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = false, zOrderIndex = 2),
            DaemonTaskInfo(22, "com.example.top", PixelRect(500, 60, 1600, 900), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = true, zOrderIndex = 1),
            DaemonTaskInfo(33, "com.example.mid", PixelRect(200, 60, 1200, 900), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = false, zOrderIndex = 0)
        )
        coordinator.syncFromPlatform()

        assertEquals(listOf(22, 33, 11), coordinator.platformZOrderTaskIds.value)
        assertEquals("com.example.top#22", coordinator.focusedWindowId.value)

        visibleTasks = emptyList()
        coordinator.syncFromPlatform()
        assertTrue(coordinator.platformZOrderTaskIds.value.isEmpty())
    }

    @Test
    fun adaptiveMasterStack_portraitPhones_wrapToSingleColumnMeetingMinTileWidth() {
        val profiles = listOf(
            720 to 15, // 1080x2400 @ 3.0x
            660 to 14  // 1080x2400 @ 2.75x
        )
        for ((minW, gap) in profiles) {
            val phonePortrait = LayoutConstraints(
                displayWidth = 1080,
                displayHeight = 2400,
                statusBarInsetPx = 72,
                taskbarReservedBottomPx = 288,
                titlebarHeightPx = 78,
                gapPx = gap,
                sidePaddingPx = gap,
                bottomInsetPx = 144,
                minTileWidthPx = minW,
                minTileHeightPx = (minW * 0.75f).toInt()
            )
            for (count in 3..6) {
                val slots = TilingLayoutEngine.computeSlots(
                    makeWindows(count),
                    TilingLayoutMode.ADAPTIVE_MASTER_STACK,
                    phonePortrait
                )
                assertSlotsValid(slots, count, phonePortrait)
                slots.forEach { slot ->
                    assertTrue(
                        "Portrait minW=$minW count=$count violated: ${slot.fullSlotRect}",
                        slot.fullSlotRect.width >= minW
                    )
                }
            }
        }
    }

    @Test
    fun pixelRect_intersectsRejectsEmptyAndWidthHeightAvoidOverflow() {
        val inverted = PixelRect(left = 100, top = 100, right = 50, bottom = 50)
        val zeroWidth = PixelRect(left = 100, top = 100, right = 100, bottom = 200)
        val container = PixelRect(left = 0, top = 0, right = 200, bottom = 200)

        assertTrue(inverted.isEmpty())
        assertFalse(inverted.intersects(container))
        assertFalse(container.intersects(inverted))
        assertFalse(zeroWidth.intersects(container))

        val huge = PixelRect(left = Int.MIN_VALUE, top = Int.MIN_VALUE, right = Int.MAX_VALUE, bottom = Int.MAX_VALUE)
        assertEquals(Int.MAX_VALUE, huge.width)
        assertEquals(Int.MAX_VALUE, huge.height)
        assertFalse(huge.isEmpty())
    }

    @Test
    fun coordinator_freeformMoveAndSetPositionUseMinTileDims_andFocusMatchesZOrderHead() {
        val actions = FakeTilingPlatformActions()
        val hiDpiLandscape = landscape.copy(
            rightInsetPx = 144,
            minTileWidthPx = 720,
            minTileHeightPx = 540
        )
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = hiDpiLandscape,
            initialLayoutMode = TilingLayoutMode.FREEFORM
        )
        coordinator.setPrivilegedTilingActive(true)

        val app = AppInfo("com.example.minfreeform", "Main", "MinFree")
        coordinator.launchApp(app)
        actions.visibleTasks = listOf(
            DaemonTaskInfo(10, app.packageName, PixelRect(100, 100, 400, 300), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = true, zOrderIndex = 9),
            DaemonTaskInfo(20, "com.example.b", PixelRect(0, 60, 800, 600), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = true, zOrderIndex = 1)
        )
        coordinator.syncFromPlatform()

        assertEquals(20, coordinator.platformZOrderTaskIds.value.first())
        assertEquals("com.example.b#20", coordinator.focusedWindowId.value)

        val moved = coordinator.moveFreeformWindow(app.componentKey, 50, 50)
        assertNotNull(moved)
        assertTrue(moved!!.fullSlotRect.width >= 720)
        assertTrue(moved.fullSlotRect.height >= 540)

        val positioned = coordinator.setFreeformPosition(app.componentKey, 20, 80)
        assertNotNull(positioned)
        assertTrue(positioned!!.fullSlotRect.width >= 720)
        assertTrue(positioned.fullSlotRect.height >= 540)
    }

    @Test
    fun coordinator_commitFreeformBoundsAndCommitFinalResizeFalseAvoidDuplicateIpc() {
        val actions = FakeTilingPlatformActions()
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.FREEFORM
        )
        coordinator.setPrivilegedTilingActive(true)
        val app = AppInfo("com.example.commit", "Main", "Commit")
        coordinator.launchApp(app)
        actions.visibleTasks = listOf(
            DaemonTaskInfo(77, app.packageName, PixelRect(100, 100, 700, 500), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = true, zOrderIndex = 0)
        )
        coordinator.syncFromPlatform()
        actions.resizedTasks.clear()
        actions.focusedTaskIds.clear()

        coordinator.setWindowDragging(app.componentKey, true)
        val target = PixelRect(220, 140, 1020, 680)
        val committed = coordinator.commitFreeformBounds(app.componentKey, target, focusAfter = true)
        assertNotNull(committed)
        assertEquals(target, committed!!.fullSlotRect)
        coordinator.setWindowDragging(app.componentKey, false, commitFinalResize = false)

        assertEquals(1, actions.resizedTasks.size)
        assertEquals(77, actions.resizedTasks[0].first)
        assertEquals(committed.appContentRect, actions.resizedTasks[0].second)
        assertEquals(listOf(77), actions.focusedTaskIds)
    }

    @Test
    fun coordinator_convertToFreeformAndCommitBoundsSnapshotsSiblings() {
        val actions = FakeTilingPlatformActions()
        val coordinator = AutoTilingCoordinator(
            platformActions = actions,
            initialConstraints = landscape,
            initialLayoutMode = TilingLayoutMode.EQUAL_COLUMNS
        )
        coordinator.setPrivilegedTilingActive(true)
        val app1 = AppInfo("com.example.one", "Main", "One")
        val app2 = AppInfo("com.example.two", "Main", "Two")
        coordinator.launchApp(app1)
        coordinator.launchApp(app2)
        actions.visibleTasks = listOf(
            DaemonTaskInfo(11, app1.packageName, PixelRect(0, 60, 1200, 900), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = false, zOrderIndex = 1),
            DaemonTaskInfo(22, app2.packageName, PixelRect(1200, 60, 2400, 900), DaemonTaskInfo.WINDOWING_MODE_FREEFORM, isFocused = true, zOrderIndex = 0)
        )
        coordinator.syncFromPlatform()

        val siblingSlotBefore = coordinator.activeSlots.value.first { it.windowId == app2.componentKey }.fullSlotRect
        val newApp1Bounds = PixelRect(80, 120, 960, 760)
        actions.resizedTasks.clear()

        val updated = coordinator.convertToFreeformAndCommitBounds(app1.componentKey, newApp1Bounds)
        assertNotNull(updated)
        assertEquals(TilingLayoutMode.FREEFORM, coordinator.layoutMode.value)
        assertEquals(newApp1Bounds, updated!!.fullSlotRect)

        val siblingSlotAfter = coordinator.activeSlots.value.first { it.windowId == app2.componentKey }.fullSlotRect
        assertEquals(siblingSlotBefore, siblingSlotAfter)
        assertEquals(app1.componentKey, coordinator.focusedWindowId.value)
    }
}
