package com.droiddesktop.launcher.tiling

import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.daemon.DaemonTaskInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.max

/**
 * Callback boundary decoupling [AutoTilingCoordinator] from UID 2000 daemon task management,
 * Genie animation overlays, and launcher desktop visibility state.
 */
interface TilingPlatformActions {
    fun launchFreeform(pkg: String, cls: String, bounds: PixelRect)
    fun resizeTask(taskId: Int, bounds: PixelRect)
    fun focusTask(taskId: Int)
    fun minimizeTask(taskId: Int)
    fun closeTask(taskId: Int)
    fun queryVisibleTasks(onResult: (tasks: List<DaemonTaskInfo>) -> Unit)
    fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String)
    fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String)
    fun onDesktopVisibilityChanged(isDesktopVisible: Boolean)
}

/**
 * Thread-safe state coordinator managing active desktop windows, LRU auto-minimization
 * at [TilingLayoutEngine.MAX_VISIBLE_TILES], layout switching, auto-rotate re-tiling,
 * freeform dragging, and drag-to-swap tile ordering.
 *
 * Platform callbacks are always dispatched outside internal locks to prevent deadlocks
 * if a callback re-enters the coordinator synchronously.
 */
class AutoTilingCoordinator(
    private val platformActions: TilingPlatformActions,
    initialConstraints: LayoutConstraints = defaultConstraints(),
    initialLayoutMode: TilingLayoutMode = TilingLayoutMode.ADAPTIVE_MASTER_STACK,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    private val lock = Any()

    // Protected by [lock].
    private var windows: List<ManagedWindow> = emptyList()
    private val iconCenters: MutableMap<String, Pair<Float, Float>> = HashMap()
    private var lastTimestampMs: Long = 0L
    private val confirmedFreeformTaskIds: MutableSet<Int> = HashSet()
    private val rejectedFullscreenTaskIds: MutableSet<Int> = HashSet()
    private val pendingDaemonLaunchTimesMs: MutableMap<String, Long> = HashMap()

    private val _allWindows = MutableStateFlow<List<ManagedWindow>>(emptyList())
    val allWindows: StateFlow<List<ManagedWindow>> = _allWindows.asStateFlow()

    private val _visibleWindows = MutableStateFlow<List<ManagedWindow>>(emptyList())
    val visibleWindows: StateFlow<List<ManagedWindow>> = _visibleWindows.asStateFlow()

    private val _minimizedWindows = MutableStateFlow<List<ManagedWindow>>(emptyList())
    val minimizedWindows: StateFlow<List<ManagedWindow>> = _minimizedWindows.asStateFlow()

    private val _activeSlots = MutableStateFlow<List<TileSlot>>(emptyList())
    val activeSlots: StateFlow<List<TileSlot>> = _activeSlots.asStateFlow()

    private val _isPrivilegedTilingActive = MutableStateFlow(false)
    val isPrivilegedTilingActive: StateFlow<Boolean> = _isPrivilegedTilingActive.asStateFlow()

    private val _chromeEligibleSlots = MutableStateFlow<List<TileSlot>>(emptyList())
    val chromeEligibleSlots: StateFlow<List<TileSlot>> = _chromeEligibleSlots.asStateFlow()

    private val _focusedWindowId = MutableStateFlow<String?>(null)
    val focusedWindowId: StateFlow<String?> = _focusedWindowId.asStateFlow()

    private val _maximizedWindowId = MutableStateFlow<String?>(null)
    val maximizedWindowId: StateFlow<String?> = _maximizedWindowId.asStateFlow()

    private val _layoutMode = MutableStateFlow(initialLayoutMode)
    val layoutMode: StateFlow<TilingLayoutMode> = _layoutMode.asStateFlow()

    private val _constraints = MutableStateFlow(initialConstraints)
    val constraints: StateFlow<LayoutConstraints> = _constraints.asStateFlow()

    private val _swapPreviewTargetId = MutableStateFlow<String?>(null)
    val swapPreviewTargetId: StateFlow<String?> = _swapPreviewTargetId.asStateFlow()

    fun setPrivilegedTilingActive(active: Boolean) {
        synchronized(lock) {
            if (_isPrivilegedTilingActive.value == active) return
            _isPrivilegedTilingActive.value = active
            if (!active) {
                confirmedFreeformTaskIds.clear()
                rejectedFullscreenTaskIds.clear()
                pendingDaemonLaunchTimesMs.clear()
            }
            publishLocked()
        }
    }

    fun updateConstraints(constraints: LayoutConstraints) {
        val actions: List<() -> Unit>
        synchronized(lock) {
            _constraints.value = constraints
            val slots = publishLocked()
            actions = if (_isPrivilegedTilingActive.value) {
                slots
                    .filter { it.taskId >= 0 }
                    .map { slot -> { platformActions.resizeTask(slot.taskId, slot.appContentRect) } }
            } else {
                emptyList()
            }
        }
        actions.forEach { it() }
    }

    fun registerTaskbarIconCenter(packageName: String, x: Float, y: Float) {
        if (packageName.isBlank()) return
        synchronized(lock) {
            val center = x to y
            iconCenters[packageName] = center
            if (windows.any { it.packageName == packageName }) {
                windows = windows.map { window ->
                    if (window.packageName == packageName) {
                        window.copy(taskbarIconCenter = center)
                    } else {
                        window
                    }
                }
                publishLocked()
            }
        }
    }

    fun launchApp(app: AppInfo, fallbackIconCenter: Pair<Float, Float>? = null) {
        if (app.packageName.isBlank()) return
        val actions = ArrayList<() -> Unit>()

        synchronized(lock) {
            val now = nextTimestampLocked()
            val prevSlots = _activeSlots.value.associateBy { it.windowId }
            val existing = findMatchingWindowLocked(
                windowId = app.componentKey,
                packageName = app.packageName,
                taskId = -1
            )
            val resolvedIcon = iconCenters[app.packageName]
                ?: fallbackIconCenter
                ?: existing?.taskbarIconCenter
                ?: defaultDockCenterLocked()

            val targetWindow = if (existing != null) {
                existing.copy(
                    className = app.className.ifBlank { existing.className },
                    label = app.label.ifBlank { existing.label },
                    isMinimized = false,
                    isMaximized = false,
                    lastFocusedMs = now,
                    taskbarIconCenter = resolvedIcon
                )
            } else {
                ManagedWindow(
                    id = app.componentKey.ifBlank { app.packageName },
                    taskId = -1,
                    packageName = app.packageName,
                    className = app.className,
                    label = app.label.ifBlank { app.packageName },
                    isMinimized = false,
                    isMaximized = false,
                    lastFocusedMs = now,
                    taskbarIconCenter = resolvedIcon
                )
            }

            if (existing != null && !existing.isMinimized) {
                // Already visible: bring to front and clear maximize on any other tile.
                windows = windows.map { w ->
                    when {
                        w.id == existing.id -> targetWindow.copy(isMaximized = existing.isMaximized)
                        w.isMaximized -> w.copy(isMaximized = false)
                        else -> w
                    }
                }
                _focusedWindowId.value = existing.id
                if (_isPrivilegedTilingActive.value &&
                    targetWindow.taskId !in confirmedFreeformTaskIds &&
                    targetWindow.taskId !in rejectedFullscreenTaskIds
                ) {
                    pendingDaemonLaunchTimesMs[targetWindow.id] = clockMs()
                }
                val newSlots = publishLocked()
                enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)

                val slot = newSlots.find { it.windowId == existing.id }
                if (existing.taskId >= 0) {
                    actions.add { platformActions.focusTask(existing.taskId) }
                } else if (slot != null) {
                    actions.add {
                        platformActions.launchFreeform(
                            targetWindow.packageName,
                            targetWindow.className,
                            slot.appContentRect
                        )
                    }
                }
                actions.add { platformActions.onDesktopVisibilityChanged(false) }
            } else {
                // Opening new or restoring a minimized window under the 6-tile cap.
                val visibleBefore = windows
                    .filterNot { it.isMinimized }
                    .map { if (it.isMaximized) it.copy(isMaximized = false) else it }
                val plan = TilingLayoutEngine.planOpenWindow(visibleBefore, targetWindow)
                val evicted = plan.evictedWindow

                val minimizedPool = windows
                    .filter { it.isMinimized && it.id != targetWindow.id }
                    .toMutableList()
                if (evicted != null) {
                    minimizedPool.add(evicted.copy(isMinimized = true, isMaximized = false))
                    clearTaskChromeTrackingLocked(evicted)
                    val evictedSlot = prevSlots[evicted.id]
                    val evictedIcon = iconCenters[evicted.packageName]
                        ?: evicted.taskbarIconCenter
                        ?: defaultDockCenterLocked()
                    if (evictedSlot != null) {
                        actions.add {
                            platformActions.playGenieMinimize(
                                evictedSlot.fullSlotRect,
                                evictedIcon.first,
                                evictedIcon.second,
                                evicted.label
                            )
                        }
                    }
                    if (evicted.taskId >= 0) {
                        actions.add { platformActions.minimizeTask(evicted.taskId) }
                    }
                }

                windows = plan.newVisible + minimizedPool
                _focusedWindowId.value = targetWindow.id
                if (_isPrivilegedTilingActive.value &&
                    targetWindow.taskId !in confirmedFreeformTaskIds &&
                    targetWindow.taskId !in rejectedFullscreenTaskIds
                ) {
                    pendingDaemonLaunchTimesMs[targetWindow.id] = clockMs()
                }
                val newSlots = publishLocked()

                enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = targetWindow.id, actions = actions)

                val newSlot = newSlots.find { it.windowId == targetWindow.id }
                if (newSlot != null) {
                    actions.add {
                        platformActions.playGenieOpen(
                            newSlot.fullSlotRect,
                            resolvedIcon.first,
                            resolvedIcon.second,
                            targetWindow.label
                        )
                    }
                    if (targetWindow.taskId >= 0) {
                        actions.add { platformActions.resizeTask(targetWindow.taskId, newSlot.appContentRect) }
                        actions.add { platformActions.focusTask(targetWindow.taskId) }
                    } else {
                        actions.add {
                            platformActions.launchFreeform(
                                targetWindow.packageName,
                                targetWindow.className,
                                newSlot.appContentRect
                            )
                        }
                    }
                }
                actions.add { platformActions.onDesktopVisibilityChanged(false) }
            }
        }

        actions.forEach { it() }
    }

    fun minimizeWindow(windowId: String) {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            val target = windows.find { it.id == windowId } ?: return
            if (target.isMinimized) return

            val prevSlots = _activeSlots.value.associateBy { it.windowId }
            val sourceSlot = prevSlots[windowId]
            val iconCenter = iconCenters[target.packageName]
                ?: target.taskbarIconCenter
                ?: defaultDockCenterLocked()

            windows = windows.map { w ->
                if (w.id == windowId) w.copy(isMinimized = true, isMaximized = false) else w
            }
            clearTaskChromeTrackingLocked(target)
            if (_swapPreviewTargetId.value == windowId) {
                _swapPreviewTargetId.value = null
            }

            val nextFocused = windows
                .filterNot { it.isMinimized }
                .maxByOrNull { it.lastFocusedMs }
            if (_focusedWindowId.value == windowId) {
                _focusedWindowId.value = nextFocused?.id
            }

            val newSlots = publishLocked()
            if (sourceSlot != null) {
                actions.add {
                    platformActions.playGenieMinimize(
                        sourceSlot.fullSlotRect,
                        iconCenter.first,
                        iconCenter.second,
                        target.label
                    )
                }
            }
            if (target.taskId >= 0) {
                actions.add { platformActions.minimizeTask(target.taskId) }
            }

            enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)

            if (newSlots.isEmpty()) {
                actions.add { platformActions.onDesktopVisibilityChanged(true) }
            } else if (nextFocused != null && nextFocused.taskId >= 0) {
                actions.add { platformActions.focusTask(nextFocused.taskId) }
            }
        }
        actions.forEach { it() }
    }

    fun restoreWindow(windowId: String) {
        val actions = ArrayList<() -> Unit>()
        var delegateFocus = false
        synchronized(lock) {
            val target = windows.find { it.id == windowId } ?: return
            if (!target.isMinimized) {
                delegateFocus = true
            } else {
                val now = nextTimestampLocked()
                val prevSlots = _activeSlots.value.associateBy { it.windowId }
                val resolvedIcon = iconCenters[target.packageName]
                    ?: target.taskbarIconCenter
                    ?: defaultDockCenterLocked()
                val restored = target.copy(
                    isMinimized = false,
                    isMaximized = false,
                    lastFocusedMs = now,
                    taskbarIconCenter = resolvedIcon
                )

                val visibleBefore = windows
                    .filterNot { it.isMinimized }
                    .map { if (it.isMaximized) it.copy(isMaximized = false) else it }
                val plan = TilingLayoutEngine.planOpenWindow(visibleBefore, restored)
                val evicted = plan.evictedWindow

                val minimizedPool = windows
                    .filter { it.isMinimized && it.id != windowId }
                    .toMutableList()
                if (evicted != null) {
                    minimizedPool.add(evicted.copy(isMinimized = true, isMaximized = false))
                    clearTaskChromeTrackingLocked(evicted)
                    val evictedSlot = prevSlots[evicted.id]
                    val evictedIcon = iconCenters[evicted.packageName]
                        ?: evicted.taskbarIconCenter
                        ?: defaultDockCenterLocked()
                    if (evictedSlot != null) {
                        actions.add {
                            platformActions.playGenieMinimize(
                                evictedSlot.fullSlotRect,
                                evictedIcon.first,
                                evictedIcon.second,
                                evicted.label
                            )
                        }
                    }
                    if (evicted.taskId >= 0) {
                        actions.add { platformActions.minimizeTask(evicted.taskId) }
                    }
                }

                windows = plan.newVisible + minimizedPool
                _focusedWindowId.value = windowId
                if (_isPrivilegedTilingActive.value &&
                    restored.taskId !in confirmedFreeformTaskIds &&
                    restored.taskId !in rejectedFullscreenTaskIds
                ) {
                    pendingDaemonLaunchTimesMs[restored.id] = clockMs()
                }
                val newSlots = publishLocked()

                enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = windowId, actions = actions)

                val newSlot = newSlots.find { it.windowId == windowId }
                if (newSlot != null) {
                    actions.add {
                        platformActions.playGenieOpen(
                            newSlot.fullSlotRect,
                            resolvedIcon.first,
                            resolvedIcon.second,
                            restored.label
                        )
                    }
                    if (restored.taskId >= 0) {
                        actions.add { platformActions.resizeTask(restored.taskId, newSlot.appContentRect) }
                        actions.add { platformActions.focusTask(restored.taskId) }
                    } else {
                        actions.add {
                            platformActions.launchFreeform(
                                restored.packageName,
                                restored.className,
                                newSlot.appContentRect
                            )
                        }
                    }
                }
                actions.add { platformActions.onDesktopVisibilityChanged(false) }
            }
        }
        if (delegateFocus) {
            focusWindow(windowId)
        } else {
            actions.forEach { it() }
        }
    }

    fun toggleMaximizeWindow(windowId: String) {
        val actions = ArrayList<() -> Unit>()
        var delegateRestore = false
        synchronized(lock) {
            val target = windows.find { it.id == windowId } ?: return
            if (target.isMinimized) {
                delegateRestore = true
            } else {
                val now = nextTimestampLocked()
                val prevSlots = _activeSlots.value.associateBy { it.windowId }
                val nextMaximized = !target.isMaximized

                windows = windows.map { w ->
                    when {
                        w.id == windowId -> w.copy(isMaximized = nextMaximized, lastFocusedMs = now)
                        nextMaximized && w.isMaximized -> w.copy(isMaximized = false)
                        else -> w
                    }
                }
                _focusedWindowId.value = windowId
                val newSlots = publishLocked()

                enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)
                if (target.taskId >= 0) {
                    actions.add { platformActions.focusTask(target.taskId) }
                }
            }
        }
        if (delegateRestore) {
            restoreWindow(windowId)
        } else {
            actions.forEach { it() }
        }
    }

    fun closeWindow(windowId: String) {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            val target = windows.find { it.id == windowId } ?: return
            val prevSlots = _activeSlots.value.associateBy { it.windowId }

            windows = windows.filterNot { it.id == windowId }
            clearTaskChromeTrackingLocked(target)
            if (_swapPreviewTargetId.value == windowId) {
                _swapPreviewTargetId.value = null
            }

            val nextFocused = windows
                .filterNot { it.isMinimized }
                .maxByOrNull { it.lastFocusedMs }
            if (_focusedWindowId.value == windowId) {
                _focusedWindowId.value = nextFocused?.id
            }

            val newSlots = publishLocked()
            if (target.taskId >= 0) {
                actions.add { platformActions.closeTask(target.taskId) }
            }

            enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)
            if (newSlots.isEmpty()) {
                actions.add { platformActions.onDesktopVisibilityChanged(true) }
            } else if (nextFocused != null && nextFocused.taskId >= 0) {
                actions.add { platformActions.focusTask(nextFocused.taskId) }
            }
        }
        actions.forEach { it() }
    }

    fun focusWindow(windowId: String) {
        val actions = ArrayList<() -> Unit>()
        var shouldRestore = false
        synchronized(lock) {
            val target = windows.find { it.id == windowId } ?: return
            if (target.isMinimized) {
                shouldRestore = true
            } else {
                val now = nextTimestampLocked()
                val prevSlots = _activeSlots.value.associateBy { it.windowId }
                windows = windows.map { w ->
                    when {
                        w.id == windowId -> w.copy(lastFocusedMs = now)
                        w.isMaximized -> w.copy(isMaximized = false)
                        else -> w
                    }
                }
                _focusedWindowId.value = windowId
                val newSlots = publishLocked()
                enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)
                if (target.taskId >= 0) {
                    actions.add { platformActions.focusTask(target.taskId) }
                }
                actions.add { platformActions.onDesktopVisibilityChanged(false) }
            }
        }
        if (shouldRestore) {
            restoreWindow(windowId)
        } else {
            actions.forEach { it() }
        }
    }

    fun showDesktop() {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            val prevSlots = _activeSlots.value.associateBy { it.windowId }
            val visibleBefore = windows.filterNot { it.isMinimized }
            for (win in visibleBefore) {
                val slot = prevSlots[win.id]
                val iconCenter = iconCenters[win.packageName]
                    ?: win.taskbarIconCenter
                    ?: defaultDockCenterLocked()
                if (slot != null) {
                    actions.add {
                        platformActions.playGenieMinimize(
                            slot.fullSlotRect,
                            iconCenter.first,
                            iconCenter.second,
                            win.label
                        )
                    }
                }
                if (win.taskId >= 0) {
                    actions.add { platformActions.minimizeTask(win.taskId) }
                }
            }
            windows = windows.map { it.copy(isMinimized = true, isMaximized = false) }
            confirmedFreeformTaskIds.clear()
            rejectedFullscreenTaskIds.clear()
            pendingDaemonLaunchTimesMs.clear()
            _focusedWindowId.value = null
            _swapPreviewTargetId.value = null
            publishLocked()
            actions.add { platformActions.onDesktopVisibilityChanged(true) }
        }
        actions.forEach { it() }
    }

    fun swapTileOrder(sourceWindowId: String, targetWindowId: String) {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            _swapPreviewTargetId.value = null
            if (sourceWindowId == targetWindowId) return

            val srcIdx = windows.indexOfFirst { it.id == sourceWindowId && !it.isMinimized }
            val dstIdx = windows.indexOfFirst { it.id == targetWindowId && !it.isMinimized }
            if (srcIdx < 0 || dstIdx < 0) return

            val prevSlots = _activeSlots.value.associateBy { it.windowId }
            val mutable = windows.toMutableList()
            val src = mutable[srcIdx]
            val dst = mutable[dstIdx]

            if (_layoutMode.value == TilingLayoutMode.FREEFORM) {
                val srcBounds = prevSlots[src.id]?.fullSlotRect ?: src.freeformBounds
                val dstBounds = prevSlots[dst.id]?.fullSlotRect ?: dst.freeformBounds
                mutable[srcIdx] = dst.copy(freeformBounds = srcBounds)
                mutable[dstIdx] = src.copy(freeformBounds = dstBounds)
            } else {
                mutable[srcIdx] = dst
                mutable[dstIdx] = src
            }

            windows = mutable
            val newSlots = publishLocked()
            enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)
        }
        actions.forEach { it() }
    }

    fun moveFreeformWindow(windowId: String, dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            if (_layoutMode.value != TilingLayoutMode.FREEFORM) return
            val targetIdx = windows.indexOfFirst { it.id == windowId && !it.isMinimized }
            if (targetIdx < 0) return
            val target = windows[targetIdx]
            if (target.isMaximized) return

            val currentConstraints = _constraints.value
            val usableArea = TilingLayoutEngine.computeUsableArea(currentConstraints)
            val visibleList = windows.filterNot { it.isMinimized }
            val visibleIdx = visibleList.indexOfFirst { it.id == windowId }.coerceAtLeast(0)

            val baseBounds = target.freeformBounds
                ?: TilingLayoutEngine.defaultFreeformBounds(
                    index = visibleIdx,
                    totalCount = visibleList.size,
                    constraints = currentConstraints
                )
            val shifted = PixelRect(
                left = baseBounds.left + dx,
                top = baseBounds.top + dy,
                right = baseBounds.right + dx,
                bottom = baseBounds.bottom + dy
            )
            val clamped = TilingLayoutEngine.clampToUsableArea(shifted, usableArea)

            val mutable = windows.toMutableList()
            mutable[targetIdx] = target.copy(freeformBounds = clamped)
            windows = mutable
            val newSlots = publishLocked()
            val slot = newSlots.find { it.windowId == windowId }
            if (slot != null && slot.taskId >= 0) {
                actions.add { platformActions.resizeTask(slot.taskId, slot.appContentRect) }
            }
        }
        actions.forEach { it() }
    }

    fun setLayoutMode(mode: TilingLayoutMode) {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            if (_layoutMode.value == mode && windows.none { it.isMaximized }) return
            _layoutMode.value = mode
            if (windows.any { it.isMaximized }) {
                windows = windows.map { it.copy(isMaximized = false) }
            }
            val newSlots = publishLocked()
            newSlots
                .filter { it.taskId >= 0 }
                .forEach { slot ->
                    actions.add { platformActions.resizeTask(slot.taskId, slot.appContentRect) }
                }
        }
        actions.forEach { it() }
    }

    fun cycleLayoutMode() {
        setLayoutMode(_layoutMode.value.next())
    }

    fun onExternalTaskDetected(packageName: String, label: String, taskId: Int = -1) {
        if (packageName.isBlank()) return
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            val now = nextTimestampLocked()
            val prevSlots = _activeSlots.value.associateBy { it.windowId }
            val existing = findMatchingWindowLocked(
                windowId = null,
                packageName = packageName,
                taskId = taskId
            )
            val resolvedIcon = iconCenters[packageName] ?: existing?.taskbarIconCenter

            if (existing != null) {
                val updated = existing.copy(
                    taskId = if (taskId >= 0) taskId else existing.taskId,
                    label = label.ifBlank { existing.label },
                    isMinimized = false,
                    lastFocusedMs = now,
                    taskbarIconCenter = resolvedIcon
                )
                if (existing.isMinimized) {
                    val visibleBefore = windows.filterNot { it.isMinimized }
                    val plan = TilingLayoutEngine.planOpenWindow(visibleBefore, updated)
                    val evicted = plan.evictedWindow
                    val minimizedPool = windows
                        .filter { it.isMinimized && it.id != existing.id }
                        .toMutableList()
                    if (evicted != null) {
                        minimizedPool.add(evicted.copy(isMinimized = true, isMaximized = false))
                        clearTaskChromeTrackingLocked(evicted)
                        if (evicted.taskId >= 0) {
                            actions.add { platformActions.minimizeTask(evicted.taskId) }
                        }
                    }
                    windows = plan.newVisible + minimizedPool
                } else {
                    windows = windows.map { if (it.id == existing.id) updated else it }
                }
                _focusedWindowId.value = existing.id
                val newSlots = publishLocked()
                enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)
                val boundSlot = newSlots.find { it.windowId == existing.id }
                if (boundSlot != null && updated.taskId >= 0 && existing.taskId < 0) {
                    actions.add { platformActions.resizeTask(updated.taskId, boundSlot.appContentRect) }
                }
                actions.add { platformActions.onDesktopVisibilityChanged(false) }
            } else {
                val newWindow = ManagedWindow(
                    id = if (taskId >= 0) "$packageName#$taskId" else packageName,
                    taskId = taskId,
                    packageName = packageName,
                    className = "",
                    label = label.ifBlank { packageName },
                    isMinimized = false,
                    isMaximized = false,
                    lastFocusedMs = now,
                    taskbarIconCenter = resolvedIcon
                )
                val visibleBefore = windows
                    .filterNot { it.isMinimized }
                    .map { if (it.isMaximized) it.copy(isMaximized = false) else it }
                val plan = TilingLayoutEngine.planOpenWindow(visibleBefore, newWindow)
                val evicted = plan.evictedWindow
                val minimizedPool = windows.filter { it.isMinimized }.toMutableList()
                if (evicted != null) {
                    minimizedPool.add(evicted.copy(isMinimized = true, isMaximized = false))
                    clearTaskChromeTrackingLocked(evicted)
                    if (evicted.taskId >= 0) {
                        actions.add { platformActions.minimizeTask(evicted.taskId) }
                    }
                }
                windows = plan.newVisible + minimizedPool
                _focusedWindowId.value = newWindow.id
                val newSlots = publishLocked()
                newSlots
                    .filter { it.taskId >= 0 }
                    .forEach { slot ->
                        actions.add { platformActions.resizeTask(slot.taskId, slot.appContentRect) }
                    }
                actions.add { platformActions.onDesktopVisibilityChanged(false) }
            }
        }
        actions.forEach { it() }
    }

    fun syncFromPlatform() {
        platformActions.queryVisibleTasks { tasks ->
            val actions = ArrayList<() -> Unit>()
            synchronized(lock) {
                if (tasks.isEmpty()) {
                    val hadState = confirmedFreeformTaskIds.isNotEmpty() || rejectedFullscreenTaskIds.isNotEmpty()
                    confirmedFreeformTaskIds.clear()
                    rejectedFullscreenTaskIds.clear()
                    val expiredPending = expirePendingLaunchesLocked()
                    if (hadState || expiredPending) {
                        publishLocked()
                    }
                    return@synchronized
                }
                val prevSlots = _activeSlots.value.associateBy { it.windowId }
                val seenTaskIds = HashSet<Int>()
                val c = _constraints.value
                var changed = false
                var chromeStateChanged = false

                for (info in tasks) {
                    val taskId = info.taskId
                    val pkg = info.packageName
                    val rect = info.bounds
                    if (taskId < 0 || pkg.isBlank() || !seenTaskIds.add(taskId)) continue

                    val looksTiled = !rect.isEmpty() && (
                        rect.height < (c.displayHeight * 0.96f).toInt() ||
                            rect.width < (c.displayWidth * 0.96f).toInt()
                    )
                    if (info.isFreeform || looksTiled) {
                        if (confirmedFreeformTaskIds.add(taskId)) chromeStateChanged = true
                        if (rejectedFullscreenTaskIds.remove(taskId)) chromeStateChanged = true
                    } else {
                        if (confirmedFreeformTaskIds.remove(taskId)) chromeStateChanged = true
                        if (rejectedFullscreenTaskIds.add(taskId)) chromeStateChanged = true
                    }

                    val existing = findMatchingWindowLocked(
                        windowId = null,
                        packageName = pkg,
                        taskId = taskId
                    )
                    if (existing != null) {
                        if (pendingDaemonLaunchTimesMs.remove(existing.id) != null) {
                            chromeStateChanged = true
                        }
                        val nextBounds = if (_layoutMode.value == TilingLayoutMode.FREEFORM && !rect.isEmpty()) {
                            TilingLayoutEngine.clampToUsableArea(
                                rect,
                                TilingLayoutEngine.computeUsableArea(c)
                            )
                        } else {
                            existing.freeformBounds
                        }
                        if (existing.taskId != taskId || existing.freeformBounds != nextBounds) {
                            windows = windows.map { w ->
                                if (w.id == existing.id) {
                                    w.copy(taskId = taskId, freeformBounds = nextBounds)
                                } else {
                                    w
                                }
                            }
                            changed = true
                        }
                    } else {
                        val now = nextTimestampLocked()
                        val newWindow = ManagedWindow(
                            id = "$pkg#$taskId",
                            taskId = taskId,
                            packageName = pkg,
                            className = "",
                            label = pkg.substringAfterLast('.').ifBlank { pkg },
                            isMinimized = false,
                            isMaximized = false,
                            lastFocusedMs = now,
                            freeformBounds = if (!rect.isEmpty()) rect else null,
                            taskbarIconCenter = iconCenters[pkg]
                        )
                        if (pendingDaemonLaunchTimesMs.remove(newWindow.id) != null) {
                            chromeStateChanged = true
                        }
                        val visibleBefore = windows.filterNot { it.isMinimized }
                        val plan = TilingLayoutEngine.planOpenWindow(visibleBefore, newWindow)
                        val minimizedPool = windows.filter { it.isMinimized }.toMutableList()
                        plan.evictedWindow?.let { evicted ->
                            minimizedPool.add(evicted.copy(isMinimized = true, isMaximized = false))
                            clearTaskChromeTrackingLocked(evicted)
                            if (evicted.taskId >= 0) {
                                actions.add { platformActions.minimizeTask(evicted.taskId) }
                            }
                        }
                        windows = plan.newVisible + minimizedPool
                        changed = true
                    }
                }

                if (confirmedFreeformTaskIds.retainAll(seenTaskIds)) {
                    chromeStateChanged = true
                }
                if (rejectedFullscreenTaskIds.retainAll(seenTaskIds)) {
                    chromeStateChanged = true
                }
                if (expirePendingLaunchesLocked()) {
                    chromeStateChanged = true
                }

                if (changed) {
                    val newSlots = publishLocked()
                    enqueueChangedResizes(prevSlots, newSlots, excludeWindowId = null, actions = actions)
                } else if (chromeStateChanged) {
                    publishLocked()
                }
            }
            actions.forEach { it() }
        }
    }

    fun findSwapTarget(x: Float, y: Float, excludeWindowId: String): String? {
        return _activeSlots.value.firstOrNull { slot ->
            slot.windowId != excludeWindowId && slot.fullSlotRect.contains(x, y)
        }?.windowId
    }

    fun setSwapPreviewTarget(windowId: String?) {
        _swapPreviewTargetId.update { windowId }
    }

    private fun findMatchingWindowLocked(
        windowId: String?,
        packageName: String,
        taskId: Int
    ): ManagedWindow? {
        if (taskId >= 0) {
            windows.firstOrNull { it.taskId == taskId }?.let { return it }
        }
        if (!windowId.isNullOrBlank()) {
            windows.firstOrNull { it.id == windowId }?.let { return it }
        }
        // Prefer binding to an unattached pending launch entry before matching another task.
        windows.firstOrNull { it.packageName == packageName && it.taskId < 0 }?.let { return it }
        return windows.firstOrNull { it.packageName == packageName }
    }

    private fun publishLocked(): List<TileSlot> {
        val visible = windows.filterNot { it.isMinimized }
        val minimized = windows.filter { it.isMinimized }
        val slots = TilingLayoutEngine.computeSlots(visible, _layoutMode.value, _constraints.value)
        val maximizedId = visible.firstOrNull { it.isMaximized }?.id
        val chromeSlots = computeChromeEligibleSlotsLocked(slots, visible)

        _allWindows.value = windows
        _visibleWindows.value = visible
        _minimizedWindows.value = minimized
        _activeSlots.value = slots
        _chromeEligibleSlots.value = chromeSlots
        _maximizedWindowId.value = maximizedId
        return slots
    }

    private fun computeChromeEligibleSlotsLocked(
        slots: List<TileSlot>,
        visible: List<ManagedWindow>
    ): List<TileSlot> {
        if (!_isPrivilegedTilingActive.value) {
            pendingDaemonLaunchTimesMs.clear()
            return emptyList()
        }
        if (slots.isEmpty()) return emptyList()

        val now = clockMs()
        val visibleById = visible.associateBy { it.id }
        return slots.filter { slot ->
            val win = visibleById[slot.windowId] ?: return@filter false
            when {
                win.taskId >= 0 && win.taskId in confirmedFreeformTaskIds -> true
                win.taskId in rejectedFullscreenTaskIds -> false
                else -> {
                    val pendingAt = pendingDaemonLaunchTimesMs[win.id]
                    val inGrace = pendingAt != null && (now - pendingAt) in 0L..PENDING_CONFIRM_GRACE_MS
                    if (pendingAt != null && !inGrace) {
                        pendingDaemonLaunchTimesMs.remove(win.id)
                    }
                    inGrace
                }
            }
        }
    }

    private fun expirePendingLaunchesLocked(): Boolean {
        if (pendingDaemonLaunchTimesMs.isEmpty()) return false
        val now = clockMs()
        return pendingDaemonLaunchTimesMs.entries.removeAll { (_, pendingAt) ->
            (now - pendingAt) !in 0L..PENDING_CONFIRM_GRACE_MS
        }
    }

    private fun clearTaskChromeTrackingLocked(window: ManagedWindow) {
        pendingDaemonLaunchTimesMs.remove(window.id)
        if (window.taskId >= 0) {
            confirmedFreeformTaskIds.remove(window.taskId)
            rejectedFullscreenTaskIds.remove(window.taskId)
        }
    }

    private fun enqueueChangedResizes(
        prevSlots: Map<String, TileSlot>,
        newSlots: List<TileSlot>,
        excludeWindowId: String?,
        actions: MutableList<() -> Unit>
    ) {
        for (slot in newSlots) {
            if (slot.taskId < 0 || slot.windowId == excludeWindowId) continue
            val prev = prevSlots[slot.windowId]
            if (prev == null || prev.appContentRect != slot.appContentRect || prev.taskId != slot.taskId) {
                actions.add { platformActions.resizeTask(slot.taskId, slot.appContentRect) }
            }
        }
    }

    private fun nextTimestampLocked(): Long {
        val candidate = max(clockMs(), lastTimestampMs + 1L)
        lastTimestampMs = candidate
        return candidate
    }

    private fun defaultDockCenterLocked(): Pair<Float, Float> {
        val c = _constraints.value
        val x = c.displayWidth * 0.5f
        val y = (c.displayHeight - c.taskbarReservedBottomPx * 0.5f).coerceAtLeast(0f)
        return x to y
    }

    companion object {
        const val PENDING_CONFIRM_GRACE_MS = 3000L

        fun defaultConstraints(
            displayWidth: Int = 2400,
            displayHeight: Int = 1080,
            statusBarInsetPx: Int = 0,
            taskbarReservedBottomPx: Int = 96,
            titlebarHeightPx: Int = 88,
            gapPx: Int = 12
        ): LayoutConstraints = LayoutConstraints(
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            statusBarInsetPx = statusBarInsetPx,
            taskbarReservedBottomPx = taskbarReservedBottomPx,
            titlebarHeightPx = titlebarHeightPx,
            gapPx = gapPx,
            sidePaddingPx = gapPx
        )
    }
}
