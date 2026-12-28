package com.canvalite.desktop

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.canvalite.desktop.config.CanvaConfig
import com.canvalite.desktop.config.PrefsStore
import com.canvalite.desktop.config.ScreenOrientationLock
import com.canvalite.desktop.mouse.CursorOverlayView
import com.canvalite.desktop.mouse.FloatingMousePadView
import com.canvalite.desktop.mouse.FullCursorTouchLayerView
import com.canvalite.desktop.mouse.InputMode
import com.canvalite.desktop.mouse.OtgDeviceMonitor
import com.canvalite.desktop.mouse.OtgDeviceStatus
import com.canvalite.desktop.mouse.VirtualMouseController
import com.canvalite.desktop.mouse.VirtualMouseMath
import com.canvalite.desktop.tabs.SplitOrientation
import com.canvalite.desktop.tabs.TabItem
import com.canvalite.desktop.tabs.TabManager
import com.canvalite.desktop.tabs.WorkspaceItem
import com.canvalite.desktop.tabs.WorkspaceKind
import com.canvalite.desktop.tabs.WorkspaceManager
import com.canvalite.desktop.ui.CollapsibleTabStripView
import com.canvalite.desktop.ui.LeftControlDrawerView
import com.canvalite.desktop.ui.LiquidGlassTheme
import com.canvalite.desktop.ui.RadialLiquidHubView
import com.canvalite.desktop.ui.SplitWorkspaceLayout
import com.canvalite.desktop.webview.CanvaDownloadListener
import com.canvalite.desktop.webview.CanvaWebChromeClient
import com.canvalite.desktop.webview.CanvaWebEventListener
import com.canvalite.desktop.webview.CanvaWebView
import com.canvalite.desktop.webview.CanvaWebViewClient
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), CanvaWebEventListener {

    private lateinit var prefs: PrefsStore
    private lateinit var rootFrame: FrameLayout
    private lateinit var blurTargetHost: LinearLayout
    private lateinit var tabStrip: CollapsibleTabStripView
    private lateinit var topBarShowHandle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var splitWorkspace: SplitWorkspaceLayout
    private lateinit var x11PointerLayer: FullCursorTouchLayerView
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var miniMousePill: FloatingMousePadView
    private lateinit var radialHub: RadialLiquidHubView
    private lateinit var leftDrawer: LeftControlDrawerView

    private lateinit var mouseController: VirtualMouseController
    private lateinit var otgMonitor: OtgDeviceMonitor
    private val workspaceManager = WorkspaceManager<CanvaWebView>()

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var edgeDownX = -1f
    private var edgeDownY = -1f
    private var edgeSwipedOpen = false
    private var wasOtgConnected = false
    private var externalCtrlHeld = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@registerForActivityResult

        val uris = mutableListOf<Uri>()
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let { uris.add(it) }
                }
            } else {
                data.data?.let { uris.add(it) }
            }
        }
        callback.onReceiveValue(uris.toTypedArray())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsStore(this)
        requestedOrientation = prefs.orientationLock.activityOrientation
        enableImmersiveFullscreen()

        buildHierarchy()
        wireControllers()
        createInitialWorkspaces()
        initOtgMonitor()
        setupBackNavigation()
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveFullscreen()
        } else {
            syncGlobalCtrlState(false)
        }
    }

    private fun syncGlobalCtrlState(held: Boolean) {
        if (externalCtrlHeld != held) {
            externalCtrlHeld = held
            mouseController.externalCtrlDown = held
            forEachWebViewAcrossWorkspaces { it.externalCtrlDown = held }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_CTRL_LEFT || code == KeyEvent.KEYCODE_CTRL_RIGHT) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                syncGlobalCtrlState(true)
            } else if (event.action == KeyEvent.ACTION_UP) {
                syncGlobalCtrlState(false)
            }
        } else if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.isCtrlPressed != externalCtrlHeld) {
                syncGlobalCtrlState(event.isCtrlPressed)
            }
        }
        val handled = super.dispatchKeyEvent(event)
        if (!handled && event.action == KeyEvent.ACTION_DOWN &&
            (event.isCtrlPressed || externalCtrlHeld) &&
            currentFocus !is android.widget.EditText
        ) {
            val activeWv = activeWebView()
            if (activeWv != null && activeWv.dispatchKeyEvent(event)) {
                return true
            }
        }
        return handled
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val isMouse = ev.isFromSource(InputDevice.SOURCE_MOUSE) ||
            (ev.pointerCount > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
        // Cutout & gesture-inset aware left-edge rightward swipe opens Left Control Center in both Portrait and Landscape
        if (!isMouse && !leftDrawer.isOpen) {
            val dp = resources.displayMetrics.density
            val insets = ViewCompat.getRootWindowInsets(rootFrame)
            val cutoutLeft = insets?.getInsets(WindowInsetsCompat.Type.displayCutout())?.left ?: 0
            val gestureLeft = insets?.getInsets(WindowInsetsCompat.Type.systemGestures())?.left ?: 0
            val safeLeft = maxOf(cutoutLeft, gestureLeft).toFloat()
            val edgeSlop = maxOf(52f * dp, safeLeft + 34f * dp)
            val triggerDist = 26f * dp
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeDownX = if (ev.rawX <= edgeSlop) ev.rawX else -1f
                    edgeDownY = ev.rawY
                    edgeSwipedOpen = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (edgeDownX >= 0f && !edgeSwipedOpen) {
                        val dx = ev.rawX - edgeDownX
                        val dy = ev.rawY - edgeDownY
                        if (dx > triggerDist && abs(dx) > abs(dy) * 1.45f) {
                            edgeSwipedOpen = true
                            if (radialHub.isExpanded) {
                                radialHub.collapse(animate = false)
                            }
                            openLeftDrawer()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    edgeDownX = -1f
                    edgeSwipedOpen = false
                }
            }
        } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            edgeDownX = -1f
            edgeSwipedOpen = false
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun buildHierarchy() {
        val dp = resources.displayMetrics.density

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B1220"))
        }

        // Vertical LinearLayout ensures the Top Bar pushes workspaceHost down with 0px overlap over WebViews
        blurTargetHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        tabStrip = CollapsibleTabStripView(this).apply {
            visibility = if (prefs.showTabStrip) View.VISIBLE else View.GONE
        }

        progressBar = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            visibility = View.GONE
        }

        val workspaceHost = FrameLayout(this)
        splitWorkspace = SplitWorkspaceLayout(this).apply {
            splitOrientationPreference = prefs.splitOrientation
        }
        x11PointerLayer = FullCursorTouchLayerView(this)
        cursorOverlay = CursorOverlayView(this)

        workspaceHost.addView(
            splitWorkspace,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        workspaceHost.addView(
            x11PointerLayer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        workspaceHost.addView(
            cursorOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        blurTargetHost.addView(
            tabStrip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        blurTargetHost.addView(
            progressBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (2 * dp).roundToInt().coerceAtLeast(2)
            )
        )
        blurTargetHost.addView(
            workspaceHost,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        rootFrame.addView(
            blurTargetHost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Minimalist top-edge Show/Hide pull handle when slim top bar is collapsed
        topBarShowHandle = TextView(this).apply {
            text = "▾"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Color.argb(235, 241, 245, 249))
            background = LiquidGlassTheme.createGlassPill(this@MainActivity, cornerRadiusDp = 999f, isSelected = false)
            LiquidGlassTheme.applyGlassElevation(this, 10f)
            LiquidGlassTheme.attachLiquidJellyPress(this)
            contentDescription = "Tampilkan Bilah Atas"
            visibility = if (prefs.showTabStrip) View.GONE else View.VISIBLE
            setOnClickListener {
                setTopIslandVisible(true)
            }
        }
        rootFrame.addView(
            topBarShowHandle,
            FrameLayout.LayoutParams((44 * dp).roundToInt(), (19 * dp).roundToInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (3 * dp).roundToInt()
                marginEnd = (10 * dp).roundToInt()
            }
        )

        miniMousePill = FloatingMousePadView(this).apply {
            applyGlassOpacity(prefs.glassOpacity)
        }
        rootFrame.addView(
            miniMousePill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        radialHub = RadialLiquidHubView(this)
        rootFrame.addView(
            radialHub,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        leftDrawer = LeftControlDrawerView(this)
        rootFrame.addView(
            leftDrawer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootFrame)

        rootFrame.post {
            restoreFloatingPositions()
            mouseController.centerCursorIfUnset(splitWorkspace.width, splitWorkspace.height, forceCenter = true)
        }
    }

    private fun restoreFloatingPositions() {
        val dp = resources.displayMetrics.density
        val w = rootFrame.width
        val h = rootFrame.height
        if (w <= 0 || h <= 0) return

        val pillW = miniMousePill.width.takeIf { it > 0 } ?: miniMousePill.measuredWidth
        val pillH = miniMousePill.height.takeIf { it > 0 } ?: miniMousePill.measuredHeight
        val defaultPillX = (14f * dp).coerceAtLeast(0f)
        val defaultPillY = (h - pillH - 18f * dp).coerceAtLeast(0f)
        val targetPillX = if (prefs.padPosX >= 0f) prefs.padPosX else defaultPillX
        val targetPillY = if (prefs.padPosY >= 0f) prefs.padPosY else defaultPillY
        val (clampedPadX, clampedPadY) = VirtualMouseMath.clampOverlayOffset(
            targetPillX, targetPillY, pillW, pillH, w, h
        )
        miniMousePill.x = clampedPadX
        miniMousePill.y = clampedPadY
        miniMousePill.adaptToParentBounds()

        if (prefs.pillPosX >= 0f && prefs.pillPosY >= 0f) {
            radialHub.setBubblePosition(prefs.pillPosX, prefs.pillPosY)
        } else {
            radialHub.setBubblePosition(-1f, -1f)
        }
    }

    private fun wireControllers() {
        mouseController = VirtualMouseController(splitWorkspace, cursorOverlay).apply {
            sensitivity = prefs.cursorSensitivity
            inputMode = prefs.inputMode
            onStateChanged = {
                miniMousePill.syncButtons()
                syncRadialHub()
            }
            onActivePaneAutoSwitched = { pane ->
                activeTabManager()?.activePane = pane
                renderWorkspaceUi()
            }
        }

        x11PointerLayer.mouseController = mouseController
        x11PointerLayer.onThreeFingerTap = {
            if (radialHub.isExpanded) {
                radialHub.collapse(animate = true)
            } else {
                radialHub.expand(RadialLiquidHubView.RadialPage.KEYS)
            }
        }
        miniMousePill.mouseController = mouseController

        splitWorkspace.onActivePaneChanged = { pane ->
            activeTabManager()?.activePane = pane
            renderWorkspaceUi()
        }

        miniMousePill.onPositionChanged = { nx, ny ->
            prefs.padPosX = nx
            prefs.padPosY = ny
        }
        miniMousePill.onHideRequested = {
            prefs.showMiniMousePill = false
            updateMiniMousePillVisibility()
        }

        tabStrip.onSelectTab = { id ->
            activeTabManager()?.selectTab(id)
            syncWorkspacePanes()
        }
        tabStrip.onCloseTab = { id ->
            activeWorkspace()?.let { ws ->
                closeTabInWorkspaceOrCloseWorkspace(ws, id)
            }
        }
        tabStrip.onSendToSplit = { id ->
            activeWorkspace()?.let { ws ->
                ws.tabManager.openInSplit(id) {
                    val (url, title) = defaultSplitSecondUrlAndTitle(ws.kind)
                    val wv = buildConfiguredWebView(ws.kind, url)
                    title to (url to wv)
                }
                syncWorkspacePanes()
            }
        }
        tabStrip.onNewTab = { openNewTabInActiveWorkspace() }
        tabStrip.onToggleSplit = { toggleSplitView() }
        tabStrip.onSwapSplit = {
            activeTabManager()?.swapPanes()
            syncWorkspacePanes()
        }
        tabStrip.onHideStrip = {
            setTopIslandVisible(false)
        }
        tabStrip.onOpenDrawer = { openLeftDrawer() }
        tabStrip.onSelectWorkspace = { wsId -> switchWorkspace(wsId) }
        tabStrip.onCloseWorkspace = { wsId -> closeWorkspace(wsId) }
        tabStrip.onCreateWorkspace = { kind ->
            createAndSelectWorkspace(kind, openWithSplit = (kind == WorkspaceKind.CANVA_STUDIO))
        }
        tabStrip.onNavigateUrl = { url ->
            navigateActiveTabOrSwitchWorkspace(url)
        }

        radialHub.onOpenLeftDrawer = { openLeftDrawer() }
        radialHub.onSelectInputMode = { nextMode -> applyInputMode(nextMode) }
        radialHub.onToggleTopBar = {
            setTopIslandVisible(!prefs.showTabStrip)
        }
        radialHub.onDragLockToggle = {
            mouseController.toggleDragLock()
            miniMousePill.syncButtons()
            syncRadialHub()
        }
        radialHub.onRightClick = {
            mouseController.rightClick()
        }
        radialHub.onScroll = { hx, vy ->
            mouseController.scroll(hx, vy)
        }
        radialHub.onZoomCanvas = { delta ->
            mouseController.zoomCanvas(delta)
        }
        radialHub.onModifierToggle = { nextMods ->
            mouseController.modifiers = nextMods
            syncRadialHub()
        }
        radialHub.onShortcutAction = { action ->
            dispatchDesktopShortcut(action)
        }
        radialHub.onToggleKeyboard = {
            toggleSoftKeyboardOnActiveWebView()
        }
        radialHub.onPositionChanged = { nx, ny ->
            prefs.pillPosX = nx
            prefs.pillPosY = ny
        }

        leftDrawer.callbacks = object : LeftControlDrawerView.Callbacks {
            override fun onDrawerVisibilityChanged(open: Boolean) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    blurTargetHost.setRenderEffect(
                        if (open) RenderEffect.createBlurEffect(26f, 26f, Shader.TileMode.CLAMP) else null
                    )
                }
            }

            override fun onSelectInputMode(mode: InputMode) {
                applyInputMode(mode)
            }

            override fun onToggleMiniMousePill(show: Boolean) {
                updateMiniMousePillVisibility()
            }

            override fun onNavBack() {
                val wv = activeWebView()
                if (wv != null && wv.canGoBack()) wv.goBack()
            }

            override fun onNavForward() {
                val wv = activeWebView()
                if (wv != null && wv.canGoForward()) wv.goForward()
            }

            override fun onNavReload() {
                activeWebView()?.reload()
            }

            override fun onNavigateUrl(url: String) {
                navigateActiveTabOrSwitchWorkspace(url)
            }

            override fun onToggleTabStrip() {
                setTopIslandVisible(tabStrip.visibility != View.VISIBLE)
            }

            override fun onNewTab() {
                openNewTabInActiveWorkspace()
            }

            override fun onToggleSplit() {
                toggleSplitView()
            }

            override fun onSwapSplit() {
                activeTabManager()?.swapPanes()
                syncWorkspacePanes()
            }

            override fun onSelectWorkspace(workspaceId: Long) {
                switchWorkspace(workspaceId)
            }

            override fun onCloseWorkspace(workspaceId: Long) {
                closeWorkspace(workspaceId)
            }

            override fun onCreateWorkspace(kind: WorkspaceKind, openWithSplit: Boolean) {
                createAndSelectWorkspace(kind, openWithSplit)
            }

            override fun onDesktopWidthSelected(widthPx: Int) {
                forEachWebViewAcrossWorkspaces { it.setDesktopWidthPreset(widthPx, reapplyAutoFit = false) }
                activeTabManager()?.getPrimaryTab()?.payload?.applyAutoFit()
                activeTabManager()?.getSecondaryTab()?.payload?.applyAutoFit()
                Toast.makeText(this@MainActivity, "Desktop: ${widthPx}px (Auto-Fit)", Toast.LENGTH_SHORT).show()
            }

            override fun onZoomAction(action: LeftControlDrawerView.ZoomAction) {
                val wv = activeWebView() ?: return
                when (action) {
                    LeftControlDrawerView.ZoomAction.AUTO_FIT -> wv.applyAutoFit()
                    LeftControlDrawerView.ZoomAction.ZOOM_IN -> wv.zoomViewportByFactor(1.18f)
                    LeftControlDrawerView.ZoomAction.ZOOM_OUT -> wv.zoomViewportByFactor(0.84f)
                    LeftControlDrawerView.ZoomAction.SCALE_75 -> wv.zoomViewportToScale(0.75f)
                    LeftControlDrawerView.ZoomAction.SCALE_100 -> wv.zoomViewportToScale(1.0f)
                    LeftControlDrawerView.ZoomAction.SCALE_125 -> wv.zoomViewportToScale(1.25f)
                }
            }

            override fun onOrientationChanged(lock: ScreenOrientationLock) {
                requestedOrientation = lock.activityOrientation
            }

            override fun onSplitOrientationChanged(pref: SplitOrientation) {
                splitWorkspace.splitOrientationPreference = pref
            }

            override fun onPadConfigChanged() {
                mouseController.sensitivity = prefs.cursorSensitivity
                miniMousePill.applyGlassOpacity(prefs.glassOpacity)
            }

            override fun onResetPositions() {
                prefs.padPosX = -1f
                prefs.padPosY = -1f
                prefs.pillPosX = -1f
                prefs.pillPosY = -1f
                radialHub.collapse(animate = false)
                rootFrame.post { restoreFloatingPositions() }
            }

            override fun onClearCache() {
                activeWebView()?.clearCache(true)
                Toast.makeText(this@MainActivity, "Cache WebView dibersihkan", Toast.LENGTH_SHORT).show()
            }
        }

        applyInputMode(prefs.inputMode)
    }

    private fun initOtgMonitor() {
        otgMonitor = OtgDeviceMonitor(this)
        otgMonitor.onStatusChanged = { status ->
            handleOtgStatusChange(status)
        }
        otgMonitor.start(notifyImmediately = false)

        val initial = otgMonitor.currentStatus
        wasOtgConnected = initial.hasAnyOtgInput
        if (initial.hasAnyOtgInput && prefs.autoSwitchOtg && mouseController.inputMode != InputMode.OTG) {
            applyInputMode(InputMode.OTG)
            Toast.makeText(
                this,
                "OTG aktif: ${formatOtgSummary(initial)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun handleOtgStatusChange(status: OtgDeviceStatus) {
        val connectedNow = status.hasAnyOtgInput
        if (connectedNow && !wasOtgConnected) {
            if (prefs.autoSwitchOtg && mouseController.inputMode != InputMode.OTG) {
                applyInputMode(InputMode.OTG)
            }
            Toast.makeText(
                this,
                "OTG terdeteksi (${formatOtgSummary(status)})",
                Toast.LENGTH_SHORT
            ).show()
        } else if (!connectedNow && wasOtgConnected) {
            if (prefs.autoSwitchOtg && mouseController.inputMode == InputMode.OTG) {
                applyInputMode(InputMode.TRACKPAD)
                Toast.makeText(
                    this,
                    "OTG dilepas — beralih ke X11 Pad",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        wasOtgConnected = connectedNow
    }

    private fun formatOtgSummary(status: OtgDeviceStatus): String {
        return buildList {
            if (status.hasMouse) add("Mouse")
            if (status.hasKeyboard) add("Keyboard")
        }.joinToString(" + ").ifEmpty { "HID" }
    }

    private fun createInitialWorkspaces() {
        val canvaWs = createWorkspaceItem(
            name = getString(R.string.workspace_canva),
            kind = WorkspaceKind.CANVA_STUDIO,
            initialUrl = CanvaConfig.TARGET_URL,
            initialTitle = getString(R.string.tab_home),
            attachToManager = true,
            loadImmediately = true
        )
        // Secondary Desktop Browser workspace ready in background (URL loaded lazily on first switch)
        createWorkspaceItem(
            name = "Browser",
            kind = WorkspaceKind.DESKTOP_BROWSER,
            initialUrl = CanvaConfig.DEFAULT_BROWSER_URL,
            initialTitle = "Google",
            attachToManager = true,
            loadImmediately = false
        )
        workspaceManager.selectWorkspace(canvaWs.id)
        syncWorkspacePanes()
    }

    private fun createWorkspaceItem(
        name: String,
        kind: WorkspaceKind,
        initialUrl: String,
        initialTitle: String,
        attachToManager: Boolean,
        loadImmediately: Boolean
    ): WorkspaceItem<CanvaWebView> {
        val ws = if (attachToManager) {
            workspaceManager.createWorkspace(name, kind)
        } else {
            WorkspaceItem(
                id = workspaceManager.allocateWorkspaceId(),
                name = name,
                kind = kind,
                tabManager = TabManager()
            )
        }
        val urlToLoad = if (loadImmediately) initialUrl else null
        val wv = buildConfiguredWebView(kind, urlToLoad)
        ws.tabManager.addTab(initialTitle, initialUrl, wv, selectPrimary = true)
        return ws
    }

    private fun nextWorkspaceName(kind: WorkspaceKind): String {
        val existingCount = workspaceManager.workspaces.count { it.kind == kind }
        return when (kind) {
            WorkspaceKind.CANVA_STUDIO -> if (existingCount == 0) "Canva Studio" else "Canva ${existingCount + 1}"
            WorkspaceKind.DESKTOP_BROWSER -> if (existingCount == 0) "Browser" else "Browser ${existingCount + 1}"
        }
    }

    private fun createAndSelectWorkspace(kind: WorkspaceKind, openWithSplit: Boolean = false) {
        if (mouseController.dragLocked) {
            mouseController.releaseDragLock()
        }
        val initialUrl = if (kind == WorkspaceKind.CANVA_STUDIO) {
            CanvaConfig.TARGET_URL
        } else {
            CanvaConfig.DEFAULT_BROWSER_URL
        }
        val initialTitle = if (kind == WorkspaceKind.CANVA_STUDIO) {
            getString(R.string.tab_home)
        } else {
            "Google"
        }
        val ws = createWorkspaceItem(
            name = nextWorkspaceName(kind),
            kind = kind,
            initialUrl = initialUrl,
            initialTitle = initialTitle,
            attachToManager = true,
            loadImmediately = true
        )
        if (openWithSplit) {
            ws.tabManager.toggleSplit {
                createDefaultSecondSplitTab(kind, ws.tabManager)
            }
        }
        setTopIslandVisible(true)
        syncWorkspacePanes()
        Toast.makeText(
            this,
            "Workspace ${ws.name} aktif",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun switchWorkspace(workspaceId: Long) {
        if (workspaceId == workspaceManager.activeWorkspaceId) return
        if (mouseController.dragLocked) {
            mouseController.releaseDragLock()
        }
        workspaceManager.selectWorkspace(workspaceId)
        syncWorkspacePanes()
    }

    private fun closeWorkspace(workspaceId: Long) {
        if (mouseController.dragLocked) {
            mouseController.releaseDragLock()
        }
        workspaceManager.closeWorkspace(
            id = workspaceId,
            onDestroyTab = { removed -> removed.payload.destroy() },
            fallbackFactory = {
                createWorkspaceItem(
                    name = getString(R.string.workspace_canva),
                    kind = WorkspaceKind.CANVA_STUDIO,
                    initialUrl = CanvaConfig.TARGET_URL,
                    initialTitle = getString(R.string.tab_home),
                    attachToManager = false,
                    loadImmediately = true
                )
            }
        )
        syncWorkspacePanes()
    }

    private fun closeTabInWorkspaceOrCloseWorkspace(ws: WorkspaceItem<CanvaWebView>, tabId: Long) {
        when {
            ws.tabManager.tabs.size > 1 -> {
                ws.tabManager.closeTab(
                    tabId = tabId,
                    onDestroy = { removed -> removed.payload.destroy() },
                    fallbackFactory = { createDefaultTabForWorkspace(ws.kind, ws.tabManager) }
                )
                syncWorkspacePanes()
            }
            workspaceManager.workspaces.size > 1 -> {
                closeWorkspace(ws.id)
            }
            ws.kind == WorkspaceKind.CANVA_STUDIO -> {
                if (mouseController.dragLocked) {
                    mouseController.releaseDragLock()
                }
                workspaceManager.closeWorkspace(
                    id = ws.id,
                    onDestroyTab = { removed -> removed.payload.destroy() },
                    fallbackFactory = {
                        createWorkspaceItem(
                            name = nextWorkspaceName(WorkspaceKind.DESKTOP_BROWSER),
                            kind = WorkspaceKind.DESKTOP_BROWSER,
                            initialUrl = CanvaConfig.DEFAULT_BROWSER_URL,
                            initialTitle = "Google",
                            attachToManager = false,
                            loadImmediately = true
                        )
                    }
                )
                syncWorkspacePanes()
            }
            else -> {
                ws.tabManager.closeTab(
                    tabId = tabId,
                    onDestroy = { removed -> removed.payload.destroy() },
                    fallbackFactory = { createDefaultTabForWorkspace(ws.kind, ws.tabManager) }
                )
                syncWorkspacePanes()
            }
        }
    }

    private fun defaultSplitSecondUrlAndTitle(kind: WorkspaceKind): Pair<String, String> {
        return when (kind) {
            WorkspaceKind.CANVA_STUDIO -> CanvaConfig.PROJECTS_URL to "Proyek Canva"
            WorkspaceKind.DESKTOP_BROWSER -> CanvaConfig.DEFAULT_BROWSER_URL to "Google"
        }
    }

    private fun createDefaultTabForWorkspace(kind: WorkspaceKind, tm: TabManager<CanvaWebView>): TabItem<CanvaWebView> {
        val url = if (kind == WorkspaceKind.CANVA_STUDIO) CanvaConfig.TARGET_URL else CanvaConfig.DEFAULT_BROWSER_URL
        val title = if (kind == WorkspaceKind.CANVA_STUDIO) getString(R.string.tab_home) else "Google"
        val wv = buildConfiguredWebView(kind, url)
        return TabItem(tm.allocateId(), title, url, wv)
    }

    private fun createDefaultSecondSplitTab(kind: WorkspaceKind, tm: TabManager<CanvaWebView>): TabItem<CanvaWebView> {
        val (url, title) = defaultSplitSecondUrlAndTitle(kind)
        val wv = buildConfiguredWebView(kind, url)
        return TabItem(tm.allocateId(), title, url, wv)
    }

    private fun activeWorkspace(): WorkspaceItem<CanvaWebView>? = workspaceManager.getActiveWorkspace()
    private fun activeTabManager(): TabManager<CanvaWebView>? = workspaceManager.getActiveTabManager()
    private fun activeWebView(): CanvaWebView? = activeTabManager()?.getActiveTab()?.payload

    private fun forEachWebViewAcrossWorkspaces(block: (CanvaWebView) -> Unit) {
        workspaceManager.workspaces.forEach { ws ->
            ws.tabManager.tabs.forEach { tab ->
                block(tab.payload)
            }
        }
    }

    private fun setTopIslandVisible(visible: Boolean) {
        prefs.showTabStrip = visible
        tabStrip.setIslandVisible(visible, animate = true)
        topBarShowHandle.visibility = if (visible) View.GONE else View.VISIBLE
        syncRadialHub()
    }

    private fun openLeftDrawer() {
        val ws = activeWorkspace()
        leftDrawer.open(
            prefs = prefs,
            currentMode = mouseController.inputMode,
            isSplitActive = ws?.tabManager?.isSplitActive == true,
            tabsVisible = prefs.showTabStrip,
            workspaces = workspaceManager.workspaces,
            activeWorkspaceId = workspaceManager.activeWorkspaceId
        )
    }

    private fun openNewTabInActiveWorkspace(customUrl: String? = null) {
        val ws = activeWorkspace() ?: return
        val fallbackUrl = if (ws.kind == WorkspaceKind.CANVA_STUDIO) {
            CanvaConfig.TARGET_URL
        } else {
            CanvaConfig.DEFAULT_BROWSER_URL
        }
        val targetUrl = customUrl ?: fallbackUrl
        val title = if (ws.kind == WorkspaceKind.CANVA_STUDIO) "Tab Canva" else "Tab Web"
        val wv = buildConfiguredWebView(ws.kind, targetUrl)
        val added = ws.tabManager.addTab(title, targetUrl, wv, selectPrimary = true)
        ws.tabManager.selectTab(added.id)
        syncWorkspacePanes()
    }

    private fun navigateActiveTabOrSwitchWorkspace(rawUrl: String) {
        val targetUrl = CanvaConfig.normalizeInputUrlOrSearch(rawUrl)
        val ws = activeWorkspace() ?: return
        if (ws.kind == WorkspaceKind.CANVA_STUDIO && !CanvaConfig.isCanvaUrl(targetUrl)) {
            val browserWs = workspaceManager.workspaces.firstOrNull { it.kind == WorkspaceKind.DESKTOP_BROWSER }
            if (browserWs != null) {
                workspaceManager.selectWorkspace(browserWs.id)
                val targetTab = browserWs.tabManager.getActiveTab()
                targetTab?.url = targetUrl
                targetTab?.payload?.loadUrl(targetUrl)
                setTopIslandVisible(true)
                syncWorkspacePanes()
            } else {
                val created = createWorkspaceItem(
                    name = nextWorkspaceName(WorkspaceKind.DESKTOP_BROWSER),
                    kind = WorkspaceKind.DESKTOP_BROWSER,
                    initialUrl = targetUrl,
                    initialTitle = "Web",
                    attachToManager = true,
                    loadImmediately = true
                )
                workspaceManager.selectWorkspace(created.id)
                setTopIslandVisible(true)
                syncWorkspacePanes()
            }
            return
        }
        val activeTab = ws.tabManager.getActiveTab() ?: return
        activeTab.url = targetUrl
        activeTab.payload.loadUrl(targetUrl)
        renderWorkspaceUi()
    }

    private fun toggleSplitView() {
        val ws = activeWorkspace() ?: return
        val active = ws.tabManager.toggleSplit {
            createDefaultSecondSplitTab(ws.kind, ws.tabManager)
        }
        if (active) {
            setTopIslandVisible(true)
        }
        syncWorkspacePanes()
    }

    private fun applyInputMode(mode: InputMode) {
        prefs.inputMode = mode
        mouseController.inputMode = mode
        x11PointerLayer.visibility = if (mode == InputMode.TRACKPAD) View.VISIBLE else View.GONE
        val isTouch = mode == InputMode.TOUCH
        val isOtg = mode == InputMode.OTG
        forEachWebViewAcrossWorkspaces { wv ->
            wv.otgModeActive = isOtg
            wv.suppressLongPressContextMenu = !isTouch
            wv.externalCtrlDown = externalCtrlHeld
        }
        if (isOtg) {
            activeWebView()?.requestFocus()
        }
        updateMiniMousePillVisibility()
        miniMousePill.syncButtons()
        syncRadialHub()
    }

    private fun updateMiniMousePillVisibility() {
        val visible = mouseController.inputMode == InputMode.TRACKPAD && prefs.showMiniMousePill
        miniMousePill.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            rootFrame.post { restoreFloatingPositions() }
        }
    }

    private fun syncRadialHub() {
        val ws = activeWorkspace()
        val accent = when (ws?.kind) {
            WorkspaceKind.DESKTOP_BROWSER -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#7D2AE8")
        }
        radialHub.syncState(
            inputMode = mouseController.inputMode,
            workspaceColor = accent,
            isDragLocked = mouseController.dragLocked,
            modifiers = mouseController.modifiers,
            tabCount = ws?.tabManager?.tabs?.size ?: 1,
            isSplit = ws?.tabManager?.isSplitActive == true,
            topBarVisible = prefs.showTabStrip
        )
    }

    private fun buildConfiguredWebView(kind: WorkspaceKind, initialUrl: String?): CanvaWebView {
        val allowAllHosts = (kind == WorkspaceKind.DESKTOP_BROWSER)
        return CanvaWebView(this).apply {
            this.allowAllHosts = allowAllHosts
            this.otgModeActive = mouseController.inputMode == InputMode.OTG
            this.suppressLongPressContextMenu = mouseController.inputMode != InputMode.TOUCH
            this.externalCtrlDown = externalCtrlHeld
            setDesktopWidthPreset(prefs.desktopWidthPx, reapplyAutoFit = false)
            onFirstMouseTapFocus = {
                currentFocus?.takeIf { it !== this }?.clearFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(rootFrame.windowToken, 0)
            }
            onSoftKeyboardRequested = {
                requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
            onOtgMiddleClickUrl = { clickedUrl ->
                openUrlInOwningWorkspaceTab(this, clickedUrl)
            }
            onOtgShortcutAction = { action ->
                handleWebViewOtgShortcut(this, action)
            }
            webViewClient = CanvaWebViewClient(this@MainActivity, this@MainActivity, allowAllHosts)
            webChromeClient = CanvaWebChromeClient(this@MainActivity, this@MainActivity, allowAllHosts)
            setDownloadListener(CanvaDownloadListener(this@MainActivity) { this })
            if (!initialUrl.isNullOrBlank()) {
                loadUrl(initialUrl)
            }
        }
    }

    private fun openUrlInOwningWorkspaceTab(sourceWebView: CanvaWebView, url: String) {
        val ws = workspaceManager.findWorkspaceByPayload(sourceWebView) ?: activeWorkspace() ?: return
        if (!CanvaConfig.isUrlAllowedInWebView(url, ws.kind == WorkspaceKind.DESKTOP_BROWSER)) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
            return
        }
        val child = buildConfiguredWebView(ws.kind, url)
        val added = ws.tabManager.addTab("Tab Baru", url, child, selectPrimary = true)
        ws.tabManager.selectTab(added.id)
        if (ws.id != workspaceManager.activeWorkspaceId) {
            workspaceManager.selectWorkspace(ws.id)
        }
        syncWorkspacePanes()
        Toast.makeText(this, "Dibuka di Tab ${ws.tabManager.tabs.size}", Toast.LENGTH_SHORT).show()
    }

    private fun handleWebViewOtgShortcut(sourceWebView: CanvaWebView, action: String) {
        val ws = workspaceManager.findWorkspaceByPayload(sourceWebView) ?: activeWorkspace() ?: return
        if (ws.id != workspaceManager.activeWorkspaceId) {
            workspaceManager.selectWorkspace(ws.id)
        }
        when (action) {
            "new_tab" -> openNewTabInActiveWorkspace()
            "close_tab" -> {
                val activeId = ws.tabManager.getActiveTab()?.id ?: return
                closeTabInWorkspaceOrCloseWorkspace(ws, activeId)
            }
            "next_tab" -> {
                val tabs = ws.tabManager.tabs
                if (tabs.size > 1) {
                    val curId = ws.tabManager.getActiveTab()?.id
                    val curIdx = tabs.indexOfFirst { it.id == curId }.coerceAtLeast(0)
                    val nextTab = tabs[(curIdx + 1) % tabs.size]
                    ws.tabManager.selectTab(nextTab.id)
                    syncWorkspacePanes()
                }
            }
        }
    }

    private fun dispatchDesktopShortcut(action: String) {
        val wv = activeWebView() ?: return
        wv.requestFocus()
        val (keyCode, ctrl, shift) = when (action) {
            "undo" -> Triple(KeyEvent.KEYCODE_Z, true, false)
            "redo" -> Triple(KeyEvent.KEYCODE_Z, true, true)
            "copy" -> Triple(KeyEvent.KEYCODE_C, true, false)
            "paste" -> Triple(KeyEvent.KEYCODE_V, true, false)
            "delete" -> Triple(KeyEvent.KEYCODE_FORWARD_DEL, false, false)
            "select_all" -> Triple(KeyEvent.KEYCODE_A, true, false)
            else -> Triple(0, false, false)
        }
        if (keyCode != 0) {
            var meta = 0
            if (ctrl) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            if (shift) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            val now = SystemClock.uptimeMillis()
            wv.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            wv.dispatchKeyEvent(KeyEvent(now, now + 15, KeyEvent.ACTION_UP, keyCode, 0, meta))
        }
        wv.evaluateJavascript(
            "window.__canvaliteDispatchShortcut && window.__canvaliteDispatchShortcut('$action');",
            null
        )
    }

    private fun toggleSoftKeyboardOnActiveWebView() {
        val wv = activeWebView() ?: return
        wv.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(wv, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun syncWorkspacePanes() {
        val ws = activeWorkspace() ?: return
        val primaryTab = ws.tabManager.getPrimaryTab() ?: return
        val secondaryTab = ws.tabManager.getSecondaryTab()

        val primary = primaryTab.payload
        val secondary = secondaryTab?.payload

        if (primary.url.isNullOrBlank() && primaryTab.url.isNotBlank()) {
            primary.loadUrl(primaryTab.url)
        }
        if (secondaryTab != null && secondary != null && secondary.url.isNullOrBlank() && secondaryTab.url.isNotBlank()) {
            secondary.loadUrl(secondaryTab.url)
        }

        splitWorkspace.activePane = ws.tabManager.activePane
        splitWorkspace.bindPanes(primary, secondary)

        progressBar.visibility = View.GONE
        if (mouseController.inputMode == InputMode.OTG) {
            activeWebView()?.requestFocus()
        }

        splitWorkspace.post {
            primary.applyAutoFit()
            secondary?.applyAutoFit()
        }

        renderWorkspaceUi()
        syncRadialHub()
    }

    private fun renderWorkspaceUi() {
        val activeUrl = activeTabManager()?.getActiveTab()?.url
        tabStrip.renderState(
            workspaces = workspaceManager.workspaces,
            activeWorkspaceId = workspaceManager.activeWorkspaceId,
            currentUrl = activeUrl
        )
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (radialHub.isExpanded) {
                    radialHub.collapse(animate = true)
                    return
                }
                if (leftDrawer.isOpen) {
                    leftDrawer.close()
                    return
                }
                val activeWv = activeWebView()
                if (activeWv != null && activeWv.canGoBack()) {
                    activeWv.goBack()
                    return
                }
                if (activeTabManager()?.isSplitActive == true) {
                    toggleSplitView()
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableImmersiveFullscreen()
        rootFrame.post {
            restoreFloatingPositions()
            miniMousePill.adaptToParentBounds()
            mouseController.centerCursorIfUnset(splitWorkspace.width, splitWorkspace.height)
            forEachWebViewAcrossWorkspaces { it.applyAutoFit() }
            if (mouseController.inputMode == InputMode.OTG) {
                activeWebView()?.requestFocus()
            }
        }
    }

    // --- CanvaWebEventListener callbacks ---

    override fun onPageMetadataChanged(webView: CanvaWebView, title: String?, url: String?) {
        val owner = workspaceManager.findWorkspaceByPayload(webView) ?: return
        owner.tabManager.updateMetadata(webView, title, url)
        if (owner.id == workspaceManager.activeWorkspaceId) {
            renderWorkspaceUi()
        }
    }

    override fun onProgressChanged(webView: CanvaWebView, progress: Int) {
        if (webView !== activeWebView()) return
        if (progress in 1..99) {
            progressBar.visibility = View.VISIBLE
            progressBar.progress = progress
        } else {
            progressBar.visibility = View.GONE
        }
    }

    override fun onOpenNewTab(childWebView: CanvaWebView) {
        val currentActive = activeWorkspace()
        val targetWs = when {
            currentActive != null &&
                (currentActive.kind == WorkspaceKind.DESKTOP_BROWSER) == childWebView.allowAllHosts -> currentActive
            else -> workspaceManager.workspaces.firstOrNull {
                (it.kind == WorkspaceKind.DESKTOP_BROWSER) == childWebView.allowAllHosts
            } ?: currentActive
        } ?: return

        childWebView.otgModeActive = mouseController.inputMode == InputMode.OTG
        childWebView.suppressLongPressContextMenu = mouseController.inputMode != InputMode.TOUCH
        childWebView.externalCtrlDown = externalCtrlHeld
        childWebView.onFirstMouseTapFocus = {
            currentFocus?.takeIf { it !== childWebView }?.clearFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(rootFrame.windowToken, 0)
        }
        childWebView.onSoftKeyboardRequested = {
            childWebView.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(childWebView, InputMethodManager.SHOW_IMPLICIT)
        }
        childWebView.onOtgMiddleClickUrl = { clickedUrl ->
            openUrlInOwningWorkspaceTab(childWebView, clickedUrl)
        }
        childWebView.onOtgShortcutAction = { action ->
            handleWebViewOtgShortcut(childWebView, action)
        }

        val defaultTitle = if (targetWs.kind == WorkspaceKind.DESKTOP_BROWSER) "Tab Web" else "Desain Canva"
        val fallbackUrl = if (targetWs.kind == WorkspaceKind.DESKTOP_BROWSER) {
            CanvaConfig.DEFAULT_BROWSER_URL
        } else {
            CanvaConfig.TARGET_URL
        }
        val added = targetWs.tabManager.addTab(
            title = defaultTitle,
            url = childWebView.url ?: fallbackUrl,
            payload = childWebView,
            selectPrimary = true
        )
        targetWs.tabManager.selectTab(added.id)
        if (targetWs.id != workspaceManager.activeWorkspaceId) {
            workspaceManager.selectWorkspace(targetWs.id)
        }
        syncWorkspacePanes()
        Toast.makeText(
            this,
            "Dibuka di Tab ${targetWs.tabManager.tabs.size} (${targetWs.name})",
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onOpenUrlInNewTab(url: String) {
        val ws = activeWorkspace() ?: return
        val tab = ws.tabManager.getActiveTab()?.payload
        if (tab != null) {
            openUrlInOwningWorkspaceTab(tab, url)
        } else {
            openNewTabInActiveWorkspace(url)
        }
    }

    override fun onOpenFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>,
        allowMultiple: Boolean
    ) {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = filePathCallback

        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            if (allowMultiple) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            val cleanMimes = acceptTypes.filter { it.contains("/") }.toTypedArray()
            if (cleanMimes.isNotEmpty()) {
                putExtra(Intent.EXTRA_MIME_TYPES, cleanMimes)
            }
        }
        try {
            fileChooserLauncher.launch(Intent.createChooser(intent, "Pilih File"))
        } catch (_: Exception) {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
        }
    }

    override fun onExternalUrlBlockedOrOpened(url: String, isMobileRedirect: Boolean) {
        val msg = if (isMobileRedirect) {
            "Redirect ke aplikasi Canva mobile diblokir (tetap di Mode Desktop)"
        } else {
            "Tautan eksternal dibuka di browser sistem"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        otgMonitor.stop()
        CookieManager.getInstance().flush()
        forEachWebViewAcrossWorkspaces { it.destroy() }
        super.onDestroy()
    }
}
