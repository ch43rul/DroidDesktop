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
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.droiddesktop.launcher.ime.DroidDesktopNullImeService
import com.droiddesktop.launcher.ime.FloatingFullKeyboardOverlay
import com.droiddesktop.launcher.ime.KeyboardKeyDispatcher
import com.droiddesktop.launcher.ime.KeyboardScale
import com.droiddesktop.launcher.input.DroidDesktopAccessibilityService
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.InputBackend
import com.droiddesktop.launcher.input.InputInjectionBridge
import com.droiddesktop.launcher.input.LiquidCursorOverlay
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.input.OverlayHitTestRegistry
import com.droiddesktop.launcher.input.OverlayTrackpadController
import com.droiddesktop.launcher.input.OverlayTrackpadPolicy
import com.droiddesktop.launcher.shader.GenieEffectOverlay
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.LiquidGlassShaderEngine
import com.droiddesktop.launcher.shizuku.ShizukuBridge
import com.droiddesktop.launcher.shizuku.ShizukuConnectionState
import com.droiddesktop.launcher.tiling.AutoTilingCoordinator
import com.droiddesktop.launcher.tiling.LayoutConstraints
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import com.droiddesktop.launcher.tiling.TilingPlatformActions
import com.droiddesktop.launcher.tiling.TitlebarHitTarget
import com.droiddesktop.launcher.tiling.WindowChromeOverlayManager
import com.droiddesktop.launcher.ui.ContextMenuAction
import com.droiddesktop.launcher.ui.ContextMenuRequest
import com.droiddesktop.launcher.ui.DesktopActivity
import com.droiddesktop.launcher.ui.FloatingTaskbarOverlay
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Remove
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Manual dependency-injection container wiring all DroidDesktop Wave 1 subsystems together
 * (Shizuku bridge, AGSL shaders, auto-tiling, XFCE trackpad, Null IME, floating keyboard,
 * taskbar, popups, and window chrome).
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsStore: SettingsStore = SettingsStore(appContext)
    val memoryGuard: MemoryGuard = MemoryGuard(appContext)
    val installedAppsRepository: InstalledAppsRepository = InstalledAppsRepository(appContext)
    val sensorTiltTracker: SensorTiltTracker = SensorTiltTracker(appContext)
    val shizukuBridge: ShizukuBridge = ShizukuBridge(appContext)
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

    val genieOverlay: GenieEffectOverlay = GenieEffectOverlay(appContext, shaderEngine)

    private val _isStartMenuOpen = MutableStateFlow(false)
    val isStartMenuOpen: StateFlow<Boolean> = _isStartMenuOpen.asStateFlow()

    private val _isControlPanelOpen = MutableStateFlow(false)
    val isControlPanelOpen: StateFlow<Boolean> = _isControlPanelOpen.asStateFlow()

    private val _isVirtualKeyboardOpen = MutableStateFlow(false)
    val isVirtualKeyboardOpen: StateFlow<Boolean> = _isVirtualKeyboardOpen.asStateFlow()

    private val _isSetupWizardOpen = MutableStateFlow(false)
    val isSetupWizardOpen: StateFlow<Boolean> = _isSetupWizardOpen.asStateFlow()

    private val _contextMenuState = MutableStateFlow<ContextMenuRequest?>(null)
    val contextMenuState: StateFlow<ContextMenuRequest?> = _contextMenuState.asStateFlow()

    private val _currentDisplaySize = MutableStateFlow(readInitialDisplaySize(appContext))
    val currentDisplaySize: StateFlow<Pair<Int, Int>> = _currentDisplaySize.asStateFlow()

    private val _volumeFraction = MutableStateFlow(readVolumeFraction())
    val volumeFraction: StateFlow<Float> = _volumeFraction.asStateFlow()

    private val _brightnessFraction = MutableStateFlow(readBrightnessFraction())
    val brightnessFraction: StateFlow<Float> = _brightnessFraction.asStateFlow()

    private val _taskbarAttached = MutableStateFlow(false)
    val taskbarAttached: StateFlow<Boolean> = _taskbarAttached.asStateFlow()

    private val _isActivityResumed = MutableStateFlow(false)

    @Volatile
    private var lastFloatingKeyboardBounds: PixelRect? = null
    private val lastDragPositions = HashMap<String, Pair<Float, Float>>()
    private var cursorOverlay: LiquidCursorOverlay? = null
    private var cursorOverlayUsesAccessibility = false
    private var overlayBoundToAccessibility = false
    private var lastOverlayWindowManager: WindowManager? = null
    private var autoNullImeAttempted = false
    private var shizukuTaskPollerJob: Job? = null

    val tilingCoordinator: AutoTilingCoordinator = AutoTilingCoordinator(
        platformActions = object : TilingPlatformActions {
            override fun launchFreeform(pkg: String, cls: String, bounds: PixelRect) {
                launchAppWithBounds(pkg, cls, bounds)
            }

            override fun resizeTask(taskId: Int, bounds: PixelRect) {
                if (shizukuBridge.isReady) {
                    shizukuBridge.resizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
                }
            }

            override fun focusTask(taskId: Int) {
                if (shizukuBridge.isReady) {
                    shizukuBridge.focusTask(taskId)
                }
            }

            override fun minimizeTask(taskId: Int) {
                if (shizukuBridge.isReady) {
                    shizukuBridge.minimizeTask(taskId)
                }
            }

            override fun closeTask(taskId: Int) {
                if (shizukuBridge.isReady) {
                    shizukuBridge.closeTask(taskId)
                }
            }

            override fun queryVisibleTasks(onResult: (tasks: List<Triple<Int, String, PixelRect>>) -> Unit) {
                if (!shizukuBridge.isReady) {
                    onResult(emptyList())
                    return
                }
                shizukuBridge.getVisibleTasksRaw { raw ->
                    if (raw.size < TASK_RECORD_STRIDE) {
                        onResult(emptyList())
                        return@getVisibleTasksRaw
                    }
                    shizukuBridge.getVisibleTaskPackages { packages ->
                        val parsed = ArrayList<Triple<Int, String, PixelRect>>(raw.size / TASK_RECORD_STRIDE)
                        var idx = 0
                        var recordIndex = 0
                        while (idx + (TASK_RECORD_STRIDE - 1) < raw.size) {
                            val taskId = raw[idx]
                            val left = raw[idx + 1]
                            val top = raw[idx + 2]
                            val right = raw[idx + 3]
                            val bottom = raw[idx + 4]
                            val pkg = packages.getOrNull(recordIndex)
                            if (!pkg.isNullOrBlank() && pkg != appContext.packageName) {
                                parsed.add(
                                    Triple(taskId, pkg, PixelRect(left, top, right, bottom))
                                )
                            }
                            idx += TASK_RECORD_STRIDE
                            recordIndex++
                        }
                        onResult(parsed)
                    }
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
            heightPx = _currentDisplaySize.value.second
        ),
        initialLayoutMode = settingsStore.settingsFlow.value.layoutMode
    )

    val windowChromeManager: WindowChromeOverlayManager = WindowChromeOverlayManager(
        context = appContext,
        onMinimize = { windowId -> tilingCoordinator.minimizeWindow(windowId) },
        onToggleMaximize = { windowId -> tilingCoordinator.toggleMaximizeWindow(windowId) },
        onClose = { windowId -> tilingCoordinator.closeWindow(windowId) },
        onFocus = { windowId -> tilingCoordinator.focusWindow(windowId) },
        onDragMove = { windowId, rawX, rawY, dx, dy ->
            handleTitlebarDragMove(windowId, rawX, rawY, dx, dy)
        },
        onDragEnd = { windowId, rawX, rawY ->
            handleTitlebarDragEnd(windowId, rawX, rawY)
        },
        iconProvider = { pkg -> installedAppsRepository.getAppIcon(pkg) },
        onHitTargetsUpdated = { targets -> registerTitlebarHitTargets(targets) }
    )

    val floatingKeyboardOverlay: FloatingFullKeyboardOverlay = FloatingFullKeyboardOverlay(
        context = appContext,
        dispatcher = object : KeyboardKeyDispatcher {
            override fun injectKeyEvent(keyCode: Int, action: Int, metaState: Int) {
                shizukuBridge.injectKeyEvent(keyCode, action, metaState)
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
            DroidDesktopAccessibilityService.instance.value?.setFloatingKeyboardBounds(bounds)
            overlayTrackpadController.setFloatingKeyboardBounds(bounds)
            _isVirtualKeyboardOpen.value = bounds != null && floatingKeyboardOverlay.isVisible
        }
    )

    val taskbarOverlay: FloatingTaskbarOverlay = FloatingTaskbarOverlay(
        context = appContext,
        container = this
    )

    private val accessibilityServiceHook = object : DroidDesktopAccessibilityService.ServiceHook {
        override fun onServiceConnected(service: DroidDesktopAccessibilityService) {
            appScope.launch {
                val settings = settingsStore.settingsFlow.value
                val (w, h) = _currentDisplaySize.value
                overlayTrackpadController.detach()
                stopShizukuTaskPoller()

                service.attachInputBridge(inputBridge)
                service.updateDisplaySize(w, h)
                service.setTrackpadSensitivity(settings.pointerSensitivity)
                service.setTrackpadAcceleration(settings.pointerAcceleration)
                service.setFloatingKeyboardBounds(lastFloatingKeyboardBounds)
                service.setTrackpadCaptureEnabled(settings.trackpadEnabled)

                val wm = service.getSystemService(WindowManager::class.java)
                if (wm != null) {
                    attachOverlays(wm, useAccessibilityOverlay = true)
                }
                attachCursorOverlay(service, useAccessibilityOverlay = true)
                syncOverlayTrackpadAndCursorState()
                syncSystemCursorVisibility()
            }
        }

        override fun onServiceDisconnected(service: DroidDesktopAccessibilityService) {
            appScope.launch {
                detachCursorOverlay()
                if (overlayBoundToAccessibility) {
                    detachOverlays()
                }
                if (isOverlayGranted()) {
                    val appWm = appContext.getSystemService(WindowManager::class.java)
                    if (appWm != null) {
                        attachOverlays(appWm, useAccessibilityOverlay = false)
                    }
                }
                syncOverlayTrackpadAndCursorState()
                startShizukuTaskPollerIfNeeded()
            }
        }

        override fun onForegroundPackageChanged(packageName: String) {
            if (packageName.isBlank()) return
            if (packageName == appContext.packageName) {
                if (tilingCoordinator.visibleWindows.value.isEmpty()) {
                    shaderEngine.setDesktopVisible(true)
                }
                return
            }
            if (IGNORED_SYSTEM_PACKAGES.contains(packageName) || packageName.contains("inputmethod")) {
                return
            }
            val app = installedAppsRepository.getAppByPackage(packageName)
            val label = app?.label ?: packageName.substringAfterLast('.').ifBlank { packageName }
            tilingCoordinator.onExternalTaskDetected(packageName, label)
        }

        override fun onDisplayConfigurationChanged(widthPx: Int, heightPx: Int) {
            updateDisplayMetrics(DroidDesktopAccessibilityService.instance.value ?: appContext, widthPx, heightPx)
        }
    }

    init {
        inputBridge.setInputBackend(object : InputBackend {
            override val isShizukuReady: Boolean
                get() = shizukuBridge.isReady

            override val requiresOverlayPassThrough: Boolean
                get() = DroidDesktopAccessibilityService.instance.value == null && overlayTrackpadController.isAttached

            override fun injectHover(x: Float, y: Float) {
                shizukuBridge.injectMouseHover(x, y)
            }

            override fun injectPrimaryClick(x: Float, y: Float) {
                shizukuBridge.injectPrimaryClick(x, y)
            }

            override fun injectSecondaryClick(x: Float, y: Float) {
                shizukuBridge.injectSecondaryClick(x, y)
            }

            override fun injectDrag(action: Int, x: Float, y: Float, downTimeMs: Long) {
                shizukuBridge.injectDragEvent(action, x, y, downTimeMs)
            }

            override fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float) {
                shizukuBridge.injectScroll(x, y, vDelta, hDelta)
            }

            override fun performWithPassThrough(durationMs: Long, block: () -> Unit) {
                overlayTrackpadController.withPassThrough(durationMs, block)
            }

            override fun replayInterpolatedDrag(
                startX: Float,
                startY: Float,
                endX: Float,
                endY: Float,
                durationMs: Long
            ) {
                if (!shizukuBridge.isReady) return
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
                            shizukuBridge.injectDragEvent(action, px, py, downTime)
                            if (index < points.lastIndex) {
                                delay(stepDelayMs)
                            }
                        }
                    }
                }
            }

            override fun fallbackTap(x: Float, y: Float) {
                DroidDesktopAccessibilityService.instance.value?.performFallbackTap(x, y)
            }

            override fun fallbackLongPress(x: Float, y: Float) {
                DroidDesktopAccessibilityService.instance.value?.performFallbackLongPress(x, y)
            }

            override fun fallbackSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
                DroidDesktopAccessibilityService.instance.value?.performFallbackSwipe(x1, y1, x2, y2, durationMs)
            }
        })

        DroidDesktopAccessibilityService.serviceHook = accessibilityServiceHook
        installedAppsRepository.registerPackageReceiver()
        observeFlows()

        // Bind immediately if accessibility service was already alive before AppContainer init.
        DroidDesktopAccessibilityService.instance.value?.let { existing ->
            accessibilityServiceHook.onServiceConnected(existing)
        }
    }

    private fun observeFlows() {
        appScope.launch {
            settingsStore.settingsFlow.collect { settings ->
                shaderEngine.updateEffectivePreset(memoryGuard.effectivePreset(settings.glassQualityPreset))
                tilingCoordinator.setLayoutMode(settings.layoutMode)
                floatingKeyboardOverlay.updateScale(parseKeyboardScale(settings.keyboardScale))

                overlayTrackpadController.setSensitivity(settings.pointerSensitivity)
                overlayTrackpadController.setAcceleration(settings.pointerAcceleration)
                overlayTrackpadController.setEdgeScrollStripDp(settings.edgeScrollStripDp)

                DroidDesktopAccessibilityService.instance.value?.apply {
                    setTrackpadSensitivity(settings.pointerSensitivity)
                    setTrackpadAcceleration(settings.pointerAcceleration)
                    setTrackpadCaptureEnabled(settings.trackpadEnabled)
                }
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
                tilingCoordinator.activeSlots,
                tilingCoordinator.allWindows,
                tilingCoordinator.focusedWindowId,
                tilingCoordinator.swapPreviewTargetId,
                shaderEngine.effectivePreset
            ) { slots, windows, focusedId, swapId, preset ->
                ChromeSnapshot(slots, windows.associateBy { it.id }, focusedId, swapId, preset)
            }.collect { snap ->
                windowChromeManager.updateChrome(
                    slots = snap.slots,
                    windowsById = snap.windowsById,
                    focusedWindowId = snap.focusedWindowId,
                    swapPreviewTargetId = snap.swapPreviewTargetId,
                    qualityPreset = snap.preset
                )
            }
        }

        appScope.launch {
            shizukuBridge.connectionState.collect { state ->
                if (state == ShizukuConnectionState.CONNECTED) {
                    shizukuBridge.enableFreeformSettings()
                    tilingCoordinator.syncFromPlatform()
                    syncSystemCursorVisibility()
                    startShizukuTaskPollerIfNeeded()
                    if (!autoNullImeAttempted) {
                        autoNullImeAttempted = true
                        applyNullImeIfPossible()
                    }
                } else {
                    stopShizukuTaskPoller()
                }
                syncOverlayTrackpadAndCursorState()
            }
        }

        appScope.launch {
            taskbarOverlay.isAttachedFlow.collect { attached ->
                _taskbarAttached.value = attached
                if (attached) {
                    startShizukuTaskPollerIfNeeded()
                } else {
                    stopShizukuTaskPoller()
                }
            }
        }
    }

    fun attachOverlaysIfPermitted(windowManager: WindowManager? = null) {
        val accessibility = DroidDesktopAccessibilityService.instance.value
        if (accessibility != null) {
            val wm = accessibility.getSystemService(WindowManager::class.java)
            if (wm != null) {
                attachOverlays(wm, useAccessibilityOverlay = true)
                attachCursorOverlay(accessibility, useAccessibilityOverlay = true)
                syncOverlayTrackpadAndCursorState()
                return
            }
        }
        if (isOverlayGranted()) {
            val wm = windowManager ?: appContext.getSystemService(WindowManager::class.java)
            if (wm != null) {
                attachOverlays(wm, useAccessibilityOverlay = false)
                attachCursorOverlay(appContext, useAccessibilityOverlay = false)
                syncOverlayTrackpadAndCursorState()
            }
        }
    }

    private fun attachOverlays(windowManager: WindowManager, useAccessibilityOverlay: Boolean) {
        if (lastOverlayWindowManager === windowManager &&
            overlayBoundToAccessibility == useAccessibilityOverlay &&
            taskbarOverlay.isAttached
        ) {
            return
        }
        lastOverlayWindowManager = windowManager
        overlayBoundToAccessibility = useAccessibilityOverlay

        val (w, h) = _currentDisplaySize.value
        if (!useAccessibilityOverlay) {
            val settings = settingsStore.settingsFlow.value
            overlayTrackpadController.updateDisplaySize(w, h)
            overlayTrackpadController.setSensitivity(settings.pointerSensitivity)
            overlayTrackpadController.setAcceleration(settings.pointerAcceleration)
            overlayTrackpadController.setEdgeScrollStripDp(settings.edgeScrollStripDp)
            overlayTrackpadController.setFloatingKeyboardBounds(lastFloatingKeyboardBounds)
            // Attach FIRST so it stays at the lowest z-order below titlebars, taskbar, keyboard, and cursor.
            overlayTrackpadController.attach(windowManager)
        } else {
            overlayTrackpadController.detach()
        }

        genieOverlay.attach(windowManager, useAccessibilityOverlay)
        windowChromeManager.attach(windowManager, useAccessibilityOverlay)
        taskbarOverlay.attach(windowManager, useAccessibilityOverlay)

        taskbarOverlay.updateDisplaySize(w, h)
        refreshWindowChromeNow()
    }

    fun detachOverlays() {
        stopShizukuTaskPoller()
        overlayTrackpadController.detach()
        genieOverlay.detach()
        windowChromeManager.detach()
        taskbarOverlay.detach()
        hitTestRegistry.unregisterByPrefix("titlebar:")
        hitTestRegistry.unregisterByPrefix("taskbar:")
        hitTestRegistry.unregisterByPrefix("popup:")
        hitTestRegistry.unregisterByPrefix("context:")
        lastOverlayWindowManager = null
        overlayBoundToAccessibility = false
    }

    private fun attachCursorOverlay(hostContext: Context, useAccessibilityOverlay: Boolean) {
        if (cursorOverlay?.isShowing == true && cursorOverlayUsesAccessibility == useAccessibilityOverlay) {
            return
        }
        cursorOverlay?.hide()
        cursorOverlayUsesAccessibility = useAccessibilityOverlay
        cursorOverlay = LiquidCursorOverlay(hostContext, inputBridge.cursorUiState).also {
            it.show()
        }
        syncOverlayTrackpadAndCursorState()
    }

    private fun detachCursorOverlay() {
        cursorOverlay?.hide()
        cursorOverlay = null
        cursorOverlayUsesAccessibility = false
        inputBridge.setCursorVisible(false)
    }

    fun setActivityResumed(resumed: Boolean) {
        _isActivityResumed.value = resumed
        if (resumed) {
            refreshMemoryAndSensors()
            if (tilingCoordinator.visibleWindows.value.isEmpty()) {
                shaderEngine.setDesktopVisible(true)
            }
        }
        syncOverlayTrackpadAndCursorState()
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
        }
    }

    fun openSetupWizard(launchActivityIfBackground: Boolean = true) {
        dismissAllPopups()
        _isSetupWizardOpen.value = true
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

    fun applyNullImeIfPossible() {
        if (!shizukuBridge.isReady) return
        val nullImeId = getNullImeComponentId()
        shizukuBridge.getCurrentImeId { currentId ->
            if (!currentId.isNullOrBlank() && currentId != nullImeId) {
                settingsStore.setPreviousImeId(currentId)
            }
            shizukuBridge.setActiveIme(nullImeId)
        }
    }

    fun restorePreviousIme() {
        val previous = settingsStore.settingsFlow.value.previousImeId
        if (!shizukuBridge.isReady) return
        if (!previous.isNullOrBlank() && previous != getNullImeComponentId()) {
            shizukuBridge.setActiveIme(previous)
        } else {
            val fallback = inputMethodManager?.enabledInputMethodList
                ?.firstOrNull { it.packageName != appContext.packageName }
                ?.id
            if (!fallback.isNullOrBlank()) {
                shizukuBridge.setActiveIme(fallback)
            }
        }
    }

    fun updateDisplayMetrics(context: Context, widthPx: Int, heightPx: Int) {
        val safeW = widthPx.coerceAtLeast(320)
        val safeH = heightPx.coerceAtLeast(320)
        _currentDisplaySize.value = safeW to safeH
        val constraints = buildConstraints(context, safeW, safeH)
        tilingCoordinator.updateConstraints(constraints)
        taskbarOverlay.updateDisplaySize(safeW, safeH)
        overlayTrackpadController.updateDisplaySize(safeW, safeH)
        DroidDesktopAccessibilityService.instance.value?.updateDisplaySize(safeW, safeH)
        if (floatingKeyboardOverlay.isVisible) {
            floatingKeyboardOverlay.updateScale(parseKeyboardScale(settingsStore.settingsFlow.value.keyboardScale))
        }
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

    fun isAccessibilityEnabled(): Boolean {
        if (DroidDesktopAccessibilityService.instance.value != null) return true
        val enabled = runCatching {
            Settings.Secure.getString(
                appContext.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull().orEmpty()
        val expected = ComponentName(appContext, DroidDesktopAccessibilityService::class.java).flattenToString()
        val shortExpected = ComponentName(appContext, DroidDesktopAccessibilityService::class.java).flattenToShortString()
        return enabled.contains(expected, ignoreCase = true) ||
            enabled.contains(shortExpected, ignoreCase = true)
    }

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
        stopShizukuTaskPoller()
        detachCursorOverlay()
        detachOverlays()
        floatingKeyboardOverlay.destroy()
        sensorTiltTracker.stop()
        installedAppsRepository.unregisterPackageReceiver()
        shizukuBridge.destroy()
        DroidDesktopAccessibilityService.serviceHook = null
    }

    fun syncOverlayTrackpadAndCursorState() {
        val overlayOk = isOverlayGranted()
        val trackpadOn = settingsStore.settingsFlow.value.trackpadEnabled
        val a11yConnected = DroidDesktopAccessibilityService.instance.value != null
        val shizukuReady = shizukuBridge.isReady
        val desktopInForeground = _isActivityResumed.value && tilingCoordinator.visibleWindows.value.isEmpty()
        val wizardOpen = _isSetupWizardOpen.value

        val captureEnabled = OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
            overlayGranted = overlayOk,
            trackpadEnabled = trackpadOn,
            accessibilityConnected = a11yConnected,
            shizukuReady = shizukuReady,
            desktopInForeground = desktopInForeground,
            setupWizardOpen = wizardOpen
        )
        overlayTrackpadController.setCaptureEnabled(captureEnabled)

        val showCursor = OverlayTrackpadPolicy.shouldShowCursorOverlay(
            overlayGranted = overlayOk,
            trackpadEnabled = trackpadOn,
            accessibilityConnected = a11yConnected,
            shizukuReady = shizukuReady,
            desktopInForeground = desktopInForeground,
            setupWizardOpen = wizardOpen
        )
        inputBridge.setCursorVisible(showCursor && cursorOverlay?.isShowing == true)
    }

    private fun startShizukuTaskPollerIfNeeded() {
        if (!shizukuBridge.isReady ||
            DroidDesktopAccessibilityService.instance.value != null ||
            !taskbarOverlay.isAttached
        ) {
            return
        }
        if (shizukuTaskPollerJob?.isActive == true) return
        shizukuTaskPollerJob = appScope.launch {
            while (isActive &&
                shizukuBridge.isReady &&
                DroidDesktopAccessibilityService.instance.value == null &&
                taskbarOverlay.isAttached
            ) {
                tilingCoordinator.syncFromPlatform()
                delay(SHIZUKU_TASK_POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopShizukuTaskPoller() {
        shizukuTaskPollerJob?.cancel()
        shizukuTaskPollerJob = null
    }

    private fun syncSystemCursorVisibility() {
        if (!shizukuBridge.isReady) return
        val hideSystemCursor = settingsStore.settingsFlow.value.trackpadEnabled &&
            (DroidDesktopAccessibilityService.instance.value != null || overlayTrackpadController.isAttached)
        shizukuBridge.setSystemCursorVisibility(!hideSystemCursor)
    }

    private fun refreshWindowChromeNow() {
        windowChromeManager.updateChrome(
            slots = tilingCoordinator.activeSlots.value,
            windowsById = tilingCoordinator.allWindows.value.associateBy { it.id },
            focusedWindowId = tilingCoordinator.focusedWindowId.value,
            swapPreviewTargetId = tilingCoordinator.swapPreviewTargetId.value,
            qualityPreset = shaderEngine.effectivePreset.value
        )
    }

    private fun registerTitlebarHitTargets(targets: List<TitlebarHitTarget>) {
        hitTestRegistry.unregisterByPrefix("titlebar:")
        for (target in targets) {
            val id = target.windowId
            hitTestRegistry.register(
                OverlayHitTarget(
                    id = "titlebar:drag:$id",
                    rect = target.dragRect,
                    zLayer = Z_TITLEBAR_DRAG,
                    hoverContext = HoverContext.DRAGGABLE_CONTENT,
                    onClick = { tilingCoordinator.focusWindow(id) },
                    onRightClick = { rx, ry -> showWindowContextMenu(id, rx, ry) },
                    onDragStart = { rx, ry ->
                        lastDragPositions[id] = rx to ry
                        tilingCoordinator.focusWindow(id)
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
            hitTestRegistry.register(
                OverlayHitTarget(
                    id = "titlebar:min:$id",
                    rect = target.minimizeRect,
                    zLayer = Z_TITLEBAR_BUTTON,
                    hoverContext = HoverContext.CLICKABLE,
                    onClick = { tilingCoordinator.minimizeWindow(id) }
                )
            )
            hitTestRegistry.register(
                OverlayHitTarget(
                    id = "titlebar:max:$id",
                    rect = target.maximizeRect,
                    zLayer = Z_TITLEBAR_BUTTON,
                    hoverContext = HoverContext.CLICKABLE,
                    onClick = { tilingCoordinator.toggleMaximizeWindow(id) }
                )
            )
            hitTestRegistry.register(
                OverlayHitTarget(
                    id = "titlebar:close:$id",
                    rect = target.closeRect,
                    zLayer = Z_TITLEBAR_BUTTON,
                    hoverContext = HoverContext.CLICKABLE,
                    onClick = { tilingCoordinator.closeWindow(id) }
                )
            )
        }
    }

    private fun handleTitlebarDragMove(windowId: String, rawX: Float, rawY: Float, dx: Float, dy: Float) {
        if (tilingCoordinator.layoutMode.value == TilingLayoutMode.FREEFORM) {
            tilingCoordinator.moveFreeformWindow(windowId, dx.roundToInt(), dy.roundToInt())
            tilingCoordinator.setSwapPreviewTarget(null)
        } else {
            val swapTarget = tilingCoordinator.findSwapTarget(rawX, rawY, windowId)
            tilingCoordinator.setSwapPreviewTarget(swapTarget)
        }
    }

    private fun handleTitlebarDragEnd(windowId: String, rawX: Float, rawY: Float) {
        if (tilingCoordinator.layoutMode.value != TilingLayoutMode.FREEFORM) {
            val swapTarget = tilingCoordinator.findSwapTarget(rawX, rawY, windowId)
            if (swapTarget != null) {
                tilingCoordinator.swapTileOrder(windowId, swapTarget)
            }
        }
        tilingCoordinator.setSwapPreviewTarget(null)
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
                        label = if (window.isMaximized) "Restore Ukuran" else "Maximize",
                        icon = if (window.isMaximized) Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                        onClick = { tilingCoordinator.toggleMaximizeWindow(windowId) }
                    ),
                    ContextMenuAction(
                        label = "Minimize",
                        icon = Icons.Rounded.Remove,
                        onClick = { tilingCoordinator.minimizeWindow(windowId) }
                    ),
                    ContextMenuAction(
                        label = if (isPinned) "Unpin dari Taskbar" else "Pin ke Taskbar",
                        onClick = { settingsStore.togglePinPackage(window.packageName) }
                    ),
                    ContextMenuAction(
                        label = "Tutup Window",
                        icon = Icons.Rounded.Close,
                        isDestructive = true,
                        onClick = { tilingCoordinator.closeWindow(windowId) }
                    )
                )
            )
        )
    }

    private fun launchAppWithBounds(pkg: String, cls: String, bounds: PixelRect) {
        if (shizukuBridge.isReady) {
            shizukuBridge.launchComponentInFreeform(pkg, cls, bounds.left, bounds.top, bounds.right, bounds.bottom)
            return
        }
        val intent = if (cls.isNotBlank()) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(pkg, cls))
        } else {
            appContext.packageManager.getLaunchIntentForPackage(pkg)
        } ?: return

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)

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
        val slots: List<com.droiddesktop.launcher.tiling.TileSlot>,
        val windowsById: Map<String, com.droiddesktop.launcher.tiling.ManagedWindow>,
        val focusedWindowId: String?,
        val swapPreviewTargetId: String?,
        val preset: GlassQualityPreset
    )

    companion object {
        const val Z_DESKTOP_BG = 0
        const val Z_DESKTOP_ICON = 10
        const val Z_TITLEBAR_DRAG = 30
        const val Z_TITLEBAR_BUTTON = 35
        const val Z_TASKBAR = 50
        const val Z_POPUP = 70
        const val Z_CONTEXT_MENU = 90

        private const val TASK_RECORD_STRIDE = 6
        private const val WINDOWING_MODE_FREEFORM = 5
        private const val SHIZUKU_TASK_POLL_INTERVAL_MS = 1200L

        private val IGNORED_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.inputmethod.latin",
            "android"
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

        private fun buildConstraints(context: Context, widthPx: Int, heightPx: Int): LayoutConstraints {
            val density = context.resources.displayMetrics.density
            val statusBarResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusBarInset = if (statusBarResId > 0) {
                context.resources.getDimensionPixelSize(statusBarResId)
            } else {
                (28f * density).roundToInt()
            }
            val taskbarReserved = FloatingTaskbarOverlay.taskbarReservedBottomPx(density)
            val titlebarHeight = (36f * density).roundToInt()
            val gap = (8f * density).roundToInt()
            return LayoutConstraints(
                displayWidth = widthPx,
                displayHeight = heightPx,
                statusBarInsetPx = statusBarInset,
                taskbarReservedBottomPx = taskbarReserved,
                titlebarHeightPx = titlebarHeight,
                gapPx = gap,
                sidePaddingPx = gap
            )
        }
    }
}
