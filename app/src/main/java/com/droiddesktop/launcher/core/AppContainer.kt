package com.droiddesktop.launcher.core

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Remove
import com.droiddesktop.launcher.daemon.AdbPairingNotificationHelper
import com.droiddesktop.launcher.daemon.AppScalePreset
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.daemon.DaemonTaskInfo
import com.droiddesktop.launcher.daemon.DensitySelfHealPolicy
import com.droiddesktop.launcher.daemon.FloatingPairingOverlay
import com.droiddesktop.launcher.daemon.LocalShellDaemonBridge
import com.droiddesktop.launcher.ime.DroidDesktopNullImeService
import com.droiddesktop.launcher.ime.FloatingFullKeyboardOverlay
import com.droiddesktop.launcher.ime.KeyboardKeyDispatcher
import com.droiddesktop.launcher.ime.KeyboardResizeHandle
import com.droiddesktop.launcher.ime.KeyboardScale
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.InputBackend
import com.droiddesktop.launcher.input.InputInjectionBridge
import com.droiddesktop.launcher.input.LiquidCursorOverlay
import com.droiddesktop.launcher.input.OtgDeviceMonitor
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.input.OverlayHitTestRegistry
import com.droiddesktop.launcher.input.OverlayTrackpadController
import com.droiddesktop.launcher.input.OverlayTrackpadPolicy
import com.droiddesktop.launcher.input.toAndroidPointerIconType
import com.droiddesktop.launcher.input.toHoverContext
import com.droiddesktop.launcher.shader.GenieEffectOverlay
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.LiquidGlassShaderEngine
import com.droiddesktop.launcher.tiling.AutoTilingCoordinator
import com.droiddesktop.launcher.tiling.GhostFrameOverlay
import com.droiddesktop.launcher.tiling.LayoutConstraints
import com.droiddesktop.launcher.tiling.ManagedWindow
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.ResizeEdge
import com.droiddesktop.launcher.tiling.ResizeMath
import com.droiddesktop.launcher.tiling.SystemSafeInsets
import com.droiddesktop.launcher.tiling.TileSlot
import com.droiddesktop.launcher.tiling.TilingLayoutEngine
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import com.droiddesktop.launcher.tiling.TilingPlatformActions
import com.droiddesktop.launcher.tiling.TitlebarHitTarget
import com.droiddesktop.launcher.tiling.WindowChromeOverlayManager
import com.droiddesktop.launcher.ui.ContextMenuAction
import com.droiddesktop.launcher.ui.ContextMenuRequest
import com.droiddesktop.launcher.ui.DesktopActivity
import com.droiddesktop.launcher.ui.FloatingTaskbarOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Manual dependency-injection container wiring all DroidDesktop v0.2 subsystems together:
 * built-in Wireless Debugging ADB daemon (UID 2000), OTG hardware mouse monitor, CanvaLite
 * overlay trackpad & cursor, AGSL shaders, auto-tiling, Null IME, floating keyboard,
 * taskbar, popups, and freeform-only window chrome.
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsStore: SettingsStore = SettingsStore(appContext)
    val memoryGuard: MemoryGuard = MemoryGuard(appContext)
    val installedAppsRepository: InstalledAppsRepository = InstalledAppsRepository(appContext)
    val sensorTiltTracker: SensorTiltTracker = SensorTiltTracker(appContext)
    val daemonBridge: LocalShellDaemonBridge = LocalShellDaemonBridge(appContext)
    val otgDeviceMonitor: OtgDeviceMonitor = OtgDeviceMonitor(appContext)
    val shaderEngine: LiquidGlassShaderEngine = LiquidGlassShaderEngine.shared
    val hitTestRegistry: OverlayHitTestRegistry = OverlayHitTestRegistry()

    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val inputMethodManager: InputMethodManager? = appContext.getSystemService(InputMethodManager::class.java)

    val inputBridge: InputInjectionBridge = InputInjectionBridge(
        hitTestRegistry = hitTestRegistry,
        onCursorMoved = { x, y -> shaderEngine.updateCursorPosition(x, y) }
    )

    val overlayTrackpadController: OverlayTrackpadController = OverlayTrackpadController(
        context = appContext,
        inputBridge = inputBridge,
        scope = appScope,
        density = appContext.resources.displayMetrics.density
    )

    val ghostFrameOverlay: GhostFrameOverlay = GhostFrameOverlay(appContext)

    val genieOverlay: GenieEffectOverlay = GenieEffectOverlay(appContext, shaderEngine)

    private val _isStartMenuOpen = MutableStateFlow(false)
    val isStartMenuOpen: StateFlow<Boolean> = _isStartMenuOpen.asStateFlow()

    private val _isControlPanelOpen = MutableStateFlow(false)
    val isControlPanelOpen: StateFlow<Boolean> = _isControlPanelOpen.asStateFlow()

    private val _isVirtualKeyboardOpen = MutableStateFlow(false)
    val isVirtualKeyboardOpen: StateFlow<Boolean> = _isVirtualKeyboardOpen.asStateFlow()

    private val _isSetupWizardOpen = MutableStateFlow(false)
    val isSetupWizardOpen: StateFlow<Boolean> = _isSetupWizardOpen.asStateFlow()

    private val _isSystemSettingsOpen = MutableStateFlow(false)
    val isSystemSettingsOpen: StateFlow<Boolean> = _isSystemSettingsOpen.asStateFlow()

    private val _systemSettingsInitialSection = MutableStateFlow("system")
    val systemSettingsInitialSection: StateFlow<String> = _systemSettingsInitialSection.asStateFlow()

    private val _isExitConfirmOpen = MutableStateFlow(false)
    val isExitConfirmOpen: StateFlow<Boolean> = _isExitConfirmOpen.asStateFlow()

    private val _isCleanExitInProgress = MutableStateFlow(false)
    val isCleanExitInProgress: StateFlow<Boolean> = _isCleanExitInProgress.asStateFlow()

    @Volatile
    private var exitedToOtherLauncher: Boolean = false

    private val _isPairingOverlayOpen = MutableStateFlow(false)
    val isPairingOverlayOpen: StateFlow<Boolean> = _isPairingOverlayOpen.asStateFlow()

    private val _contextMenuState = MutableStateFlow<ContextMenuRequest?>(null)
    val contextMenuState: StateFlow<ContextMenuRequest?> = _contextMenuState.asStateFlow()

    private val _currentDisplaySize = MutableStateFlow(readInitialDisplaySize(appContext))
    val currentDisplaySize: StateFlow<Pair<Int, Int>> = _currentDisplaySize.asStateFlow()

    private val _safeInsets = MutableStateFlow(DisplayInsetsReader.read(appContext))
    val safeInsets: StateFlow<SystemSafeInsets> = _safeInsets.asStateFlow()

    private val _volumeFraction = MutableStateFlow(readVolumeFraction())
    val volumeFraction: StateFlow<Float> = _volumeFraction.asStateFlow()

    private val _brightnessFraction = MutableStateFlow(readBrightnessFraction())
    val brightnessFraction: StateFlow<Float> = _brightnessFraction.asStateFlow()

    private val _taskbarAttached = MutableStateFlow(false)
    val taskbarAttached: StateFlow<Boolean> = _taskbarAttached.asStateFlow()

    private val _isActivityResumed = MutableStateFlow(false)
    val isActivityResumed: StateFlow<Boolean> = _isActivityResumed.asStateFlow()
    private val _isPairingWatchActive = MutableStateFlow(false)
    private val _otherHomeInForeground = MutableStateFlow(false)

    val floatingPairingOverlay: FloatingPairingOverlay = FloatingPairingOverlay(
        context = appContext,
        daemonBridge = daemonBridge,
        onUserClosed = {
            _isPairingWatchActive.value = false
            daemonBridge.discovery.stopDiscovery()
            AdbPairingNotificationHelper.dismiss(appContext)
        }
    ) { visible ->
        _isPairingOverlayOpen.value = visible
        syncOverlayTrackpadAndCursorState()
        if (visible) {
            bringCursorToFront()
        }
    }

    private data class DragAnchor(
        val startRawX: Float,
        val startRawY: Float,
        val initialBounds: PixelRect,
        val label: String,
        val edge: ResizeEdge = ResizeEdge.NONE,
        val showTouchBadge: Boolean = false
    )

    @Volatile
    private var lastFloatingKeyboardBounds: PixelRect? = null
    private val lastDragPositions = HashMap<String, Pair<Float, Float>>()
    private val dragAnchors = HashMap<String, DragAnchor>()
    private val dragPreviewBounds = HashMap<String, PixelRect>()
    private val resizeAnchors = HashMap<String, DragAnchor>()
    private val resizePreviewBounds = HashMap<String, PixelRect>()
    private var cursorOverlay: LiquidCursorOverlay? = null
    private var lastOverlayWindowManager: WindowManager? = null
    private var autoNullImeAttempted = false
    private var daemonTaskPollerJob: Job? = null
    private var densitySyncJob: Job? = null
    @Volatile
    private var physicalDisplayDpi: Int = 0
    private val _appliedSystemDensityDpi = MutableStateFlow<Int?>(null)
    private var lastObservedUiScalePercent: Int = settingsStore.settingsFlow.value.uiScalePercent
    private var lastObservedAppScalePreset: AppScalePreset =
        AppScalePreset.fromName(settingsStore.settingsFlow.value.appScalePreset)
    private var lastObservedHideNavBar: Boolean = settingsStore.settingsFlow.value.hideNavBarEnabled
    @Volatile
    private var lastUnroutedClickToastMs: Long = 0L
    @Volatile
    private var pendingTrackpadMode: Boolean? = null
    @Volatile
    private var pendingTrackpadTimestampMs: Long = 0L
    private var lastObservedUiScale: Float = Float.NaN
    private val _effectiveOverlayUiScale = MutableStateFlow(settingsStore.settingsFlow.value.uiScale)
    val effectiveOverlayUiScale: StateFlow<Float> = _effectiveOverlayUiScale.asStateFlow()
    private var lastObservedDensity: Float = appContext.resources.displayMetrics.density

    val tilingCoordinator: AutoTilingCoordinator = AutoTilingCoordinator(
        platformActions = object : TilingPlatformActions {
            override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) {
                launchAppWithBounds(pkg, cls, bounds)
            }

            override fun restoreFreeform(taskId: Int, pkg: String, cls: String, bounds: PixelRect) {
                val effectiveCls = cls.ifBlank {
                    installedAppsRepository.apps.value.firstOrNull { it.packageName == pkg }?.className.orEmpty()
                        .ifBlank {
                            appContext.packageManager.getLaunchIntentForPackage(pkg)?.component?.className.orEmpty()
                        }
                }
                if (daemonBridge.isReady) {
                    daemonBridge.restoreComponentInFreeform(
                        taskId,
                        pkg,
                        effectiveCls,
                        bounds.left,
                        bounds.top,
                        bounds.right,
                        bounds.bottom
                    )
                    appScope.launch {
                        delay(35L)
                        tilingCoordinator.syncFromPlatform()
                        delay(90L)
                        tilingCoordinator.syncFromPlatform()
                    }
                } else {
                    launchAppWithBounds(pkg, effectiveCls, bounds)
                }
            }

            override fun resizeTask(taskId: Int, bounds: PixelRect) {
                if (daemonBridge.isReady) {
                    daemonBridge.resizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
                }
            }

            override fun ensureFreeformMode(taskId: Int, bounds: PixelRect) {
                if (daemonBridge.isReady) {
                    daemonBridge.setTaskWindowingMode(
                        taskId,
                        WINDOWING_MODE_FREEFORM,
                        bounds.left,
                        bounds.top,
                        bounds.right,
                        bounds.bottom
                    )
                    daemonBridge.resizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
                }
            }

            override fun focusTask(taskId: Int) {
                if (daemonBridge.isReady) {
                    daemonBridge.focusTask(taskId)
                }
            }

            override fun focusTaskWithBounds(taskId: Int, bounds: PixelRect) {
                if (daemonBridge.isReady) {
                    daemonBridge.focusTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
                }
            }

            override fun minimizeTask(taskId: Int) {
                if (daemonBridge.isReady) {
                    daemonBridge.minimizeTask(taskId)
                }
            }

            override fun closeTask(taskId: Int) {
                if (daemonBridge.isReady) {
                    daemonBridge.closeTask(taskId)
                }
            }

            override fun queryVisibleTasks(onResult: (List<DaemonTaskInfo>) -> Unit) {
                if (!daemonBridge.isReady) {
                    onResult(emptyList())
                    return
                }
                daemonBridge.getVisibleTasks { tasks ->
                    onResult(
                        tasks.filter {
                            it.packageName.isNotBlank() && !isIgnoredSystemTaskPackage(it.packageName)
                        }
                    )
                }
            }

            override fun playGenieOpen(targetRect: PixelRect, iconX: Float, iconY: Float, label: String) {
                genieOverlay.playOpen(targetRect, iconX, iconY, label)
            }

            override fun playGenieMinimize(sourceRect: PixelRect, iconX: Float, iconY: Float, label: String) {
                genieOverlay.playMinimize(sourceRect, iconX, iconY, label)
            }

            override fun onDesktopVisibilityChanged(isDesktopVisible: Boolean) {
                shaderEngine.setDesktopVisible(isDesktopVisible)
            }
        },
        initialConstraints = buildConstraints(
            context = appContext,
            widthPx = _currentDisplaySize.value.first,
            heightPx = _currentDisplaySize.value.second,
            uiScale = _effectiveOverlayUiScale.value
        ),
        initialLayoutMode = settingsStore.settingsFlow.value.layoutMode
    )

    val windowChromeManager: WindowChromeOverlayManager = WindowChromeOverlayManager(
        context = appContext,
        onMinimize = { windowId -> tilingCoordinator.minimizeWindow(windowId) },
        onToggleMaximize = { windowId -> tilingCoordinator.toggleMaximizeWindow(windowId) },
        onClose = { windowId -> tilingCoordinator.closeWindow(windowId) },
        onFocus = { windowId -> tilingCoordinator.focusWindow(windowId) },
        onDragStart = { windowId, rawX, rawY ->
            handleTitlebarDragStart(windowId, rawX, rawY)
        },
        onDragMove = { windowId, rawX, rawY, dx, dy ->
            handleTitlebarDragMove(windowId, rawX, rawY, dx, dy)
        },
        onDragEnd = { windowId, rawX, rawY ->
            handleTitlebarDragEnd(windowId, rawX, rawY)
        },
        onResizeStart = { windowId, edge, rawX, rawY ->
            handleWindowResizeStart(windowId, edge, rawX, rawY, showTouchBadge = true)
        },
        onResizeMove = { windowId, edge, rawX, rawY ->
            handleWindowResizeMove(windowId, edge, rawX, rawY)
        },
        onResizeEnd = { windowId, _, _, _ ->
            handleWindowResizeEnd(windowId)
        },
        iconProvider = { pkg -> installedAppsRepository.getAppIcon(pkg) },
        onHitTargetsUpdated = { targets -> registerTitlebarHitTargets(targets) }
    )

    val floatingKeyboardOverlay: FloatingFullKeyboardOverlay = FloatingFullKeyboardOverlay(
        context = appContext,
        dispatcher = object : KeyboardKeyDispatcher {
            override fun injectKeyEvent(keyCode: Int, action: Int, metaState: Int) {
                daemonBridge.injectKeyEvent(keyCode, action, metaState)
            }

            override fun adjustVolume(direction: Int) {
                this@AppContainer.adjustVolume(direction)
            }

            override fun adjustBrightness(delta: Float) {
                setBrightnessFraction((_brightnessFraction.value + delta).coerceIn(0.05f, 1f))
            }
        },
        onBoundsChanged = { bounds ->
            lastFloatingKeyboardBounds = bounds
            overlayTrackpadController.setFloatingKeyboardBounds(bounds)
            _isVirtualKeyboardOpen.value = bounds != null && floatingKeyboardOverlay.isVisible
        },
        onVisibilityChanged = { visible ->
            _isVirtualKeyboardOpen.value = visible
            if (visible) {
                bringCursorToFront()
            } else {
                hitTestRegistry.unregisterByPrefix("keyboard:")
            }
        },
        onScaleSelectedPersist = { scale ->
            settingsStore.setKeyboardScale(scale.name)
        },
        ghostFrameOverlay = ghostFrameOverlay,
        onResizeHandlesChanged = { handles, dragRect ->
            registerKeyboardHitTargets(handles, dragRect)
        },
        onCustomSizeRatioPersisted = { wRatio, hRatio ->
            settingsStore.setKeyboardCustomSizeRatio(wRatio, hRatio)
        }
    )

    val taskbarOverlay: FloatingTaskbarOverlay = FloatingTaskbarOverlay(
        context = appContext,
        container = this
    )

    init {
        inputBridge.onThreeFingerTap = { toggleControlPanel() }
        inputBridge.onCursorShapeChanged = { shape ->
            if (daemonBridge.isReady &&
                otgDeviceMonitor.isHardwareMouseConnected.value &&
                !_otherHomeInForeground.value
            ) {
                daemonBridge.setSystemPointerIcon(shape.toAndroidPointerIconType())
            }
        }
        inputBridge.onUnroutedClick = { _, _ ->
            if (_isStartMenuOpen.value || _isControlPanelOpen.value || _contextMenuState.value != null) {
                dismissAllPopups()
                true
            } else {
                false
            }
        }
        inputBridge.onUnroutedClickWithoutDaemon = {
            val now = SystemClock.elapsedRealtime()
            if (now - lastUnroutedClickToastMs >= UNROUTED_CLICK_TOAST_THROTTLE_MS) {
                lastUnroutedClickToastMs = now
                appScope.launch(Dispatchers.Main.immediate) {
                    Toast.makeText(
                        appContext,
                        "Aktifkan Daemon Wireless Debugging agar klik mouse bekerja di aplikasi lain",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        inputBridge.setInputBackend(object : InputBackend {
            override val isDaemonReady: Boolean
                get() = daemonBridge.isReady

            override val requiresOverlayPassThrough: Boolean
                get() = overlayTrackpadController.isAttached

            override fun injectHover(x: Float, y: Float) {
                daemonBridge.injectMouseHover(x, y)
            }

            override fun injectPrimaryClick(x: Float, y: Float) {
                daemonBridge.injectPrimaryClick(x, y)
            }

            override fun injectDoubleClick(x: Float, y: Float) {
                daemonBridge.injectDoubleClick(x, y)
            }

            override fun injectSecondaryClick(x: Float, y: Float) {
                daemonBridge.injectSecondaryClick(x, y)
            }

            override fun injectDrag(action: Int, x: Float, y: Float, downTimeMs: Long) {
                daemonBridge.injectDragEvent(action, x, y, downTimeMs)
            }

            override fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float) {
                daemonBridge.injectScroll(x, y, vDelta, hDelta)
            }

            override fun performWithPassThrough(durationMs: Long, block: () -> Unit) {
                overlayTrackpadController.withPassThrough(durationMs, 0L, block)
            }

            override fun performWithPassThrough(durationMs: Long, extraSettleMs: Long, block: () -> Unit) {
                overlayTrackpadController.withPassThrough(durationMs, extraSettleMs, block)
            }

            override fun replayInterpolatedDrag(
                startX: Float,
                startY: Float,
                endX: Float,
                endY: Float,
                durationMs: Long
            ) {
                if (!daemonBridge.isReady) return
                val steps = 8
                val points = OverlayTrackpadPolicy.interpolateDragPoints(startX, startY, endX, endY, steps)
                val stepDelayMs = (durationMs / steps.toLong()).coerceIn(12L, 60L)
                overlayTrackpadController.withPassThrough(durationMs + 120L) {
                    appScope.launch {
                        val downTime = SystemClock.uptimeMillis()
                        points.forEachIndexed { index, (px, py) ->
                            val action = when (index) {
                                0 -> MotionEvent.ACTION_DOWN
                                points.lastIndex -> MotionEvent.ACTION_UP
                                else -> MotionEvent.ACTION_MOVE
                            }
                            daemonBridge.injectDragEvent(action, px, py, downTime)
                            if (index < points.lastIndex) {
                                delay(stepDelayMs)
                            }
                        }
                    }
                }
            }
        })

        installedAppsRepository.registerPackageReceiver()
        otgDeviceMonitor.start()
        observeFlows()
    }

    private fun recomputeEffectiveOverlayUiScale() {
        val userScale = settingsStore.settingsFlow.value.uiScale
        val appliedDpi = _appliedSystemDensityDpi.value
        _effectiveOverlayUiScale.value = if (appliedDpi != null && physicalDisplayDpi > 0 && appliedDpi > 0) {
            (userScale * (physicalDisplayDpi.toFloat() / appliedDpi.toFloat()))
                .coerceIn(0.50f, MAX_COMPENSATED_UI_SCALE)
        } else {
            userScale
        }
    }

    private fun scheduleSystemDensitySync(immediate: Boolean = false) {
        densitySyncJob?.cancel()
        val preset = AppScalePreset.fromName(settingsStore.settingsFlow.value.appScalePreset)
        if (preset == AppScalePreset.OFF) {
            resetSystemDensityIfApplied()
            return
        }
        densitySyncJob = appScope.launch {
            if (!immediate) {
                delay(DENSITY_SYNC_DEBOUNCE_MS)
            }
            val current = settingsStore.settingsFlow.value
            val currentPreset = AppScalePreset.fromName(current.appScalePreset)
            if (currentPreset == AppScalePreset.OFF || !daemonBridge.isReady || _otherHomeInForeground.value || physicalDisplayDpi <= 0) {
                return@launch
            }
            val targetDpi = DensitySelfHealPolicy.computeTargetDpiForPreset(physicalDisplayDpi, currentPreset)
            if (targetDpi == null) {
                resetSystemDensityIfApplied()
            } else if (_appliedSystemDensityDpi.value != targetDpi) {
                daemonBridge.setDisplayDensity(targetDpi) { ok ->
                    val latestPreset = AppScalePreset.fromName(settingsStore.settingsFlow.value.appScalePreset)
                    if (ok && latestPreset == currentPreset && !_otherHomeInForeground.value) {
                        _appliedSystemDensityDpi.value = targetDpi
                        recomputeEffectiveOverlayUiScale()
                    }
                }
            }
        }
    }

    fun resetSystemDensityIfApplied() {
        densitySyncJob?.cancel()
        densitySyncJob = null
        if (_appliedSystemDensityDpi.value != null) {
            _appliedSystemDensityDpi.value = null
            recomputeEffectiveOverlayUiScale()
            if (daemonBridge.isReady) {
                daemonBridge.resetDisplayDensity()
            }
        }
    }

    fun cycleAppScalePreset() {
        val currentPreset = AppScalePreset.fromName(settingsStore.settingsFlow.value.appScalePreset)
        val nextPreset = currentPreset.next()
        if (nextPreset != AppScalePreset.OFF && !daemonBridge.isReady) {
            appScope.launch(Dispatchers.Main.immediate) {
                Toast.makeText(
                    appContext,
                    "Hubungkan Daemon dulu untuk Skala App",
                    Toast.LENGTH_SHORT
                ).show()
            }
            return
        }
        settingsStore.setAppScalePreset(nextPreset)
        if (nextPreset == AppScalePreset.OFF) {
            resetSystemDensityIfApplied()
            appScope.launch(Dispatchers.Main.immediate) {
                Toast.makeText(appContext, "Skala App: OFF", Toast.LENGTH_SHORT).show()
            }
        } else {
            if (physicalDisplayDpi <= 0) {
                daemonBridge.getDisplayDensity { physical, _ ->
                    if (physical > 0) physicalDisplayDpi = physical
                    if (AppScalePreset.fromName(settingsStore.settingsFlow.value.appScalePreset) != AppScalePreset.OFF &&
                        !_otherHomeInForeground.value
                    ) {
                        scheduleSystemDensitySync(immediate = true)
                    }
                }
            } else {
                scheduleSystemDensitySync(immediate = true)
            }
            appScope.launch(Dispatchers.Main.immediate) {
                Toast.makeText(appContext, "Skala App: ${nextPreset.label}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleHideNavBar() {
        val next = !settingsStore.settingsFlow.value.hideNavBarEnabled
        DisplayInsetsReader.ignoreHiddenNavBar = next
        DisplayInsetsReader.clearCache()
        settingsStore.setHideNavBarEnabled(next)
        if (daemonBridge.isReady && !_otherHomeInForeground.value) {
            daemonBridge.setNavBarHidden(next)
        }
        val (w, h) = _currentDisplaySize.value
        updateDisplayMetrics(appContext, w, h)
        appScope.launch(Dispatchers.Main.immediate) {
            Toast.makeText(
                appContext,
                if (next) "Navigasi Android disembunyikan" else "Navigasi Android ditampilkan",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun syncFastAnimationsAndNavBar() {
        if (!daemonBridge.isReady) return
        val activeInDesktop = !_otherHomeInForeground.value
        daemonBridge.setFastAnimations(activeInDesktop)
        daemonBridge.setNavBarHidden(activeInDesktop && settingsStore.settingsFlow.value.hideNavBarEnabled)
    }

    fun restoreSystemOverridesOnExit() {
        resetSystemDensityIfApplied()
        DisplayInsetsReader.ignoreHiddenNavBar = false
        DisplayInsetsReader.clearCache()
        if (daemonBridge.isReady) {
            daemonBridge.setFastAnimations(false)
            daemonBridge.setNavBarHidden(false)
        }
    }

    fun toggleDesktopTheme() {
        val next = settingsStore.settingsFlow.value.desktopThemeMode.toggle()
        setDesktopTheme(next)
    }

    fun setDesktopTheme(mode: com.droiddesktop.launcher.ui.theme.DesktopThemeMode) {
        settingsStore.setDesktopThemeMode(mode)
        windowChromeManager.setThemeMode(mode)
        taskbarOverlay.setThemeMode(mode)
        appScope.launch(Dispatchers.Main.immediate) {
            Toast.makeText(appContext, "Tema: ${mode.displayName}", Toast.LENGTH_SHORT).show()
        }
    }

    fun onDesktopReentered() {
        if (exitedToOtherLauncher) {
            exitedToOtherLauncher = false
            _otherHomeInForeground.value = false
            if (daemonBridge.isReady) {
                daemonBridge.enableFreeformSettings()
                syncFastAnimationsAndNavBar()
            }
        }
    }

    private fun observeFlows() {
        appScope.launch {
            settingsStore.settingsFlow.collect { settings ->
                val pending = pendingTrackpadMode
                if (pending != null &&
                    (settings.trackpadEnabled == pending ||
                        SystemClock.elapsedRealtime() - pendingTrackpadTimestampMs > PENDING_TRACKPAD_TTL_MS)
                ) {
                    pendingTrackpadMode = null
                }
                shaderEngine.updateEffectivePreset(memoryGuard.effectivePreset(settings.glassQualityPreset))
                windowChromeManager.setThemeMode(settings.desktopThemeMode)
                taskbarOverlay.setThemeMode(settings.desktopThemeMode)
                tilingCoordinator.setLayoutMode(settings.layoutMode)
                floatingKeyboardOverlay.setCustomSizeRatios(
                    settings.keyboardCustomWidthRatio,
                    settings.keyboardCustomHeightRatio
                )
                floatingKeyboardOverlay.updateScale(parseKeyboardScale(settings.keyboardScale))

                overlayTrackpadController.setSensitivity(settings.pointerSensitivity)
                overlayTrackpadController.setAcceleration(settings.pointerAcceleration)
                overlayTrackpadController.setEdgeScrollStripDp(settings.edgeScrollStripDp)

                val scalePctChanged = settings.uiScalePercent != lastObservedUiScalePercent
                val appPreset = AppScalePreset.fromName(settings.appScalePreset)
                val appPresetChanged = appPreset != lastObservedAppScalePreset
                val hideNavChanged = settings.hideNavBarEnabled != lastObservedHideNavBar
                lastObservedUiScalePercent = settings.uiScalePercent
                lastObservedAppScalePreset = appPreset
                lastObservedHideNavBar = settings.hideNavBarEnabled

                if (hideNavChanged) {
                    DisplayInsetsReader.ignoreHiddenNavBar = settings.hideNavBarEnabled && !_otherHomeInForeground.value
                    DisplayInsetsReader.clearCache()
                    if (daemonBridge.isReady && !_otherHomeInForeground.value) {
                        daemonBridge.setNavBarHidden(settings.hideNavBarEnabled)
                    }
                    val (w, h) = _currentDisplaySize.value
                    updateDisplayMetrics(appContext, w, h)
                }

                recomputeEffectiveOverlayUiScale()
                if (appPreset == AppScalePreset.OFF) {
                    resetSystemDensityIfApplied()
                } else if (appPresetChanged || scalePctChanged) {
                    scheduleSystemDensitySync(immediate = appPresetChanged)
                }

                syncOverlayTrackpadAndCursorState()
                syncSystemCursorVisibility()
            }
        }

        appScope.launch {
            effectiveOverlayUiScale.collect { effectiveScale ->
                val scaleChanged = effectiveScale != lastObservedUiScale
                lastObservedUiScale = effectiveScale
                taskbarOverlay.updateUiScale(effectiveScale)
                cursorOverlay?.setUiScale(effectiveScale)
                val insets = _safeInsets.value
                val constraints = buildConstraints(
                    context = appContext,
                    widthPx = _currentDisplaySize.value.first,
                    heightPx = _currentDisplaySize.value.second,
                    uiScale = effectiveScale,
                    insets = insets
                )
                if (constraints != tilingCoordinator.constraints.value) {
                    tilingCoordinator.updateConstraints(constraints)
                }
                if (scaleChanged) {
                    syncTrackpadSafeInsets(appContext, lastOverlayWindowManager, insets)
                    refreshWindowChromeNow()
                }
            }
        }

        appScope.launch {
            combine(_isSetupWizardOpen, _isSystemSettingsOpen, _isExitConfirmOpen) { wizard, sysSettings, exitDialog ->
                Triple(wizard, sysSettings, exitDialog)
            }.collect { (wizardOpen, sysSettingsOpen, exitDialogOpen) ->
                taskbarOverlay.setHidden(wizardOpen || exitDialogOpen)
                windowChromeManager.setSuppressed(wizardOpen || sysSettingsOpen || exitDialogOpen)
                syncOverlayTrackpadAndCursorState()
            }
        }

        appScope.launch {
            otgDeviceMonitor.isHardwareMouseConnected.collect {
                syncOverlayTrackpadAndCursorState()
                syncSystemCursorVisibility()
            }
        }

        appScope.launch {
            memoryGuard.isUnderMemoryPressure.collect {
                val requested = settingsStore.settingsFlow.value.glassQualityPreset
                shaderEngine.updateEffectivePreset(memoryGuard.effectivePreset(requested))
            }
        }

        appScope.launch {
            sensorTiltTracker.tiltVector.collect { (tx, ty) ->
                shaderEngine.updateTilt(tx, ty)
            }
        }

        appScope.launch {
            combine(
                combine(
                    tilingCoordinator.chromeEligibleSlots,
                    tilingCoordinator.allWindows,
                    tilingCoordinator.focusedWindowId,
                    tilingCoordinator.swapPreviewTargetId,
                    shaderEngine.effectivePreset
                ) { slots, windows, focusedId, swapId, preset ->
                    ChromeSnapshot(
                        slots = slots,
                        windowsById = windows.associateBy { it.id },
                        focusedWindowId = focusedId,
                        swapPreviewTargetId = swapId,
                        preset = preset,
                        uiScale = _effectiveOverlayUiScale.value,
                        platformZOrderTaskIds = emptyList()
                    )
                },
                effectiveOverlayUiScale,
                tilingCoordinator.platformZOrderTaskIds
            ) { snap, uiScale, zOrder ->
                snap.copy(uiScale = uiScale, platformZOrderTaskIds = zOrder)
            }
                .distinctUntilChanged()
                .collect { snap ->
                    windowChromeManager.updateChrome(
                        slots = snap.slots,
                        windowsById = snap.windowsById,
                        focusedWindowId = snap.focusedWindowId,
                        swapPreviewTargetId = snap.swapPreviewTargetId,
                        qualityPreset = snap.preset,
                        uiScale = snap.uiScale,
                        platformZOrderTaskIds = snap.platformZOrderTaskIds
                    )
                }
        }

        appScope.launch {
            daemonBridge.connectionState.collect { state ->
                val privilegedActive = state == DaemonConnectionState.CONNECTED
                tilingCoordinator.setPrivilegedTilingActive(privilegedActive)
                if (privilegedActive) {
                    if (_isPairingWatchActive.value || floatingPairingOverlay.isVisible) {
                        onPairingSucceeded()
                        AdbPairingNotificationHelper.dismiss(appContext)
                        Toast.makeText(appContext, "Daemon terhubung!", Toast.LENGTH_SHORT).show()
                    }
                    daemonBridge.enableFreeformSettings()
                    daemonBridge.refreshDeveloperModeStatus()
                    syncFastAnimationsAndNavBar()
                    daemonBridge.getDisplayDensity { physical, overrideDpi ->
                        if (physical > 0) physicalDisplayDpi = physical
                        val appPreset = AppScalePreset.fromName(settingsStore.settingsFlow.value.appScalePreset)
                        if (appPreset != AppScalePreset.OFF && !_otherHomeInForeground.value) {
                            _appliedSystemDensityDpi.value = overrideDpi.takeIf { it > 0 && it != physical }
                            recomputeEffectiveOverlayUiScale()
                            scheduleSystemDensitySync(immediate = true)
                        } else {
                            _appliedSystemDensityDpi.value = null
                            recomputeEffectiveOverlayUiScale()
                            if (physical > 0 && overrideDpi > 0 && overrideDpi != physical) {
                                Log.i(TAG, "Self-healing leftover density override: physical=$physical override=$overrideDpi")
                                daemonBridge.resetDisplayDensity()
                            }
                        }
                    }
                    tilingCoordinator.syncFromPlatform()
                    syncSystemCursorVisibility()
                    startDaemonTaskPollerIfNeeded()
                    if (!autoNullImeAttempted) {
                        autoNullImeAttempted = true
                        applyNullImeIfPossible()
                    }
                } else {
                    stopDaemonTaskPoller()
                    densitySyncJob?.cancel()
                    densitySyncJob = null
                    _appliedSystemDensityDpi.value = null
                    recomputeEffectiveOverlayUiScale()
                }
                syncOverlayTrackpadAndCursorState()
            }
        }

        appScope.launch {
            daemonBridge.discovery.pairingEndpoint.collect { endpoint ->
                if (endpoint != null && !daemonBridge.isReady) {
                    if (isNullImeActive()) {
                        restorePreviousIme()
                    }
                    if (isOverlayGranted()) {
                        AdbPairingNotificationHelper.dismiss(appContext)
                        floatingPairingOverlay.show(startExpanded = true, manualMode = false)
                    } else {
                        runCatching {
                            AdbPairingNotificationHelper.showPairingCodeHeadsUp(
                                appContext,
                                endpoint.host,
                                endpoint.port
                            )
                        }
                    }
                } else if (endpoint == null &&
                    floatingPairingOverlay.isVisible &&
                    !floatingPairingOverlay.isManualMode
                ) {
                    val connState = daemonBridge.connectionState.value
                    if (connState != DaemonConnectionState.PAIRING &&
                        connState != DaemonConnectionState.CONNECTING
                    ) {
                        floatingPairingOverlay.hide()
                    }
                }
            }
        }

        appScope.launch {
            taskbarOverlay.isAttachedFlow.collect { attached ->
                _taskbarAttached.value = attached
                if (attached) {
                    startDaemonTaskPollerIfNeeded()
                } else {
                    stopDaemonTaskPoller()
                }
            }
        }
    }

    /**
     * Re-asserts [LiquidCursorOverlay] at the top of the `TYPE_APPLICATION_OVERLAY` z-stack
     * whenever another overlay (taskbar, popup, titlebar, OSK, genie, pairing card) shows.
     */
    fun bringCursorToFront() {
        cursorOverlay?.bringToFront()
    }

    fun onPairingSucceeded() {
        _isPairingWatchActive.value = false
        daemonBridge.discovery.stopDiscovery()
        floatingPairingOverlay.hide()
    }

    fun startBuiltInWirelessPairing(context: Context) {
        if (isNullImeActive()) {
            restorePreviousIme()
        }
        _isPairingWatchActive.value = true
        daemonBridge.discovery.startDiscovery()
        runCatching { AdbPairingNotificationHelper.showWaitingNotification(appContext) }
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(devIntent)
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }

    fun attachOverlaysIfPermitted(windowManager: WindowManager? = null) {
        if (!isOverlayGranted()) return
        val wm = windowManager ?: appContext.getSystemService(WindowManager::class.java) ?: return
        attachOverlays(wm)
        attachCursorOverlay(appContext)
        syncOverlayTrackpadAndCursorState()
        bringCursorToFront()
    }

    private fun attachOverlays(windowManager: WindowManager) {
        if (lastOverlayWindowManager === windowManager && taskbarOverlay.isAttached) {
            return
        }
        lastOverlayWindowManager = windowManager

        val (w, h) = _currentDisplaySize.value
        val (cx, cy) = liveDisplayCenter(appContext)
        inputBridge.syncCursorPosition(cx, cy)
        val settings = settingsStore.settingsFlow.value
        overlayTrackpadController.updateDisplaySize(w, h)
        syncTrackpadSafeInsets(appContext, windowManager)
        overlayTrackpadController.setSensitivity(settings.pointerSensitivity)
        overlayTrackpadController.setAcceleration(settings.pointerAcceleration)
        overlayTrackpadController.setEdgeScrollStripDp(settings.edgeScrollStripDp)
        overlayTrackpadController.setFloatingKeyboardBounds(lastFloatingKeyboardBounds)

        // Attach trackpad FIRST so it stays at the lowest z-order below titlebars, taskbar,
        // popups, keyboard, genie effects, pairing card, and the cursor overlay.
        overlayTrackpadController.attach(windowManager)
        genieOverlay.attach(windowManager)
        windowChromeManager.attach(windowManager)
        taskbarOverlay.updateUiScale(_effectiveOverlayUiScale.value)
        taskbarOverlay.attach(windowManager)
        ghostFrameOverlay.attach(windowManager)

        val wizardOpen = _isSetupWizardOpen.value
        taskbarOverlay.setHidden(wizardOpen)
        windowChromeManager.setSuppressed(wizardOpen)
        taskbarOverlay.updateDisplaySize(w, h)
        refreshWindowChromeNow()
        bringCursorToFront()
    }

    fun detachOverlays() {
        stopDaemonTaskPoller()
        overlayTrackpadController.detach()
        genieOverlay.detach()
        ghostFrameOverlay.detach()
        windowChromeManager.detach()
        taskbarOverlay.detach()
        hitTestRegistry.unregisterByPrefix("titlebar:")
        hitTestRegistry.unregisterByPrefix("window:")
        hitTestRegistry.unregisterByPrefix("taskbar:")
        hitTestRegistry.unregisterByPrefix("popup:")
        hitTestRegistry.unregisterByPrefix("context:")
        hitTestRegistry.unregisterByPrefix("keyboard:")
        lastOverlayWindowManager = null
    }

    private fun attachCursorOverlay(hostContext: Context) {
        if (cursorOverlay?.isShowing == true) {
            bringCursorToFront()
            return
        }
        val (cx, cy) = liveDisplayCenter(hostContext)
        inputBridge.syncCursorPosition(cx, cy)
        cursorOverlay?.hide()
        cursorOverlay = LiquidCursorOverlay(hostContext, inputBridge.cursorUiState).also {
            it.setUiScale(_effectiveOverlayUiScale.value)
            it.show()
        }
        bringCursorToFront()
        syncOverlayTrackpadAndCursorState()
    }

    private fun detachCursorOverlay() {
        cursorOverlay?.hide()
        cursorOverlay = null
        inputBridge.setCursorVisible(false)
    }

    fun setActivityResumed(resumed: Boolean) {
        _isActivityResumed.value = resumed
        if (resumed) {
            _otherHomeInForeground.value = false
            val settings = settingsStore.settingsFlow.value
            DisplayInsetsReader.ignoreHiddenNavBar = settings.hideNavBarEnabled
            if (AppScalePreset.fromName(settings.appScalePreset) != AppScalePreset.OFF) {
                scheduleSystemDensitySync(immediate = true)
            }
            syncFastAnimationsAndNavBar()
            refreshMemoryAndSensors()
            if (tilingCoordinator.visibleWindows.value.isEmpty()) {
                shaderEngine.setDesktopVisible(true)
            }
        }
        syncOverlayTrackpadAndCursorState()
        syncSystemCursorVisibility()
    }

    fun openApp(app: AppInfo) {
        dismissAllPopups()
        tilingCoordinator.launchApp(app)
    }

    fun toggleStartMenu() {
        val next = !_isStartMenuOpen.value
        _contextMenuState.value = null
        _isControlPanelOpen.value = false
        _isStartMenuOpen.value = next
    }

    fun toggleControlPanel() {
        val next = !_isControlPanelOpen.value
        _contextMenuState.value = null
        _isStartMenuOpen.value = false
        _isControlPanelOpen.value = next
        if (next) {
            refreshMemoryAndSensors()
            _volumeFraction.value = readVolumeFraction()
            _brightnessFraction.value = readBrightnessFraction()
        }
    }

    fun toggleVirtualKeyboard() {
        val next = !floatingKeyboardOverlay.isVisible
        if (next && !isOverlayGranted()) {
            Toast.makeText(
                appContext,
                "Aktifkan izin Overlay untuk membuka Virtual Keyboard 100%",
                Toast.LENGTH_SHORT
            ).show()
            openSetupWizard()
            return
        }
        floatingKeyboardOverlay.setVisible(next)
        _isVirtualKeyboardOpen.value = next
        if (next) {
            _contextMenuState.value = null
            _isStartMenuOpen.value = false
            _isControlPanelOpen.value = false
            bringCursorToFront()
        }
    }

    fun openSetupWizard(launchActivityIfBackground: Boolean = true) {
        dismissAllPopups()
        _isSetupWizardOpen.value = true
        if (!daemonBridge.isReady) {
            daemonBridge.discovery.startDiscovery()
        }
        taskbarOverlay.setHidden(true)
        windowChromeManager.setSuppressed(true)
        syncOverlayTrackpadAndCursorState()
        if (launchActivityIfBackground && !_isActivityResumed.value) {
            runCatching {
                val intent = Intent(appContext, DesktopActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                appContext.startActivity(intent)
            }
        }
    }

    fun dismissSetupWizard(markDismissed: Boolean = false) {
        _isSetupWizardOpen.value = false
        if (markDismissed) {
            settingsStore.setSetupWizardDismissed(true)
        }
        syncOverlayTrackpadAndCursorState()
    }

    fun openSystemSettings(section: String = "system", launchActivityIfBackground: Boolean = true) {
        dismissAllPopups()
        _systemSettingsInitialSection.value = section
        _isSystemSettingsOpen.value = true
        syncOverlayTrackpadAndCursorState()
        if (launchActivityIfBackground && !_isActivityResumed.value) {
            bringDesktopActivityToFront()
        }
    }

    fun closeSystemSettings() {
        _isSystemSettingsOpen.value = false
        syncOverlayTrackpadAndCursorState()
    }

    fun requestExitLauncher(launchActivityIfBackground: Boolean = true) {
        dismissAllPopups()
        _isExitConfirmOpen.value = true
        syncOverlayTrackpadAndCursorState()
        if (launchActivityIfBackground && !_isActivityResumed.value) {
            bringDesktopActivityToFront()
        }
    }

    fun dismissExitLauncher() {
        if (_isCleanExitInProgress.value) return
        _isExitConfirmOpen.value = false
        syncOverlayTrackpadAndCursorState()
    }

    fun resolveOemHomeLauncherLabel(): String {
        val candidate = resolveOemHomeResolveInfo()
        val label = candidate?.let { runCatching { it.loadLabel(appContext.packageManager)?.toString() }.getOrNull() }
        return label?.takeIf { it.isNotBlank() } ?: "Launcher Bawaan"
    }

    fun confirmCleanExitToSystemLauncher(context: Context, openHomeSettingsAfter: Boolean = false) {
        if (_isCleanExitInProgress.value) return
        _isCleanExitInProgress.value = true
        appScope.launch {
            val targetIme = resolvePreferredNormalImeId()
            // 1) Synchronously restore every global Android/XOS override on IO before leaving.
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                if (daemonBridge.isReady) {
                    daemonBridge.prepareCleanExitSync(restoreImeId = targetIme, timeoutMs = 2500L)
                }
            }

            // 2) Tear down all DroidDesktop overlays, trackers, and foreground service cleanly.
            exitedToOtherLauncher = true
            _otherHomeInForeground.value = true
            _isExitConfirmOpen.value = false
            _isSystemSettingsOpen.value = false
            _isSetupWizardOpen.value = false
            dismissAllPopups()

            densitySyncJob?.cancel()
            densitySyncJob = null
            _appliedSystemDensityDpi.value = null
            recomputeEffectiveOverlayUiScale()
            DisplayInsetsReader.ignoreHiddenNavBar = false
            DisplayInsetsReader.clearCache()

            stopDaemonTaskPoller()
            floatingPairingOverlay.hide()
            floatingKeyboardOverlay.setVisible(false)
            detachCursorOverlay()
            detachOverlays()
            com.droiddesktop.launcher.ui.DesktopOverlayForegroundService.stop(appContext)
            daemonBridge.disconnectDaemon()

            // 3) Launch stock OEM launcher (e.g. XOS Launcher) or Home Settings cleanly.
            val targetIntent = if (openHomeSettingsAfter) {
                Intent(Settings.ACTION_HOME_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                findFallbackHomeIntent() ?: Intent(Settings.ACTION_HOME_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val launched = runCatching {
                context.startActivity(targetIntent)
                true
            }.getOrDefault(false)
            if (!launched) {
                runCatching {
                    appContext.startActivity(
                        Intent(Settings.ACTION_HOME_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            }
            _isCleanExitInProgress.value = false
            Toast.makeText(
                appContext,
                "Keluar bersih — tampilan sistem dipulihkan",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun bringDesktopActivityToFront() {
        runCatching {
            val intent = Intent(appContext, DesktopActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            appContext.startActivity(intent)
        }
    }

    private fun resolveOemHomeResolveInfo(): android.content.pm.ResolveInfo? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val candidates = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrDefault(emptyList()).filter { info ->
            val pkg = info.activityInfo?.packageName
            !pkg.isNullOrBlank() && pkg != appContext.packageName && pkg != "android"
        }
        return candidates.minByOrNull { info ->
            val pkg = info.activityInfo.packageName.lowercase()
            when {
                pkg.contains("xoslauncher") || pkg.contains("hilauncher") || pkg.contains("transsion") -> 0
                pkg.contains("launcher") || pkg.contains("home") -> 1
                else -> 2
            }
        }
    }

    private fun findFallbackHomeIntent(): Intent? {
        val info = resolveOemHomeResolveInfo() ?: return null
        val act = info.activityInfo ?: return null
        return Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setComponent(ComponentName(act.packageName, act.name))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }

    private fun resolvePreferredNormalImeId(): String? {
        val previous = settingsStore.settingsFlow.value.previousImeId
        val nullImeId = getNullImeComponentId()
        if (!previous.isNullOrBlank() && previous != nullImeId && !isVoiceOrTtsIme(previous)) {
            return previous
        }
        val candidates = runCatching { inputMethodManager?.enabledInputMethodList }
            .getOrNull()
            .orEmpty()
            .filter { it.packageName != appContext.packageName && !isVoiceOrTtsIme(it.id) }
        return candidates.minByOrNull { info ->
            val pkg = info.packageName.lowercase()
            when {
                pkg == "com.google.android.inputmethod.latin" -> 0
                pkg == "com.touchtype.swiftkey" -> 1
                pkg == "com.samsung.android.honeyboard" -> 2
                pkg.contains("transsion") ||
                    pkg.contains("tecno") ||
                    pkg.contains("infinix") ||
                    pkg.contains("kika") ||
                    pkg.contains("facemoji") -> 3
                else -> 4
            }
        }?.id
    }

    fun readStreamVolumeFraction(streamType: Int): Float {
        val am = audioManager ?: return 0.5f
        return runCatching {
            val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val cur = am.getStreamVolume(streamType)
            (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        }.getOrDefault(0.5f)
    }

    fun setStreamVolumeFraction(streamType: Int, fraction: Float) {
        val am = audioManager ?: return
        val clamped = fraction.coerceIn(0f, 1f)
        runCatching {
            val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val target = (clamped * max).roundToInt().coerceIn(0, max)
            am.setStreamVolume(streamType, target, 0)
        }
        if (streamType == AudioManager.STREAM_MUSIC) {
            _volumeFraction.value = readVolumeFraction()
        }
    }

    fun dismissAllPopups() {
        _isStartMenuOpen.value = false
        _isControlPanelOpen.value = false
        _contextMenuState.value = null
    }

    fun showContextMenu(request: ContextMenuRequest) {
        _isStartMenuOpen.value = false
        _isControlPanelOpen.value = false
        _contextMenuState.value = request
    }

    fun dismissContextMenu() {
        _contextMenuState.value = null
    }

    fun adjustVolume(direction: Int) {
        val am = audioManager ?: return
        runCatching {
            when {
                direction > 0 -> am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE,
                    0
                )
                direction < 0 -> am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER,
                    0
                )
                else -> am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_TOGGLE_MUTE,
                    0
                )
            }
        }
        _volumeFraction.value = readVolumeFraction()
    }

    fun setVolumeFraction(fraction: Float) {
        val am = audioManager ?: return
        val clamped = fraction.coerceIn(0f, 1f)
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val target = (clamped * max).roundToInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
        _volumeFraction.value = readVolumeFraction()
    }

    fun setBrightnessFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0.05f, 1f)
        _brightnessFraction.value = clamped
        if (!Settings.System.canWrite(appContext)) return
        runCatching {
            val value = (clamped * 255f).roundToInt().coerceIn(10, 255)
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                value
            )
        }
    }

    private fun isVoiceOrTtsIme(imeId: String): Boolean {
        val lower = imeId.lowercase()
        return lower.contains("voice") ||
            lower.contains("tts") ||
            lower.contains("speech") ||
            lower.contains("googlequicksearchbox")
    }

    fun setSilentKeyboardEnabled(enabled: Boolean) {
        settingsStore.setSilentKeyboardEnabled(enabled)
        if (enabled) {
            applyNullImeIfPossible()
        } else {
            restorePreviousIme()
        }
    }

    fun applyNullImeIfPossible() {
        if (!daemonBridge.isReady ||
            !settingsStore.settingsFlow.value.silentKeyboardEnabled ||
            _otherHomeInForeground.value
        ) {
            return
        }
        val nullImeId = getNullImeComponentId()
        daemonBridge.getCurrentImeId { currentId ->
            if (!daemonBridge.isReady ||
                !settingsStore.settingsFlow.value.silentKeyboardEnabled ||
                _otherHomeInForeground.value
            ) {
                return@getCurrentImeId
            }
            if (!currentId.isNullOrBlank() &&
                currentId != nullImeId &&
                !isVoiceOrTtsIme(currentId)
            ) {
                settingsStore.setPreviousImeId(currentId)
            }
            daemonBridge.setActiveIme(nullImeId)
        }
    }

    fun restorePreviousIme() {
        val previous = settingsStore.settingsFlow.value.previousImeId
        if (!daemonBridge.isReady) return
        val nullImeId = getNullImeComponentId()
        if (!previous.isNullOrBlank() && previous != nullImeId && !isVoiceOrTtsIme(previous)) {
            daemonBridge.setActiveIme(previous)
        } else {
            val candidates = runCatching { inputMethodManager?.enabledInputMethodList }
                .getOrNull()
                .orEmpty()
                .filter { it.packageName != appContext.packageName && !isVoiceOrTtsIme(it.id) }
            val preferred = candidates.minByOrNull { info ->
                val pkg = info.packageName.lowercase()
                when {
                    pkg == "com.google.android.inputmethod.latin" -> 0
                    pkg == "com.touchtype.swiftkey" -> 1
                    pkg == "com.samsung.android.honeyboard" -> 2
                    pkg.contains("transsion") ||
                        pkg.contains("tecno") ||
                        pkg.contains("infinix") ||
                        pkg.contains("kika") ||
                        pkg.contains("facemoji") -> 3
                    else -> 4
                }
            }
            val fallback = preferred?.id
            if (!fallback.isNullOrBlank()) {
                daemonBridge.setActiveIme(fallback)
            }
        }
    }

    fun onLeavingToHomeSettings() {
        dismissAllPopups()
        restoreSystemOverridesOnExit()
        if (isNullImeActive()) {
            restorePreviousIme()
        }
    }

    fun onActivityStopped() {
        if (!isDefaultHome() && tilingCoordinator.visibleWindows.value.isEmpty()) {
            restoreSystemOverridesOnExit()
            if (isNullImeActive()) {
                restorePreviousIme()
            }
        }
    }

    fun updateDisplayMetrics(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        liveInsets: SystemSafeInsets? = null
    ) {
        val safeW = widthPx.coerceAtLeast(320)
        val safeH = heightPx.coerceAtLeast(320)
        val sizeChanged = _currentDisplaySize.value != (safeW to safeH)
        val newDensity = context.resources.displayMetrics.density
        val densityChanged = newDensity != lastObservedDensity
        lastObservedDensity = newDensity
        if (sizeChanged) {
            _currentDisplaySize.value = safeW to safeH
        }

        val wm = context.getSystemService(WindowManager::class.java)
        val insets = liveInsets ?: DisplayInsetsReader.read(context, wm)
        val insetsChanged = _safeInsets.value != insets
        if (insetsChanged) {
            _safeInsets.value = insets
        }

        val effectiveScale = _effectiveOverlayUiScale.value
        val constraints = buildConstraints(
            context = context,
            widthPx = safeW,
            heightPx = safeH,
            uiScale = effectiveScale,
            insets = insets
        )
        if (sizeChanged || densityChanged || insetsChanged || constraints != tilingCoordinator.constraints.value) {
            tilingCoordinator.updateConstraints(constraints)
        }
        taskbarOverlay.updateDisplaySize(safeW, safeH, insets)
        overlayTrackpadController.updateDisplaySize(safeW, safeH)
        syncTrackpadSafeInsets(context, wm, insets)
        if (sizeChanged || densityChanged || insetsChanged) {
            cursorOverlay?.setUiScale(effectiveScale)
            refreshWindowChromeNow()
            floatingKeyboardOverlay.updateSafeInsets(insets)
            if (floatingKeyboardOverlay.isVisible) {
                floatingKeyboardOverlay.updateScale(parseKeyboardScale(settingsStore.settingsFlow.value.keyboardScale))
            }
        }
    }

    private fun syncTrackpadSafeInsets(
        context: Context,
        windowManager: WindowManager?,
        liveInsets: SystemSafeInsets? = null
    ) {
        val density = context.resources.displayMetrics.density
        val insets = liveInsets ?: DisplayInsetsReader.read(context, windowManager)
        val statusBarInset = if (insets.top > 0) insets.top else readStatusBarInsetPx(context, density)
        val baseSideGesturePx = (OverlayTrackpadController.SIDE_GESTURE_INSET_DP * density).roundToInt()
        val taskbarReserved = FloatingTaskbarOverlay.taskbarReservedBottomPx(
            density,
            insets.bottom,
            _effectiveOverlayUiScale.value
        )
        overlayTrackpadController.updateSafeInsets(
            topPx = statusBarInset + (6f * density).roundToInt(),
            bottomPx = taskbarReserved,
            leftPx = maxOf(baseSideGesturePx, insets.left),
            rightPx = maxOf(baseSideGesturePx, insets.right)
        )
    }

    fun getNullImeComponentId(): String =
        ComponentName(appContext, DroidDesktopNullImeService::class.java).flattenToShortString()

    fun isNullImeEnabled(): Boolean {
        val list = runCatching { inputMethodManager?.enabledInputMethodList }.getOrNull().orEmpty()
        return list.any { it.packageName == appContext.packageName }
    }

    fun isNullImeActive(): Boolean {
        val defaultIme = runCatching {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull().orEmpty()
        return defaultIme.contains(appContext.packageName) &&
            defaultIme.contains(DroidDesktopNullImeService::class.java.simpleName)
    }

    fun isOverlayGranted(): Boolean = Settings.canDrawOverlays(appContext)

    fun isDefaultHome(): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrNull()
        return resolved?.activityInfo?.packageName == appContext.packageName
    }

    fun refreshMemoryAndSensors() {
        memoryGuard.refresh()
        val requested = settingsStore.settingsFlow.value.glassQualityPreset
        shaderEngine.updateEffectivePreset(memoryGuard.effectivePreset(requested))
        sensorTiltTracker.start()
        otgDeviceMonitor.start()
        daemonBridge.refreshDeveloperModeStatus()
        _volumeFraction.value = readVolumeFraction()
        _brightnessFraction.value = readBrightnessFraction()
    }

    fun onTrimMemory(level: Int) {
        memoryGuard.onTrimMemory(level) {
            installedAppsRepository.trimIconCache(4 * 1024 * 1024)
            shaderEngine.clearShaders()
        }
        val requested = settingsStore.settingsFlow.value.glassQualityPreset
        shaderEngine.updateEffectivePreset(memoryGuard.effectivePreset(requested))
    }

    fun shutdown() {
        stopDaemonTaskPoller()
        floatingPairingOverlay.destroy()
        detachCursorOverlay()
        detachOverlays()
        floatingKeyboardOverlay.destroy()
        otgDeviceMonitor.stop()
        sensorTiltTracker.stop()
        installedAppsRepository.unregisterPackageReceiver()
        if (isNullImeActive()) {
            restorePreviousIme()
        }
        restoreSystemOverridesOnExit()
        // daemonBridge.destroy() synchronously restores cursor, density, animations, and nav bar before closing socket.
        daemonBridge.destroy()
    }

    fun isTrackpadCapturing(): Boolean = overlayTrackpadController.isCapturing

    fun toggleTrackpadMode() {
        val next = !effectiveTrackpadEnabled()
        pendingTrackpadMode = next
        pendingTrackpadTimestampMs = SystemClock.elapsedRealtime()
        settingsStore.setTrackpadEnabled(next)
        if (next) {
            val (cx, cy) = liveDisplayCenter(appContext)
            inputBridge.syncCursorPosition(cx, cy)
        }
        syncOverlayTrackpadAndCursorState()
        syncSystemCursorVisibility()
        appScope.launch(Dispatchers.Main.immediate) {
            Toast.makeText(
                appContext,
                if (next) "Mouse Pad" else "Sentuh Langsung",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun effectiveTrackpadEnabled(): Boolean {
        val pending = pendingTrackpadMode
        if (pending != null) {
            if (SystemClock.elapsedRealtime() - pendingTrackpadTimestampMs <= PENDING_TRACKPAD_TTL_MS) {
                return pending
            }
            pendingTrackpadMode = null
        }
        return settingsStore.settingsFlow.value.trackpadEnabled
    }

    private fun liveDisplayCenter(context: Context = appContext): Pair<Float, Float> {
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = wm?.let { runCatching { it.currentWindowMetrics.bounds }.getOrNull() }
        val (w, h) = if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            bounds.width() to bounds.height()
        } else {
            _currentDisplaySize.value
        }
        return (w * 0.5f) to (h * 0.5f)
    }

    fun syncOverlayTrackpadAndCursorState() {
        val overlayOk = isOverlayGranted()
        val trackpadOn = effectiveTrackpadEnabled()
        val otgConnected = otgDeviceMonitor.isHardwareMouseConnected.value
        val daemonReady = daemonBridge.isReady
        val desktopInForeground = _isActivityResumed.value && tilingCoordinator.visibleWindows.value.isEmpty()
        val wizardOpen = _isSetupWizardOpen.value
        val suppressOverlays = wizardOpen ||
            _isSystemSettingsOpen.value ||
            _isExitConfirmOpen.value ||
            _otherHomeInForeground.value
        val pairingOpen = _isPairingOverlayOpen.value

        val captureEnabled = OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
            overlayGranted = overlayOk,
            trackpadEnabled = trackpadOn,
            otgMouseConnected = otgConnected,
            daemonReady = daemonReady,
            desktopInForeground = desktopInForeground,
            setupWizardOpen = suppressOverlays,
            pairingOverlayOpen = pairingOpen
        )
        overlayTrackpadController.setCaptureEnabled(captureEnabled)

        val showCursor = OverlayTrackpadPolicy.shouldShowCursorOverlay(
            overlayGranted = overlayOk,
            trackpadEnabled = trackpadOn,
            otgMouseConnected = otgConnected,
            daemonReady = daemonReady,
            desktopInForeground = desktopInForeground,
            setupWizardOpen = suppressOverlays,
            pairingOverlayOpen = pairingOpen
        )
        inputBridge.setCursorVisible(showCursor && cursorOverlay?.isShowing == true)
    }

    private fun startDaemonTaskPollerIfNeeded() {
        if (!daemonBridge.isReady || !taskbarOverlay.isAttached) {
            return
        }
        if (daemonTaskPollerJob?.isActive == true) return
        daemonTaskPollerJob = appScope.launch {
            while (isActive && daemonBridge.isReady && taskbarOverlay.isAttached) {
                if (!tilingCoordinator.isAnyWindowDragging) {
                    tilingCoordinator.syncFromPlatform()
                }
                daemonBridge.getForegroundHomePackage { topHomePkg ->
                    val otherHome = !topHomePkg.isNullOrBlank() && topHomePkg != appContext.packageName
                    if (otherHome) {
                        if (!_otherHomeInForeground.value) {
                            _otherHomeInForeground.value = true
                            restoreSystemOverridesOnExit()
                            syncOverlayTrackpadAndCursorState()
                            syncSystemCursorVisibility()
                        }
                        if (isNullImeActive()) {
                            restorePreviousIme()
                        }
                    } else if (_otherHomeInForeground.value) {
                        _otherHomeInForeground.value = false
                        val settings = settingsStore.settingsFlow.value
                        DisplayInsetsReader.ignoreHiddenNavBar = settings.hideNavBarEnabled
                        DisplayInsetsReader.clearCache()
                        if (AppScalePreset.fromName(settings.appScalePreset) != AppScalePreset.OFF) {
                            scheduleSystemDensitySync(immediate = true)
                        }
                        syncFastAnimationsAndNavBar()
                        syncOverlayTrackpadAndCursorState()
                        syncSystemCursorVisibility()
                    }
                }
                delay(DAEMON_TASK_POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopDaemonTaskPoller() {
        daemonTaskPollerJob?.cancel()
        daemonTaskPollerJob = null
    }

    private fun syncSystemCursorVisibility() {
        if (!daemonBridge.isReady) return
        val hideSystemCursor = !_otherHomeInForeground.value &&
            effectiveTrackpadEnabled() &&
            overlayTrackpadController.isAttached &&
            !otgDeviceMonitor.isHardwareMouseConnected.value
        daemonBridge.setSystemCursorVisibility(!hideSystemCursor)
    }

    private fun refreshWindowChromeNow() {
        windowChromeManager.updateChrome(
            slots = tilingCoordinator.chromeEligibleSlots.value,
            windowsById = tilingCoordinator.allWindows.value.associateBy { it.id },
            focusedWindowId = tilingCoordinator.focusedWindowId.value,
            swapPreviewTargetId = tilingCoordinator.swapPreviewTargetId.value,
            qualityPreset = shaderEngine.effectivePreset.value,
            uiScale = _effectiveOverlayUiScale.value,
            platformZOrderTaskIds = tilingCoordinator.platformZOrderTaskIds.value
        )
    }

    private fun registerTitlebarHitTargets(targets: List<TitlebarHitTarget>) {
        hitTestRegistry.unregisterByPrefix("titlebar:")
        hitTestRegistry.unregisterByPrefix("window:")
        for (target in targets) {
            val id = target.windowId
            val baseZ = (Z_WINDOW_BASE + target.zRank * 4).coerceAtMost(Z_KEYBOARD_DRAG - 4)
            val contentZ = baseZ
            val edgeZ = baseZ + 1
            val cornerAndDragZ = baseZ + 2
            val buttonZ = baseZ + 3

            if (!target.fullSlotRect.isEmpty()) {
                hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "window:content:$id",
                        rect = target.fullSlotRect,
                        zLayer = contentZ,
                        hoverContext = HoverContext.DEFAULT,
                        passThroughToApp = true,
                        onBeforePassThroughAction = { _ ->
                            val alreadyFocused = tilingCoordinator.focusedWindowId.value == id
                            if (!alreadyFocused) {
                                tilingCoordinator.focusWindow(id)
                                true
                            } else {
                                false
                            }
                        }
                    )
                )
            }

            target.clippedDragRects.forEachIndexed { idx, rect ->
                hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "titlebar:drag:$id:$idx",
                        rect = rect,
                        zLayer = cornerAndDragZ,
                        hoverContext = HoverContext.DRAGGABLE_CONTENT,
                        onClick = { tilingCoordinator.focusWindow(id) },
                        onRightClick = { rx, ry -> showWindowContextMenu(id, rx, ry) },
                        onDragStart = { rx, ry ->
                            lastDragPositions[id] = rx to ry
                            handleTitlebarDragStart(id, rx, ry)
                        },
                        onDragMove = { rx, ry ->
                            val prev = lastDragPositions.put(id, rx to ry)
                            val dx = if (prev != null) rx - prev.first else 0f
                            val dy = if (prev != null) ry - prev.second else 0f
                            handleTitlebarDragMove(id, rx, ry, dx, dy)
                        },
                        onDragEnd = { rx, ry ->
                            lastDragPositions.remove(id)
                            handleTitlebarDragEnd(id, rx, ry)
                        }
                    )
                )
            }
            target.clippedMinimizeRects.forEachIndexed { idx, rect ->
                hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "titlebar:min:$id:$idx",
                        rect = rect,
                        zLayer = buttonZ,
                        hoverContext = HoverContext.CLICKABLE,
                        onClick = { tilingCoordinator.minimizeWindow(id) }
                    )
                )
            }
            target.clippedMaximizeRects.forEachIndexed { idx, rect ->
                hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "titlebar:max:$id:$idx",
                        rect = rect,
                        zLayer = buttonZ,
                        hoverContext = HoverContext.CLICKABLE,
                        onClick = { tilingCoordinator.toggleMaximizeWindow(id) }
                    )
                )
            }
            target.clippedCloseRects.forEachIndexed { idx, rect ->
                hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "titlebar:close:$id:$idx",
                        rect = rect,
                        zLayer = buttonZ,
                        hoverContext = HoverContext.CLICKABLE,
                        onClick = { tilingCoordinator.closeWindow(id) }
                    )
                )
            }
            target.resizeHandles.forEachIndexed { idx, handle ->
                val isCorner = handle.edge == ResizeEdge.TOP_LEFT ||
                    handle.edge == ResizeEdge.TOP_RIGHT ||
                    handle.edge == ResizeEdge.BOTTOM_LEFT ||
                    handle.edge == ResizeEdge.BOTTOM_RIGHT
                hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "titlebar:resize:$id:${handle.edge.name}:$idx",
                        rect = handle.rect,
                        zLayer = if (isCorner) cornerAndDragZ else edgeZ,
                        hoverContext = handle.edge.toHoverContext(),
                        onDragStart = { rx, ry ->
                            handleWindowResizeStart(id, handle.edge, rx, ry, showTouchBadge = false)
                        },
                        onDragMove = { rx, ry ->
                            handleWindowResizeMove(id, handle.edge, rx, ry)
                        },
                        onDragEnd = { _, _ ->
                            handleWindowResizeEnd(id)
                        }
                    )
                )
            }
        }
    }

    private fun registerKeyboardHitTargets(handles: List<KeyboardResizeHandle>, dragRect: PixelRect?) {
        hitTestRegistry.unregisterByPrefix("keyboard:")
        if (!floatingKeyboardOverlay.isVisible) return
        if (dragRect != null && !dragRect.isEmpty()) {
            hitTestRegistry.register(
                OverlayHitTarget(
                    id = "keyboard:drag",
                    rect = dragRect,
                    zLayer = Z_KEYBOARD_DRAG,
                    hoverContext = HoverContext.DRAGGABLE_CONTENT,
                    onDragStart = { rx, ry -> floatingKeyboardOverlay.beginExternalDrag(rx, ry) },
                    onDragMove = { rx, ry -> floatingKeyboardOverlay.updateExternalDrag(rx, ry) },
                    onDragEnd = { _, _ -> floatingKeyboardOverlay.endExternalDrag() }
                )
            )
        }
        handles.forEachIndexed { idx, handle ->
            hitTestRegistry.register(
                OverlayHitTarget(
                    id = "keyboard:resize:${handle.edge.name}:$idx",
                    rect = handle.rect,
                    zLayer = Z_KEYBOARD_HANDLE,
                    hoverContext = handle.edge.toHoverContext(),
                    onDragStart = { rx, ry ->
                        floatingKeyboardOverlay.beginExternalResize(handle.edge, rx, ry)
                    },
                    onDragMove = { rx, ry ->
                        floatingKeyboardOverlay.updateExternalResize(handle.edge, rx, ry)
                    },
                    onDragEnd = { _, _ ->
                        floatingKeyboardOverlay.endExternalResize()
                    }
                )
            )
        }
    }

    private fun handleTitlebarDragStart(windowId: String, rawX: Float, rawY: Float) {
        tilingCoordinator.setWindowDragging(windowId, true)
        val slot = tilingCoordinator.activeSlots.value.firstOrNull { it.windowId == windowId } ?: return
        val label = tilingCoordinator.allWindows.value.firstOrNull { it.id == windowId }?.label.orEmpty()
        dragAnchors[windowId] = DragAnchor(
            startRawX = rawX,
            startRawY = rawY,
            initialBounds = slot.fullSlotRect,
            label = label,
            edge = ResizeEdge.NONE
        )
        dragPreviewBounds[windowId] = slot.fullSlotRect
        ghostFrameOverlay.show(
            initialRect = slot.fullSlotRect,
            label = label,
            activeEdge = ResizeEdge.NONE,
            pointerX = rawX,
            pointerY = rawY,
            showTouchCursorBadge = false
        )
    }

    private fun handleTitlebarDragMove(windowId: String, rawX: Float, rawY: Float, dx: Float, dy: Float) {
        val anchor = dragAnchors[windowId] ?: return
        if (tilingCoordinator.layoutMode.value == TilingLayoutMode.FREEFORM) {
            val c = tilingCoordinator.constraints.value
            val usableArea = TilingLayoutEngine.computeUsableArea(c)
            val next = ResizeMath.applyResizeDelta(
                initialBounds = anchor.initialBounds,
                edge = ResizeEdge.NONE,
                dx = (rawX - anchor.startRawX).roundToInt(),
                dy = (rawY - anchor.startRawY).roundToInt(),
                safeArea = usableArea,
                minWidth = c.minTileWidthPx,
                minHeight = c.minTileHeightPx
            )
            dragPreviewBounds[windowId] = next
            ghostFrameOverlay.update(
                previewRect = next,
                activeEdge = ResizeEdge.NONE,
                swapTargetRect = null,
                pointerX = rawX,
                pointerY = rawY
            )
            tilingCoordinator.setSwapPreviewTarget(null)
        } else {
            val swapTargetId = tilingCoordinator.findSwapTarget(rawX, rawY, windowId)
            val swapRect = swapTargetId?.let { targetId ->
                tilingCoordinator.activeSlots.value.firstOrNull { it.windowId == targetId }?.fullSlotRect
            }
            val next = PixelRect(
                left = anchor.initialBounds.left + (rawX - anchor.startRawX).roundToInt(),
                top = anchor.initialBounds.top + (rawY - anchor.startRawY).roundToInt(),
                right = anchor.initialBounds.right + (rawX - anchor.startRawX).roundToInt(),
                bottom = anchor.initialBounds.bottom + (rawY - anchor.startRawY).roundToInt()
            )
            dragPreviewBounds[windowId] = next
            ghostFrameOverlay.update(
                previewRect = next,
                activeEdge = ResizeEdge.NONE,
                swapTargetRect = swapRect,
                pointerX = rawX,
                pointerY = rawY
            )
            tilingCoordinator.setSwapPreviewTarget(swapTargetId)
        }
    }

    private fun handleTitlebarDragEnd(windowId: String, rawX: Float, rawY: Float) {
        val anchor = dragAnchors.remove(windowId)
        val preview = dragPreviewBounds.remove(windowId)
        ghostFrameOverlay.hide()

        if (tilingCoordinator.layoutMode.value == TilingLayoutMode.FREEFORM) {
            if (preview != null && anchor != null && preview != anchor.initialBounds) {
                tilingCoordinator.commitFreeformBounds(windowId, preview, focusAfter = true)
            }
            tilingCoordinator.setSwapPreviewTarget(null)
            tilingCoordinator.setWindowDragging(windowId, false, commitFinalResize = false)
        } else {
            val swapTarget = tilingCoordinator.findSwapTarget(rawX, rawY, windowId)
            if (swapTarget != null) {
                tilingCoordinator.swapTileOrder(windowId, swapTarget)
            }
            tilingCoordinator.setSwapPreviewTarget(null)
            tilingCoordinator.setWindowDragging(windowId, false, commitFinalResize = swapTarget == null)
        }
    }

    private fun handleWindowResizeStart(
        windowId: String,
        edge: ResizeEdge,
        rawX: Float,
        rawY: Float,
        showTouchBadge: Boolean
    ) {
        tilingCoordinator.setWindowDragging(windowId, true)
        val slot = tilingCoordinator.activeSlots.value.firstOrNull { it.windowId == windowId } ?: return
        val label = tilingCoordinator.allWindows.value.firstOrNull { it.id == windowId }?.label.orEmpty()
        resizeAnchors[windowId] = DragAnchor(
            startRawX = rawX,
            startRawY = rawY,
            initialBounds = slot.fullSlotRect,
            label = label,
            edge = edge,
            showTouchBadge = showTouchBadge
        )
        resizePreviewBounds[windowId] = slot.fullSlotRect
        ghostFrameOverlay.show(
            initialRect = slot.fullSlotRect,
            label = label,
            activeEdge = edge,
            swapTargetRect = null,
            pointerX = rawX,
            pointerY = rawY,
            showTouchCursorBadge = showTouchBadge
        )
    }

    private fun handleWindowResizeMove(windowId: String, edge: ResizeEdge, rawX: Float, rawY: Float) {
        val anchor = resizeAnchors[windowId] ?: return
        val c = tilingCoordinator.constraints.value
        val usableArea = TilingLayoutEngine.computeUsableArea(c)
        val next = ResizeMath.applyResizeDelta(
            initialBounds = anchor.initialBounds,
            edge = edge,
            dx = (rawX - anchor.startRawX).roundToInt(),
            dy = (rawY - anchor.startRawY).roundToInt(),
            safeArea = usableArea,
            minWidth = c.minTileWidthPx,
            minHeight = c.minTileHeightPx
        )
        resizePreviewBounds[windowId] = next
        ghostFrameOverlay.update(
            previewRect = next,
            activeEdge = edge,
            swapTargetRect = null,
            pointerX = rawX,
            pointerY = rawY
        )
    }

    private fun handleWindowResizeEnd(windowId: String) {
        val anchor = resizeAnchors.remove(windowId)
        val preview = resizePreviewBounds.remove(windowId)
        ghostFrameOverlay.hide()
        if (preview != null && anchor != null && preview != anchor.initialBounds) {
            if (tilingCoordinator.layoutMode.value == TilingLayoutMode.FREEFORM) {
                tilingCoordinator.commitFreeformBounds(windowId, preview, focusAfter = true)
            } else {
                settingsStore.setLayoutMode(TilingLayoutMode.FREEFORM)
                tilingCoordinator.convertToFreeformAndCommitBounds(windowId, preview)
            }
        }
        tilingCoordinator.setWindowDragging(windowId, false, commitFinalResize = false)
    }

    private fun showWindowContextMenu(windowId: String, x: Float, y: Float) {
        val window = tilingCoordinator.allWindows.value.firstOrNull { it.id == windowId } ?: return
        val isPinned = settingsStore.settingsFlow.value.pinnedPackages.contains(window.packageName)
        showContextMenu(
            ContextMenuRequest(
                x = x,
                y = y,
                title = window.label,
                actions = listOf(
                    ContextMenuAction(
                        label = if (window.isMaximized) "Normal" else "Max",
                        icon = if (window.isMaximized) Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                        onClick = { tilingCoordinator.toggleMaximizeWindow(windowId) }
                    ),
                    ContextMenuAction(
                        label = "Min",
                        icon = Icons.Rounded.Remove,
                        onClick = { tilingCoordinator.minimizeWindow(windowId) }
                    ),
                    ContextMenuAction(
                        label = if (isPinned) "Unpin" else "Pin",
                        onClick = { settingsStore.togglePinPackage(window.packageName) }
                    ),
                    ContextMenuAction(
                        label = "Tutup",
                        icon = Icons.Rounded.Close,
                        isDestructive = true,
                        onClick = { tilingCoordinator.closeWindow(windowId) }
                    )
                )
            )
        )
    }

    private fun isIgnoredSystemTaskPackage(pkg: String): Boolean {
        if (pkg == appContext.packageName) return true
        if (pkg in IGNORED_SYSTEM_TASK_PACKAGES) return true
        return pkg.contains("screencapture", ignoreCase = true) ||
            pkg.contains("screenshot", ignoreCase = true)
    }

    private fun launchAppWithBounds(pkg: String, cls: String, bounds: PixelRect) {
        if (daemonBridge.isReady) {
            daemonBridge.launchComponentInFreeform(pkg, cls, bounds.left, bounds.top, bounds.right, bounds.bottom)
            appScope.launch {
                delay(35L)
                tilingCoordinator.syncFromPlatform()
                delay(90L)
                tilingCoordinator.syncFromPlatform()
            }
            return
        }
        val intent = if (cls.isNotBlank()) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(pkg, cls))
        } else {
            appContext.packageManager.getLaunchIntentForPackage(pkg)
        } ?: return

        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                Intent.FLAG_ACTIVITY_NO_ANIMATION
        )
        if (tilingCoordinator.visibleWindows.value.size > 1) {
            intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }

        val launchedWithBounds = runCatching {
            val options = ActivityOptions.makeBasic()
            options.setLaunchBounds(Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))
            runCatching {
                val method = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                method.invoke(options, WINDOWING_MODE_FREEFORM)
            }
            appContext.startActivity(intent, options.toBundle())
            true
        }.getOrDefault(false)

        if (!launchedWithBounds) {
            runCatching { appContext.startActivity(intent) }
        }
    }

    private fun readVolumeFraction(): Float {
        val am = audioManager ?: return 0.5f
        return runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        }.getOrDefault(0.5f)
    }

    private fun readBrightnessFraction(): Float {
        return runCatching {
            val value = Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            (value.toFloat() / 255f).coerceIn(0.05f, 1f)
        }.getOrDefault(0.6f)
    }

    private data class ChromeSnapshot(
        val slots: List<TileSlot>,
        val windowsById: Map<String, ManagedWindow>,
        val focusedWindowId: String?,
        val swapPreviewTargetId: String?,
        val preset: GlassQualityPreset,
        val uiScale: Float,
        val platformZOrderTaskIds: List<Int>
    )

    companion object {
        private const val TAG = "AppContainer"

        const val Z_DESKTOP_BG = 0
        const val Z_DESKTOP_ICON = 10
        const val Z_WINDOW_BASE = 20
        const val Z_TITLEBAR_DRAG = 30
        const val Z_TITLEBAR_BUTTON = 35
        const val Z_KEYBOARD_DRAG = 44
        const val Z_KEYBOARD_HANDLE = 45
        const val Z_TASKBAR = 50
        const val Z_POPUP = 70
        const val Z_CONTEXT_MENU = 90

        private const val WINDOWING_MODE_FREEFORM = 5
        private const val DAEMON_TASK_POLL_INTERVAL_MS = 1200L
        private const val DENSITY_SYNC_DEBOUNCE_MS = 220L
        private const val UNROUTED_CLICK_TOAST_THROTTLE_MS = 8000L
        private const val PENDING_TRACKPAD_TTL_MS = 500L
        private const val MAX_COMPENSATED_UI_SCALE = 3.20f

        private val IGNORED_SYSTEM_TASK_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.transsion.screencapture",
            "com.transsion.screenshot",
            "com.transsion.hilauncher",
            "com.transsion.XOSLauncher",
            "com.transsion.smartpanel"
        )

        fun parseKeyboardScale(raw: String): KeyboardScale =
            KeyboardScale.entries.firstOrNull { it.name == raw } ?: KeyboardScale.STANDARD

        private fun readInitialDisplaySize(context: Context): Pair<Int, Int> {
            val wm = context.getSystemService(WindowManager::class.java)
            if (wm != null) {
                val bounds = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
            val dm = context.resources.displayMetrics
            return dm.widthPixels.coerceAtLeast(1080) to dm.heightPixels.coerceAtLeast(1080)
        }

        private fun readStatusBarInsetPx(context: Context, density: Float): Int {
            val statusBarResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            return if (statusBarResId > 0) {
                context.resources.getDimensionPixelSize(statusBarResId)
            } else {
                (28f * density).roundToInt()
            }
        }

        private fun buildConstraints(
            context: Context,
            widthPx: Int,
            heightPx: Int,
            uiScale: Float = SettingsStore.DEFAULT_UI_SCALE_PERCENT / 100f,
            insets: SystemSafeInsets = DisplayInsetsReader.read(context)
        ): LayoutConstraints {
            val clampedScale = uiScale.coerceIn(
                SettingsStore.MIN_UI_SCALE_PERCENT / 100f,
                MAX_COMPENSATED_UI_SCALE
            )
            val rawDensity = context.resources.displayMetrics.density
            val statusBarInset = if (insets.top > 0) {
                insets.top
            } else {
                readStatusBarInsetPx(context, rawDensity)
            }
            val taskbarReserved = FloatingTaskbarOverlay.taskbarReservedBottomPx(
                rawDensity,
                insets.bottom,
                clampedScale
            )
            val titlebarHeight = (26f * rawDensity * clampedScale).roundToInt()
                .coerceAtLeast((16f * rawDensity).roundToInt())
            val gap = (5f * rawDensity * clampedScale).roundToInt().coerceAtLeast(2)
            val sidePadding = gap
            // Android's minimum freeform task width is measured in raw density dp, never uiScale.
            val minTileWidthPx = (TilingLayoutEngine.MIN_TILE_WIDTH_DP * rawDensity).roundToInt()
            val minTileHeightPx = (TilingLayoutEngine.MIN_TILE_HEIGHT_DP * rawDensity).roundToInt()
            return LayoutConstraints(
                displayWidth = widthPx,
                displayHeight = heightPx,
                statusBarInsetPx = statusBarInset,
                taskbarReservedBottomPx = taskbarReserved,
                titlebarHeightPx = titlebarHeight,
                gapPx = gap,
                sidePaddingPx = sidePadding,
                leftInsetPx = insets.left,
                rightInsetPx = insets.right,
                bottomInsetPx = insets.bottom,
                minTileWidthPx = minTileWidthPx,
                minTileHeightPx = minTileHeightPx
            )
        }
    }
}
