package com.droiddesktop.launcher.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.R
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.core.DisplayInsetsReader
import com.droiddesktop.launcher.core.SettingsStore
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.ManagedWindow
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.SystemSafeInsets
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme
import com.droiddesktop.launcher.ui.theme.GlassPalette
import com.droiddesktop.launcher.ui.theme.Win11Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

val LocalHitRefreshEpoch = compositionLocalOf { 0 }

private data class PopupUiSnapshot(
    val startOpen: Boolean = false,
    val controlOpen: Boolean = false,
    val contextMenu: ContextMenuRequest? = null
) {
    val anyVisible: Boolean
        get() = startOpen || controlOpen || contextMenu != null
}

/**
 * Compact persistent floating Liquid Glass Taskbar overlay occupying 95% of display width,
 * positioned strictly above Android's navigation bar using live system bar insets.
 *
 * Also hosts a card-sized (`WRAP_CONTENT`) on-demand popup overlay window using
 * `FLAG_WATCH_OUTSIDE_TOUCH` so Start Menu, Control Panel, and Context Menu never block
 * underlying apps or Android's navigation bar.
 */
class FloatingTaskbarOverlay(
    private val context: Context,
    private val container: AppContainer
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null

    private var taskbarView: ComposeView? = null
    private var taskbarOwner: OverlayLifecycleOwner? = null
    private var taskbarParams: WindowManager.LayoutParams? = null

    private var popupView: ComposeView? = null
    private var popupOwner: OverlayLifecycleOwner? = null
    private var popupParams: WindowManager.LayoutParams? = null
    private var popupObserverJob: Job? = null

    private val taskbarHitEpoch = mutableIntStateOf(0)
    private val popupHitEpoch = mutableIntStateOf(0)

    private var isHiddenForWizard = false
    private var lastPopupSnapshot = PopupUiSnapshot()

    private var lastDisplayWidth = 1080
    private var lastDisplayHeight = 2400
    private var lastInsets: SystemSafeInsets = SystemSafeInsets()
    private var uiScale: Float = SettingsStore.DEFAULT_UI_SCALE_PERCENT / 100f
    private var themeMode: DesktopThemeMode = DesktopThemeMode.WINDOWS_11

    private val _isAttachedFlow = MutableStateFlow(false)
    val isAttachedFlow: StateFlow<Boolean> = _isAttachedFlow.asStateFlow()

    val isAttached: Boolean
        get() = _isAttachedFlow.value

    val taskbarReservedBottomPx: Int
        get() = Companion.taskbarReservedBottomPx(
            context.resources.displayMetrics.density,
            DisplayInsetsReader.read(context, windowManager).bottom,
            uiScale,
            themeMode
        )

    private var pendingTaskbarRefresh: Runnable? = null
    private var pendingPopupRefresh: Runnable? = null

    fun setThemeMode(mode: DesktopThemeMode) {
        runOnMain {
            if (themeMode == mode) return@runOnMain
            themeMode = mode
            val wm = windowManager ?: return@runOnMain
            val insets = DisplayInsetsReader.read(context, wm)
            lastInsets = insets
            val tView = taskbarView
            val tParams = taskbarParams
            if (tView != null && tParams != null) {
                applyTaskbarBounds(wm, tView, tParams, insets)
            }
            if (!isHiddenForWizard && lastPopupSnapshot.anyVisible) {
                updatePopupWindowState(lastPopupSnapshot)
            }
        }
    }

    private fun scheduleTaskbarHitRefresh(view: ComposeView) {
        pendingTaskbarRefresh?.let {
            view.removeCallbacks(it)
            mainHandler.removeCallbacks(it)
        }
        val refresh = Runnable {
            if (taskbarView === view && view.visibility == View.VISIBLE) {
                view.requestLayout()
                taskbarHitEpoch.intValue++
            }
        }
        pendingTaskbarRefresh = refresh
        view.post(refresh)
        mainHandler.postDelayed(refresh, 48L)
    }

    private fun schedulePopupHitRefresh(view: ComposeView) {
        pendingPopupRefresh?.let {
            view.removeCallbacks(it)
            mainHandler.removeCallbacks(it)
        }
        val refresh = Runnable {
            if (popupView === view && view.visibility == View.VISIBLE) {
                view.requestLayout()
                popupHitEpoch.intValue++
            }
        }
        pendingPopupRefresh = refresh
        view.post(refresh)
        mainHandler.postDelayed(refresh, 48L)
    }

    private fun applyTaskbarBounds(
        wm: WindowManager,
        tView: ComposeView,
        tParams: WindowManager.LayoutParams,
        insets: SystemSafeInsets
    ) {
        val rawDensity = context.resources.displayMetrics.density
        val safeW = (lastDisplayWidth - insets.left - insets.right).coerceAtLeast(240)
        val isWin11 = themeMode == DesktopThemeMode.WINDOWS_11
        val pillWidth = if (isWin11) {
            safeW
        } else {
            (safeW * TASKBAR_WIDTH_FRACTION).roundToInt()
                .coerceIn(minOf(240, safeW), safeW)
        }
        val barHeightDp = if (isWin11) WIN11_TASKBAR_HEIGHT_DP else TASKBAR_HEIGHT_DP
        val bottomMarginDp = if (isWin11) WIN11_TASKBAR_BOTTOM_MARGIN_DP else TASKBAR_BOTTOM_MARGIN_DP
        tParams.gravity = Gravity.BOTTOM or Gravity.LEFT
        tParams.width = pillWidth
        tParams.height = (barHeightDp * rawDensity * uiScale).roundToInt()
        tParams.x = if (isWin11) insets.left else insets.left + (safeW - pillWidth) / 2
        tParams.y = insets.bottom + (bottomMarginDp * rawDensity * uiScale).roundToInt()
        runCatching { wm.updateViewLayout(tView, tParams) }
        scheduleTaskbarHitRefresh(tView)
    }

    fun updateUiScale(scale: Float) {
        val clamped = scale.coerceIn(
            SettingsStore.MIN_UI_SCALE_PERCENT / 100f,
            MAX_EFFECTIVE_UI_SCALE
        )
        runOnMain {
            if (uiScale == clamped) return@runOnMain
            uiScale = clamped
            val wm = windowManager ?: return@runOnMain
            val insets = DisplayInsetsReader.read(context, wm)
            lastInsets = insets

            val tView = taskbarView
            val tParams = taskbarParams
            if (tView != null && tParams != null) {
                applyTaskbarBounds(wm, tView, tParams, insets)
            }

            if (!isHiddenForWizard && lastPopupSnapshot.anyVisible) {
                updatePopupWindowState(lastPopupSnapshot)
            }
        }
    }

    fun attach(windowManager: WindowManager) {
        runOnMain {
            if (this.windowManager === windowManager && taskbarView != null) {
                return@runOnMain
            }
            detachInternal()
            this.windowManager = windowManager

            val (initW, initH) = container.currentDisplaySize.value
            lastDisplayWidth = initW.coerceAtLeast(320)
            lastDisplayHeight = initH.coerceAtLeast(320)
            lastInsets = DisplayInsetsReader.read(context, windowManager)
            themeMode = container.settingsStore.settingsFlow.value.desktopThemeMode
            uiScale = container.effectiveOverlayUiScale.value.coerceIn(
                SettingsStore.MIN_UI_SCALE_PERCENT / 100f,
                MAX_EFFECTIVE_UI_SCALE
            )

            val overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

            // 1) Main 95% compact floating taskbar pill window (added FIRST so popups sit ABOVE it)
            val owner = OverlayLifecycleOwner()
            val view = ComposeView(context).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                visibility = if (isHiddenForWizard) View.GONE else View.VISIBLE
                setContent {
                    val effectiveUiScale by container.effectiveOverlayUiScale.collectAsState()
                    CompositionLocalProvider(LocalHitRefreshEpoch provides taskbarHitEpoch.intValue) {
                        DroidDesktopTheme(uiScale = effectiveUiScale) {
                            TaskbarPillContent(container = container)
                        }
                    }
                }
            }
            owner.attachTo(view)
            val params = createTaskbarLayoutParams(
                windowType = overlayType,
                displayWidth = lastDisplayWidth,
                insets = lastInsets
            )
            if (isHiddenForWizard) {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            val taskbarAdded = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)
            if (!taskbarAdded) {
                owner.destroy()
                this.windowManager = null
                _isAttachedFlow.value = false
                return@runOnMain
            }
            taskbarOwner = owner
            taskbarView = view
            taskbarParams = params
            if (isHiddenForWizard) {
                owner.onPause()
            } else {
                scheduleTaskbarHitRefresh(view)
            }

            // 2) Card-sized popup host window (added SECOND so context menus/popups ALWAYS render above taskbar)
            val pOwner = OverlayLifecycleOwner()
            val pView = ComposeView(context).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                visibility = View.GONE
                setOnTouchListener { _, ev ->
                    if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                        if (!container.isTrackpadCapturing()) {
                            container.dismissAllPopups()
                        }
                        true
                    } else {
                        false
                    }
                }
                setContent {
                    val effectiveUiScale by container.effectiveOverlayUiScale.collectAsState()
                    CompositionLocalProvider(LocalHitRefreshEpoch provides popupHitEpoch.intValue) {
                        DroidDesktopTheme(uiScale = effectiveUiScale) {
                            TaskbarPopupHostContent(container = container)
                        }
                    }
                }
            }
            pOwner.attachTo(pView)
            val pParams = createPopupLayoutParams(overlayType)
            val popupAdded = runCatching {
                windowManager.addView(pView, pParams)
                true
            }.getOrDefault(false)
            if (popupAdded) {
                popupOwner = pOwner
                popupView = pView
                popupParams = pParams
            } else {
                pOwner.destroy()
            }

            _isAttachedFlow.value = true
            observePopupVisibility()
            container.bringCursorToFront()
        }
    }

    fun setHidden(hidden: Boolean) {
        runOnMain {
            if (isHiddenForWizard == hidden) return@runOnMain
            isHiddenForWizard = hidden
            val wm = windowManager ?: return@runOnMain
            val tView = taskbarView
            val tParams = taskbarParams
            val tOwner = taskbarOwner

            if (hidden) {
                if (tView != null && tParams != null) {
                    tParams.flags = tParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    tView.visibility = View.GONE
                    tOwner?.onPause()
                    runCatching { wm.updateViewLayout(tView, tParams) }
                }
                updatePopupWindowState(PopupUiSnapshot())
                container.hitTestRegistry.unregisterByPrefix("taskbar:")
                container.hitTestRegistry.unregisterByPrefix("popup:")
                container.hitTestRegistry.unregisterByPrefix("context:")
            } else {
                if (tView != null && tParams != null) {
                    val insets = DisplayInsetsReader.read(context, wm)
                    lastInsets = insets
                    tParams.flags = tParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    tView.visibility = View.VISIBLE
                    tOwner?.onResume()
                    applyTaskbarBounds(wm, tView, tParams, insets)
                }
                updatePopupWindowState(lastPopupSnapshot)
                container.bringCursorToFront()
            }
        }
    }

    fun updateDisplaySize(widthPx: Int, heightPx: Int, insets: SystemSafeInsets? = null) {
        runOnMain {
            lastDisplayWidth = widthPx.coerceAtLeast(320)
            lastDisplayHeight = heightPx.coerceAtLeast(320)
            val wm = windowManager ?: return@runOnMain
            val effectiveInsets = insets ?: DisplayInsetsReader.read(context, wm)
            lastInsets = effectiveInsets

            val tView = taskbarView
            val tParams = taskbarParams
            if (tView != null && tParams != null) {
                applyTaskbarBounds(wm, tView, tParams, effectiveInsets)
            }

            if (!isHiddenForWizard && lastPopupSnapshot.anyVisible) {
                updatePopupWindowState(lastPopupSnapshot)
            }
        }
    }

    fun detach() {
        runOnMain { detachInternal() }
    }

    private fun detachInternal() {
        popupObserverJob?.cancel()
        popupObserverJob = null

        val wm = windowManager
        popupView?.let { v ->
            if (wm != null) runCatching { wm.removeViewImmediate(v) }
        }
        popupOwner?.destroy()
        popupView = null
        popupOwner = null
        popupParams = null

        taskbarView?.let { v ->
            if (wm != null) runCatching { wm.removeViewImmediate(v) }
        }
        taskbarOwner?.destroy()
        taskbarView = null
        taskbarOwner = null
        taskbarParams = null

        windowManager = null
        _isAttachedFlow.value = false
        container.hitTestRegistry.unregisterByPrefix("taskbar:")
        container.hitTestRegistry.unregisterByPrefix("popup:")
        container.hitTestRegistry.unregisterByPrefix("context:")
    }

    private fun observePopupVisibility() {
        popupObserverJob?.cancel()
        popupObserverJob = container.appScope.launch {
            combine(
                container.isStartMenuOpen,
                container.isControlPanelOpen,
                container.contextMenuState
            ) { startOpen, controlOpen, ctx ->
                PopupUiSnapshot(startOpen = startOpen, controlOpen = controlOpen, contextMenu = ctx)
            }.collect { snapshot ->
                lastPopupSnapshot = snapshot
                if (isHiddenForWizard) {
                    updatePopupWindowState(PopupUiSnapshot())
                } else {
                    updatePopupWindowState(snapshot)
                }
            }
        }
    }

    private fun updatePopupWindowState(snapshot: PopupUiSnapshot) {
        val wm = windowManager ?: return
        val pView = popupView ?: return
        val pParams = popupParams ?: return
        val pOwner = popupOwner ?: return

        if (snapshot.anyVisible) {
            val rawDensity = context.resources.displayMetrics.density
            val insets = DisplayInsetsReader.read(context, wm)
            lastInsets = insets
            val safeW = (lastDisplayWidth - insets.left - insets.right).coerceAtLeast(1)
            val isWin11 = themeMode == DesktopThemeMode.WINDOWS_11
            val sideInsetPx = if (isWin11) {
                (8f * rawDensity * uiScale).roundToInt()
            } else {
                (safeW * 0.025f).roundToInt()
                    .coerceAtLeast((8f * rawDensity * uiScale).roundToInt())
            }
            val barTotalDp = if (isWin11) {
                WIN11_TASKBAR_HEIGHT_DP + WIN11_TASKBAR_BOTTOM_MARGIN_DP + 8f
            } else {
                TASKBAR_HEIGHT_DP + TASKBAR_BOTTOM_MARGIN_DP + 6f
            }
            val popupBottomOffsetPx = insets.bottom + (barTotalDp * rawDensity * uiScale).roundToInt()

            val focusableForSearch: Boolean
            when {
                snapshot.contextMenu != null -> {
                    val bounds = computeContextMenuBounds(
                        request = snapshot.contextMenu,
                        screenWidthPx = lastDisplayWidth,
                        screenHeightPx = lastDisplayHeight,
                        density = rawDensity,
                        bottomReservedPx = taskbarReservedBottomPx,
                        uiScale = uiScale,
                        leftInsetPx = insets.left,
                        rightInsetPx = insets.right,
                        topInsetPx = insets.top
                    )
                    if (snapshot.contextMenu.anchorAbove) {
                        pParams.gravity = Gravity.BOTTOM or Gravity.LEFT
                        pParams.width = bounds.width
                        pParams.height = WindowManager.LayoutParams.WRAP_CONTENT
                        pParams.x = bounds.left
                        pParams.y = popupBottomOffsetPx
                    } else {
                        pParams.gravity = Gravity.TOP or Gravity.LEFT
                        pParams.width = bounds.width
                        pParams.height = WindowManager.LayoutParams.WRAP_CONTENT
                        pParams.x = bounds.left
                        pParams.y = bounds.top
                    }
                    focusableForSearch = false
                }
                snapshot.startOpen -> {
                    if (isWin11) {
                        pParams.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        pParams.x = (insets.left - insets.right) / 2
                    } else {
                        pParams.gravity = Gravity.BOTTOM or Gravity.LEFT
                        pParams.x = insets.left + sideInsetPx
                    }
                    pParams.width = WindowManager.LayoutParams.WRAP_CONTENT
                    pParams.height = WindowManager.LayoutParams.WRAP_CONTENT
                    pParams.y = popupBottomOffsetPx
                    focusableForSearch = true
                }
                else -> {
                    pParams.gravity = Gravity.BOTTOM or Gravity.RIGHT
                    pParams.width = WindowManager.LayoutParams.WRAP_CONTENT
                    pParams.height = WindowManager.LayoutParams.WRAP_CONTENT
                    pParams.x = insets.right + sideInsetPx
                    pParams.y = popupBottomOffsetPx
                    focusableForSearch = false
                }
            }

            pParams.flags = pParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            pParams.flags = if (focusableForSearch) {
                pParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            } else {
                pParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            runCatching { wm.updateViewLayout(pView, pParams) }
            pView.visibility = View.VISIBLE
            pOwner.onResume()
            schedulePopupHitRefresh(pView)
        } else {
            pParams.width = WindowManager.LayoutParams.WRAP_CONTENT
            pParams.height = WindowManager.LayoutParams.WRAP_CONTENT
            pParams.flags = pParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            pView.visibility = View.GONE
            pOwner.onPause()
            container.hitTestRegistry.unregisterByPrefix("popup:")
            container.hitTestRegistry.unregisterByPrefix("context:")
            runCatching { wm.updateViewLayout(pView, pParams) }
        }
    }

    private fun createTaskbarLayoutParams(
        windowType: Int,
        displayWidth: Int,
        insets: SystemSafeInsets
    ): WindowManager.LayoutParams {
        val rawDensity = context.resources.displayMetrics.density
        val safeW = (displayWidth - insets.left - insets.right).coerceAtLeast(240)
        val isWin11 = themeMode == DesktopThemeMode.WINDOWS_11
        val pillWidth = if (isWin11) {
            safeW
        } else {
            (safeW * TASKBAR_WIDTH_FRACTION).roundToInt()
                .coerceIn(minOf(240, safeW), safeW)
        }
        val barHeightDp = if (isWin11) WIN11_TASKBAR_HEIGHT_DP else TASKBAR_HEIGHT_DP
        val bottomMarginDp = if (isWin11) WIN11_TASKBAR_BOTTOM_MARGIN_DP else TASKBAR_BOTTOM_MARGIN_DP
        val pillHeight = (barHeightDp * rawDensity * uiScale).roundToInt()
        val bottomOffset = insets.bottom + (bottomMarginDp * rawDensity * uiScale).roundToInt()
        val params = WindowManager.LayoutParams(
            pillWidth,
            pillHeight,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.LEFT
            x = if (isWin11) insets.left else insets.left + (safeW - pillWidth) / 2
            y = bottomOffset
            fitInsetsTypes = 0
            fitInsetsSides = 0
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = "DroidDesktopTaskbar"
        }
        return params
    }

    private fun createPopupLayoutParams(windowType: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.LEFT
            fitInsetsTypes = 0
            fitInsetsSides = 0
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = "DroidDesktopPopups"
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        const val TASKBAR_HEIGHT_DP = 40f
        const val TASKBAR_BOTTOM_MARGIN_DP = 4f
        const val TASKBAR_EXTRA_CLEARANCE_DP = 4f
        const val TASKBAR_CORNER_RADIUS_DP = 18f
        const val TASKBAR_WIDTH_FRACTION = 0.95f
        const val WIN11_TASKBAR_HEIGHT_DP = 44f
        const val WIN11_TASKBAR_BOTTOM_MARGIN_DP = 0f
        const val WIN11_TASKBAR_EXTRA_CLEARANCE_DP = 2f
        const val MAX_EFFECTIVE_UI_SCALE = 3.20f

        fun readSystemNavBarBottomPx(context: Context, windowManager: WindowManager? = null): Int =
            DisplayInsetsReader.readSystemNavBarBottomPx(context, windowManager)

        fun taskbarReservedBottomPx(
            density: Float,
            navBarBottomPx: Int = 0,
            uiScale: Float = 1f,
            themeMode: DesktopThemeMode = DesktopThemeMode.LIQUID_GLASS
        ): Int {
            val totalDp = if (themeMode == DesktopThemeMode.WINDOWS_11) {
                WIN11_TASKBAR_HEIGHT_DP + WIN11_TASKBAR_BOTTOM_MARGIN_DP + WIN11_TASKBAR_EXTRA_CLEARANCE_DP
            } else {
                TASKBAR_HEIGHT_DP + TASKBAR_BOTTOM_MARGIN_DP + TASKBAR_EXTRA_CLEARANCE_DP
            }
            return navBarBottomPx.coerceAtLeast(0) +
                (totalDp * density * uiScale.coerceIn(0.50f, MAX_EFFECTIVE_UI_SCALE)).roundToInt()
        }
    }
}

@Composable
private fun TaskbarPopupHostContent(container: AppContainer) {
    val startOpen by container.isStartMenuOpen.collectAsState()
    val controlOpen by container.isControlPanelOpen.collectAsState()
    val contextMenu by container.contextMenuState.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()
    val safeInsets by container.safeInsets.collectAsState()
    val effectiveUiScale by container.effectiveOverlayUiScale.collectAsState()
    val context = LocalContext.current

    val rawDensity = context.resources.displayMetrics.density
    val safeW = (displaySize.first - safeInsets.left - safeInsets.right).coerceAtLeast(1)
    val sideInsetPx = (safeW * 0.025f).roundToInt()
        .coerceAtLeast((8f * rawDensity * effectiveUiScale).roundToInt())
    val maxPopupWidthPx = (safeW - sideInsetPx * 2).coerceAtLeast(1)
    val maxPopupWidthDp = (maxPopupWidthPx / rawDensity).dp

    when {
        contextMenu != null -> {
            val req = contextMenu ?: return
            DesktopContextMenu(
                request = req,
                screenWidthPx = displaySize.first,
                screenHeightPx = displaySize.second,
                shaderEngine = container.shaderEngine,
                onDismiss = { container.dismissContextMenu() },
                useOwnOffset = false,
                container = container,
                bottomReservedPx = container.taskbarOverlay.taskbarReservedBottomPx,
                uiScale = effectiveUiScale,
                leftInsetPx = safeInsets.left,
                rightInsetPx = safeInsets.right,
                topInsetPx = safeInsets.top
            )
        }
        startOpen -> {
            StartMenuOverlay(
                container = container,
                modifier = Modifier.widthIn(max = maxPopupWidthDp)
            )
        }
        controlOpen -> {
            ControlPanelOverlay(
                container = container,
                onPickGalleryWallpaper = {
                    container.dismissAllPopups()
                    val intent = Intent(context, DesktopActivity::class.java).apply {
                        action = DesktopActivity.ACTION_PICK_WALLPAPER
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.widthIn(max = maxPopupWidthDp)
            )
        }
    }
}

private data class TaskbarAppEntry(
    val packageName: String,
    val className: String,
    val label: String,
    val isPinned: Boolean,
    val window: ManagedWindow?
)

/**
 * Reusable compact 95%-width floating Liquid Glass Taskbar pill UI.
 * Used both inside [FloatingTaskbarOverlay]'s system window and as an embedded fallback
 * inside [DesktopCanvas] when overlay permission has not yet been granted.
 */
@Composable
fun TaskbarPillContent(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val effectiveUiScale by container.effectiveOverlayUiScale.collectAsState()
    val apps by container.installedAppsRepository.apps.collectAsState()
    val allWindows by container.tilingCoordinator.allWindows.collectAsState()
    val focusedWindowId by container.tilingCoordinator.focusedWindowId.collectAsState()
    val layoutMode by container.tilingCoordinator.layoutMode.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val otgConnected by container.otgDeviceMonitor.isHardwareMouseConnected.collectAsState()
    val availRamMb by container.memoryGuard.availableRamMb.collectAsState()
    val underPressure by container.memoryGuard.isUnderMemoryPressure.collectAsState()
    val startOpen by container.isStartMenuOpen.collectAsState()
    val controlOpen by container.isControlPanelOpen.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()

    val isWin11 = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11
    val widthDp = displaySize.first / (context.resources.displayMetrics.density * effectiveUiScale)
    val isCompact = widthDp < 520f
    val isWide = widthDp >= 700f
    val appRowScrollState = rememberScrollState()
    val hitEpoch = LocalHitRefreshEpoch.current

    var clockText by remember { mutableStateOf(formatTime()) }
    var dateText by remember { mutableStateOf(formatDate(isWin11 && !isCompact)) }
    var batteryPct by remember { mutableIntStateOf(readBatteryPct(context)) }
    var wifiOn by remember { mutableStateOf(readWifiConnected(context)) }

    LaunchedEffect(isWin11, isCompact) {
        while (true) {
            clockText = formatTime()
            dateText = formatDate(isWin11 && !isCompact)
            batteryPct = readBatteryPct(context)
            wifiOn = readWifiConnected(context)
            container.memoryGuard.refresh()
            delay(15_000L)
        }
    }

    val taskbarEntries = remember(settings.pinnedPackages, apps, allWindows) {
        val byPkg = apps.associateBy { it.packageName }
        val windowsByPkg = allWindows.associateBy { it.packageName }
        val orderedPkgs = LinkedHashSet<String>()
        settings.pinnedPackages.forEach { orderedPkgs.add(it) }
        allWindows.forEach { orderedPkgs.add(it.packageName) }

        orderedPkgs.map { pkg ->
            val app = byPkg[pkg]
            val win = windowsByPkg[pkg]
            TaskbarAppEntry(
                packageName = pkg,
                className = app?.className ?: win?.className.orEmpty(),
                label = app?.label ?: win?.label ?: pkg.substringAfterLast('.').ifBlank { pkg },
                isPinned = settings.pinnedPackages.contains(pkg),
                window = win
            )
        }
    }

    val daemonStatusColor = when {
        daemonState == DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
        devStatus.isFreeformReady -> if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }

    val currentToggleStart by rememberUpdatedState { container.toggleStartMenu() }
    val currentOpenSearch by rememberUpdatedState {
        if (!container.isStartMenuOpen.value) {
            container.toggleStartMenu()
        } else {
            container.toggleStartMenu()
        }
    }
    val currentOpenSettings by rememberUpdatedState { container.openSystemSettings("system") }
    val currentCycleLayout by rememberUpdatedState {
        val next = layoutMode.next()
        container.settingsStore.setLayoutMode(next)
        container.tilingCoordinator.setLayoutMode(next)
    }
    val currentToggleTrackpad by rememberUpdatedState { container.toggleTrackpadMode() }
    val currentToggleControl by rememberUpdatedState { container.toggleControlPanel() }
    val currentRequestExit by rememberUpdatedState { container.requestExitLauncher() }
    val currentShowDesktop by rememberUpdatedState { container.tilingCoordinator.showDesktop() }

    var barCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var widgetsCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var searchCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var mouseToggleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var trayCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var controlCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var clockCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var exitCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var showDesktopCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerRect(
        coords: LayoutCoordinates,
        id: String,
        zLayer: Int,
        hoverContext: HoverContext,
        onClick: (() -> Unit)? = null
    ) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = id,
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = zLayer,
                hoverContext = hoverContext,
                onClick = onClick
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, barCoords) {
        barCoords?.let { registerRect(it, "taskbar:bar", AppContainer.Z_TASKBAR - 1, HoverContext.DEFAULT) }
    }
    LaunchedEffect(hitEpoch, isWin11, widgetsCoords) {
        widgetsCoords?.let {
            registerRect(it, "taskbar:widgets", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentOpenSettings()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, searchCoords) {
        searchCoords?.let {
            registerRect(it, "taskbar:search", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentOpenSearch()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, mouseToggleCoords) {
        mouseToggleCoords?.let {
            registerRect(it, "taskbar:mouse_toggle", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentToggleTrackpad()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, trayCoords) {
        trayCoords?.let {
            registerRect(it, "taskbar:tray", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentToggleControl()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, controlCoords) {
        controlCoords?.let {
            registerRect(it, "taskbar:control", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentToggleControl()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, clockCoords) {
        clockCoords?.let {
            registerRect(it, "taskbar:clock", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentToggleControl()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, exitCoords) {
        exitCoords?.let {
            registerRect(it, "taskbar:exit", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentRequestExit()
            }
        }
    }
    LaunchedEffect(hitEpoch, isWin11, showDesktopCoords) {
        showDesktopCoords?.let {
            registerRect(it, "taskbar:show_desktop", AppContainer.Z_TASKBAR + 1, HoverContext.CLICKABLE) {
                currentShowDesktop()
            }
        }
    }

    DisposableEffect(container, isWin11) {
        onDispose {
            container.hitTestRegistry.unregisterByPrefix("taskbar:")
        }
    }

    if (isWin11) {
        // =========================================================================
        // TEMA 1: WINDOWS 11 DARK ACRYLIC TASKBAR (Full-width, centered Start/Apps)
        // =========================================================================
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(FloatingTaskbarOverlay.WIN11_TASKBAR_HEIGHT_DP.dp)
                .background(Win11Palette.TaskbarBg)
                .onGloballyPositioned { coords ->
                    barCoords = coords
                    registerRect(coords, "taskbar:bar", AppContainer.Z_TASKBAR - 1, HoverContext.DEFAULT)
                }
        ) {
            // Subtle 1dp Windows 11 top acrylic highlight hairline
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .align(Alignment.TopCenter)
                    .background(Win11Palette.TaskbarBorderTop)
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Far-left Win11 Widgets-style system pill (on non-compact screens)
                if (!isCompact) {
                    Row(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .onGloballyPositioned { coords ->
                                widgetsCoords = coords
                                registerRect(
                                    coords,
                                    "taskbar:widgets",
                                    AppContainer.Z_TASKBAR + 1,
                                    HoverContext.CLICKABLE
                                ) { currentOpenSettings() }
                            }
                            .clickable { currentOpenSettings() }
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(daemonStatusColor)
                        )
                        if (otgConnected) {
                            Icon(
                                imageVector = Icons.Rounded.Usb,
                                contentDescription = "Mouse OTG aktif",
                                tint = GlassPalette.PrismEmerald,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        Text(
                            text = "${availRamMb}M",
                            color = if (underPressure) GlassPalette.PrismAmber else Win11Palette.TextSecondary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }

                // Centered Windows 11 Dock: Start (DroidDesktop Win11 Logo) + Search + Layout + Apps
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    val viewportW = maxWidth
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .horizontalScroll(appRowScrollState)
                            .widthIn(min = viewportW),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                    ) {
                        StartEmblemButton(
                            active = startOpen,
                            isWin11 = true,
                            container = container,
                            onClick = { currentToggleStart() }
                        )

                        // Win11 Search button / compact pill
                        Row(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(if (isWide) 16.dp else 4.dp))
                                .background(
                                    if (isWide) Color.White.copy(alpha = 0.09f)
                                    else Color.Transparent
                                )
                                .border(
                                    width = if (isWide) 0.6.dp else 0.dp,
                                    color = if (isWide) Win11Palette.CardBorder else Color.Transparent,
                                    shape = RoundedCornerShape(if (isWide) 16.dp else 4.dp)
                                )
                                .onGloballyPositioned { coords ->
                                    searchCoords = coords
                                    registerRect(
                                        coords,
                                        "taskbar:search",
                                        AppContainer.Z_TASKBAR + 1,
                                        HoverContext.CLICKABLE
                                    ) { currentOpenSearch() }
                                }
                                .clickable { currentOpenSearch() }
                                .padding(horizontal = if (isWide) 10.dp else 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "Cari",
                                tint = Win11Palette.TextPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            if (isWide) {
                                Text(
                                    text = "Cari",
                                    color = Win11Palette.TextSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1
                                )
                            }
                        }

                        // Task View / Snap Layout Switcher
                        LayoutSwitcherChip(
                            mode = layoutMode,
                            compact = isCompact,
                            isWin11 = true,
                            container = container,
                            onClick = { currentCycleLayout() }
                        )

                        // Pinned & Running Windows 11 App Icons
                        taskbarEntries.forEach { entry ->
                            key(entry.packageName) {
                                val isFocused = entry.window != null &&
                                    !entry.window.isMinimized &&
                                    entry.window.id == focusedWindowId
                                TaskbarAppIcon(
                                    entry = entry,
                                    isFocused = isFocused,
                                    isWin11 = true,
                                    container = container,
                                    scrollValue = appRowScrollState.value
                                )
                            }
                        }
                    }
                }

                // Far-right Windows 11 System Tray
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    // Mouse Pad / Direct Touch toggle
                    val mousePadOn = settings.trackpadEnabled
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (mousePadOn) Win11Palette.AccentBlue.copy(alpha = 0.22f)
                                else Color.Transparent
                            )
                            .border(
                                width = if (mousePadOn) 0.75.dp else 0.dp,
                                color = if (mousePadOn) Win11Palette.AccentBlue.copy(alpha = 0.75f)
                                else Color.Transparent,
                                shape = RoundedCornerShape(4.dp)
                            )
                            .onGloballyPositioned { coords ->
                                mouseToggleCoords = coords
                                registerRect(
                                    coords,
                                    "taskbar:mouse_toggle",
                                    AppContainer.Z_TASKBAR + 1,
                                    HoverContext.CLICKABLE
                                ) { currentToggleTrackpad() }
                            }
                            .clickable { currentToggleTrackpad() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (mousePadOn) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                            contentDescription = if (mousePadOn) "Mouse Pad" else "Sentuh",
                            tint = if (mousePadOn) Win11Palette.AccentBlue else Win11Palette.TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    // Unified Windows 11 Quick Settings cluster (Wi-Fi + Volume + Battery)
                    Row(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (controlOpen) Win11Palette.HoverTile
                                else Color.Transparent
                            )
                            .onGloballyPositioned { coords ->
                                trayCoords = coords
                                registerRect(
                                    coords,
                                    "taskbar:tray",
                                    AppContainer.Z_TASKBAR + 1,
                                    HoverContext.CLICKABLE
                                ) { currentToggleControl() }
                            }
                            .clickable { currentToggleControl() }
                            .padding(horizontal = if (isCompact) 4.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 4.dp else 6.dp)
                    ) {
                        if (isCompact) {
                            Box(
                                modifier = Modifier
                                    .size(5.5.dp)
                                    .clip(CircleShape)
                                    .background(daemonStatusColor)
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = "Wi-Fi",
                            tint = if (wifiOn) Win11Palette.TextPrimary else Win11Palette.TextMuted,
                            modifier = Modifier.size(13.dp)
                        )
                        if (!isCompact) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Volume",
                                tint = Win11Palette.TextPrimary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BatteryFull,
                                contentDescription = "Baterai",
                                tint = if (batteryPct <= 20) Win11Palette.CloseRed else Win11Palette.TextPrimary,
                                modifier = Modifier.size(13.dp)
                            )
                            if (!isCompact) {
                                Text(
                                    text = "$batteryPct%",
                                    color = Win11Palette.TextSecondary,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // Windows 11 2-line stacked Clock & Date
                    Column(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (controlOpen) Win11Palette.HoverTile else Color.Transparent)
                            .onGloballyPositioned { coords ->
                                clockCoords = coords
                                registerRect(
                                    coords,
                                    "taskbar:clock",
                                    AppContainer.Z_TASKBAR + 1,
                                    HoverContext.CLICKABLE
                                ) { currentToggleControl() }
                            }
                            .clickable { currentToggleControl() }
                            .padding(horizontal = 5.dp),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = clockText,
                            color = Win11Palette.TextPrimary,
                            fontSize = 9.5.sp,
                            lineHeight = 11.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1
                        )
                        Text(
                            text = dateText,
                            color = Win11Palette.TextSecondary,
                            fontSize = 8.sp,
                            lineHeight = 9.5.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1
                        )
                    }

                    // Dedicated 1-tap Clean Exit Launcher button
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Win11Palette.CloseRed.copy(alpha = 0.16f))
                            .border(0.6.dp, Win11Palette.CloseRed.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                            .onGloballyPositioned { coords ->
                                exitCoords = coords
                                registerRect(
                                    coords,
                                    "taskbar:exit",
                                    AppContainer.Z_TASKBAR + 1,
                                    HoverContext.CLICKABLE
                                ) { currentRequestExit() }
                            }
                            .clickable { currentRequestExit() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = "Keluar Launcher",
                            tint = Color(0xFFFF8A96),
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    // Windows 11 far-right Show Desktop sliver
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(22.dp)
                            .background(Win11Palette.TaskbarBorderTop)
                            .onGloballyPositioned { coords ->
                                showDesktopCoords = coords
                                registerRect(
                                    coords,
                                    "taskbar:show_desktop",
                                    AppContainer.Z_TASKBAR + 1,
                                    HoverContext.CLICKABLE
                                ) { currentShowDesktop() }
                            }
                            .clickable { currentShowDesktop() }
                    )
                }
            }
        }
        return
    }

    // =========================================================================
    // TEMA 2: LIQUID GLASS FLOATING TASKBAR PILL
    // =========================================================================
    val cornerRadius = FloatingTaskbarOverlay.TASKBAR_CORNER_RADIUS_DP.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(FloatingTaskbarOverlay.TASKBAR_HEIGHT_DP.dp)
            .liquidGlass(
                shaderEngine = container.shaderEngine,
                cornerRadius = cornerRadius,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 0.85.dp,
                elevationShadow = true
            )
            .clip(RoundedCornerShape(cornerRadius))
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.46f))
            .onGloballyPositioned { coords ->
                barCoords = coords
                registerRect(coords, "taskbar:bar", AppContainer.Z_TASKBAR - 1, HoverContext.DEFAULT)
            }
            .padding(horizontal = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // --- LEFT: Start Button (Official DroidDesktop Glass Logo) ---
            StartEmblemButton(
                active = startOpen,
                isWin11 = false,
                container = container,
                onClick = { currentToggleStart() }
            )

            // --- Layout Switcher Chip ---
            LayoutSwitcherChip(
                mode = layoutMode,
                compact = isCompact,
                isWin11 = false,
                container = container,
                onClick = { currentCycleLayout() }
            )

            // --- Pinned & Running App Icons (Left-aligned, scrollable) ---
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(appRowScrollState),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                taskbarEntries.forEach { entry ->
                    key(entry.packageName) {
                        val isFocused = entry.window != null &&
                            !entry.window.isMinimized &&
                            entry.window.id == focusedWindowId
                        TaskbarAppIcon(
                            entry = entry,
                            isFocused = isFocused,
                            isWin11 = false,
                            container = container,
                            scrollValue = appRowScrollState.value
                        )
                    }
                }
            }

            // --- RIGHT: Compact System Tray ---
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 3.dp else 4.dp)
            ) {
                // Dedicated 1-tap Mouse Pad / Direct Touch toggle pill
                val mousePadOn = settings.trackpadEnabled
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (mousePadOn) GlassPalette.PrismCyan.copy(alpha = 0.28f)
                            else Color.White.copy(alpha = 0.06f)
                        )
                        .border(
                            width = if (mousePadOn) 0.85.dp else 0.5.dp,
                            color = if (mousePadOn) GlassPalette.PrismCyan.copy(alpha = 0.88f)
                            else GlassPalette.GlassBorderSubtle,
                            shape = RoundedCornerShape(9.dp)
                        )
                        .onGloballyPositioned { coords ->
                            mouseToggleCoords = coords
                            registerRect(
                                coords,
                                "taskbar:mouse_toggle",
                                AppContainer.Z_TASKBAR + 1,
                                HoverContext.CLICKABLE
                            ) { currentToggleTrackpad() }
                        }
                        .clickable { currentToggleTrackpad() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (mousePadOn) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                        contentDescription = if (mousePadOn) "Mouse Pad" else "Sentuh Langsung",
                        tint = if (mousePadOn) GlassPalette.PrismCyan else GlassPalette.TextSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(0.5.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(10.dp))
                        .onGloballyPositioned { coords ->
                            trayCoords = coords
                            registerRect(
                                coords,
                                "taskbar:tray",
                                AppContainer.Z_TASKBAR + 1,
                                HoverContext.CLICKABLE
                            ) { currentToggleControl() }
                        }
                        .clickable { currentToggleControl() }
                        .padding(horizontal = if (isCompact) 4.dp else 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isCompact) 3.dp else 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(daemonStatusColor)
                    )
                    if (otgConnected) {
                        Icon(
                            imageVector = Icons.Rounded.Usb,
                            contentDescription = "Mouse OTG aktif",
                            tint = GlassPalette.PrismEmerald,
                            modifier = Modifier.size(11.dp)
                        )
                    }
                    if (!isCompact) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = "Wi-Fi",
                            tint = if (wifiOn) GlassPalette.TextPrimary else GlassPalette.TextMuted,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                    ) {
                        if (!isCompact) {
                            Icon(
                                imageVector = Icons.Rounded.BatteryFull,
                                contentDescription = "Baterai",
                                tint = if (batteryPct <= 20) GlassPalette.PrismRose else GlassPalette.PrismEmerald,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                        Text(
                            text = "$batteryPct%",
                            color = GlassPalette.TextSecondary,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                    if (!isCompact) {
                        Text(
                            text = "${availRamMb}M",
                            color = if (underPressure) GlassPalette.PrismAmber else GlassPalette.TextMuted,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                // Control Panel button
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (controlOpen) GlassPalette.PrismCyan.copy(alpha = 0.25f)
                            else Color.White.copy(alpha = 0.08f)
                        )
                        .border(
                            0.65.dp,
                            if (controlOpen) GlassPalette.PrismCyan.copy(alpha = 0.72f)
                            else GlassPalette.GlassBorderSubtle,
                            RoundedCornerShape(9.dp)
                        )
                        .onGloballyPositioned { coords ->
                            controlCoords = coords
                            registerRect(
                                coords,
                                "taskbar:control",
                                AppContainer.Z_TASKBAR + 1,
                                HoverContext.CLICKABLE
                            ) { currentToggleControl() }
                        }
                        .clickable { currentToggleControl() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Control Panel",
                        tint = if (controlOpen) GlassPalette.PrismCyan else GlassPalette.TextPrimary,
                        modifier = Modifier.size(13.dp)
                    )
                }

                // Dedicated 1-tap Clean Exit Launcher button
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(GlassPalette.PrismRose.copy(alpha = 0.16f))
                        .border(0.65.dp, GlassPalette.PrismRose.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                        .onGloballyPositioned { coords ->
                            exitCoords = coords
                            registerRect(
                                coords,
                                "taskbar:exit",
                                AppContainer.Z_TASKBAR + 1,
                                HoverContext.CLICKABLE
                            ) { currentRequestExit() }
                        }
                        .clickable { currentRequestExit() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Keluar Launcher",
                        tint = GlassPalette.PrismRose,
                        modifier = Modifier.size(13.dp)
                    )
                }

                // Compact Clock & Date
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .onGloballyPositioned { coords ->
                            clockCoords = coords
                            registerRect(
                                coords,
                                "taskbar:clock",
                                AppContainer.Z_TASKBAR + 1,
                                HoverContext.CLICKABLE
                            ) { currentToggleControl() }
                        }
                        .clickable { currentToggleControl() }
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy((-1).dp)
                ) {
                    Text(
                        text = clockText,
                        color = GlassPalette.TextPrimary,
                        fontSize = 9.5.sp,
                        lineHeight = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Text(
                        text = dateText,
                        color = GlassPalette.TextMuted,
                        fontSize = 7.5.sp,
                        lineHeight = 8.5.sp,
                        maxLines = 1
                    )
                }

                // Show Desktop glass sliver
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(24.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    GlassPalette.GlassBorderHighlight.copy(alpha = 0.48f),
                                    GlassPalette.PrismCyan.copy(alpha = 0.22f),
                                    GlassPalette.GlassBorderSubtle.copy(alpha = 0.28f)
                                )
                            )
                        )
                        .border(0.5.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(2.dp))
                        .onGloballyPositioned { coords ->
                            showDesktopCoords = coords
                            registerRect(
                                coords,
                                "taskbar:show_desktop",
                                AppContainer.Z_TASKBAR + 1,
                                HoverContext.CLICKABLE
                            ) { currentShowDesktop() }
                        }
                        .clickable { currentShowDesktop() }
                )
            }
        }
    }
}

@Composable
private fun StartEmblemButton(
    active: Boolean,
    isWin11: Boolean,
    container: AppContainer,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerButton(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "taskbar:start",
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_TASKBAR + 1,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, lastCoords) {
        lastCoords?.let(::registerButton)
    }

    if (isWin11) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (active) Win11Palette.HoverTile else Color.Transparent)
                .border(
                    width = if (active) 0.65.dp else 0.dp,
                    color = if (active) Win11Palette.CardBorder else Color.Transparent,
                    shape = RoundedCornerShape(4.dp)
                )
                .onGloballyPositioned { coords ->
                    lastCoords = coords
                    registerButton(coords)
                }
                .clickable { currentOnClick() },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_droiddesktop_win11),
                contentDescription = "DroidDesktop Start",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(22.dp)
            )
        }
    } else {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (active) {
                        Brush.linearGradient(
                            listOf(
                                GlassPalette.PrismCyan.copy(alpha = 0.44f),
                                GlassPalette.PrismBlue.copy(alpha = 0.34f)
                            )
                        )
                    } else {
                        Brush.linearGradient(
                            listOf(
                                GlassPalette.PrismCyan.copy(alpha = 0.18f),
                                GlassPalette.PrismViolet.copy(alpha = 0.15f)
                            )
                        )
                    }
                )
                .border(
                    0.85.dp,
                    if (active) GlassPalette.PrismCyan else GlassPalette.GlassBorderHighlight.copy(alpha = 0.55f),
                    RoundedCornerShape(10.dp)
                )
                .onGloballyPositioned { coords ->
                    lastCoords = coords
                    registerButton(coords)
                }
                .clickable { currentOnClick() },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_droiddesktop_glass),
                contentDescription = "DroidDesktop Start",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun LayoutSwitcherChip(
    mode: TilingLayoutMode,
    compact: Boolean,
    isWin11: Boolean,
    container: AppContainer,
    onClick: () -> Unit
) {
    val icon = when (mode) {
        TilingLayoutMode.ADAPTIVE_MASTER_STACK -> Icons.Rounded.GridView
        TilingLayoutMode.EQUAL_COLUMNS -> Icons.Rounded.ViewColumn
        TilingLayoutMode.FREEFORM -> Icons.Rounded.OpenInFull
    }
    val isTiled = mode != TilingLayoutMode.FREEFORM
    val shortLabel = when (mode) {
        TilingLayoutMode.ADAPTIVE_MASTER_STACK -> "Split"
        TilingLayoutMode.EQUAL_COLUMNS -> "Kolom"
        TilingLayoutMode.FREEFORM -> "Bebas"
    }
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerChip(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "taskbar:layout",
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_TASKBAR + 1,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, lastCoords) {
        lastCoords?.let(::registerChip)
    }

    val shape = RoundedCornerShape(if (isWin11) 4.dp else 9.dp)
    Row(
        modifier = Modifier
            .height(if (isWin11) 32.dp else 26.dp)
            .clip(shape)
            .background(
                when {
                    isWin11 && isTiled -> Color.White.copy(alpha = 0.08f)
                    isWin11 -> Color.Transparent
                    isTiled -> GlassPalette.PrismCyan.copy(alpha = 0.16f)
                    else -> Color.White.copy(alpha = 0.08f)
                }
            )
            .border(
                width = if (isWin11) 0.5.dp else if (isTiled) 0.75.dp else 0.65.dp,
                color = when {
                    isWin11 && isTiled -> Win11Palette.CardBorder
                    isWin11 -> Color.Transparent
                    isTiled -> GlassPalette.PrismCyan.copy(alpha = 0.55f)
                    else -> GlassPalette.GlassBorderSubtle
                },
                shape = shape
            )
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerChip(coords)
            }
            .clickable { currentOnClick() }
            .padding(horizontal = if (compact) 6.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = mode.displayName,
            tint = if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan,
            modifier = Modifier.size(if (isWin11) 14.dp else 12.dp)
        )
        if (!compact && !isWin11) {
            Text(
                text = shortLabel,
                color = GlassPalette.TextPrimary,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskbarAppIcon(
    entry: TaskbarAppEntry,
    isFocused: Boolean,
    isWin11: Boolean,
    container: AppContainer,
    scrollValue: Int
) {
    val iconBitmap by produceState<Bitmap?>(initialValue = null, key1 = entry.packageName, key2 = entry.className) {
        value = withContext(Dispatchers.IO) {
            container.installedAppsRepository.getAppIcon(
                entry.packageName,
                entry.className.takeIf { it.isNotBlank() }
            )
        }
    }
    var lastCenter by remember { mutableStateOf(0f to 0f) }
    var lastTopPx by remember { mutableStateOf(0f) }
    val hitEpoch = LocalHitRefreshEpoch.current
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val handleTap = {
        val win = entry.window
        when {
            win == null -> {
                container.openApp(
                    AppInfo(
                        packageName = entry.packageName,
                        className = entry.className,
                        label = entry.label
                    )
                )
            }
            win.isMinimized -> container.tilingCoordinator.restoreWindow(win.id)
            isFocused -> container.tilingCoordinator.minimizeWindow(win.id)
            else -> container.tilingCoordinator.focusWindow(win.id)
        }
    }

    val openContext = {
        val win = entry.window
        val actions = ArrayList<ContextMenuAction>()
        if (win != null) {
            actions.add(
                ContextMenuAction(
                    label = if (win.isMaximized) "Normal" else "Max",
                    icon = if (win.isMaximized) Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                    onClick = { container.tilingCoordinator.toggleMaximizeWindow(win.id) }
                )
            )
            actions.add(
                ContextMenuAction(
                    label = if (win.isMinimized) "Buka" else "Min",
                    icon = Icons.Rounded.Remove,
                    onClick = {
                        if (win.isMinimized) container.tilingCoordinator.restoreWindow(win.id)
                        else container.tilingCoordinator.minimizeWindow(win.id)
                    }
                )
            )
            actions.add(
                ContextMenuAction(
                    label = "Tutup",
                    icon = Icons.Rounded.Close,
                    isDestructive = true,
                    onClick = { container.tilingCoordinator.closeWindow(win.id) }
                )
            )
        }
        actions.add(
            ContextMenuAction(
                label = if (entry.isPinned) "Unpin" else "Pin",
                icon = Icons.Rounded.PushPin,
                onClick = { container.settingsStore.togglePinPackage(entry.packageName) }
            )
        )
        container.showContextMenu(
            ContextMenuRequest(
                x = lastCenter.first,
                y = lastTopPx,
                title = entry.label,
                actions = actions,
                anchorAbove = true
            )
        )
    }

    val currentHandleTap by rememberUpdatedState(handleTap)
    val currentOpenContext by rememberUpdatedState(openContext)

    fun registerIcon(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        val rect = PixelRect(
            pos.x.roundToInt(),
            pos.y.roundToInt(),
            (pos.x + coords.size.width).roundToInt(),
            (pos.y + coords.size.height).roundToInt()
        )
        lastCenter = rect.centerX to rect.centerY
        lastTopPx = rect.top.toFloat()
        container.tilingCoordinator.registerTaskbarIconCenter(
            entry.packageName,
            rect.centerX,
            rect.centerY
        )
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "taskbar:app:${entry.packageName}",
                rect = rect,
                zLayer = AppContainer.Z_TASKBAR + 1,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentHandleTap() },
                onRightClick = { _, _ -> currentOpenContext() }
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, scrollValue, lastCoords) {
        lastCoords?.let(::registerIcon)
    }

    DisposableEffect(entry.packageName) {
        onDispose {
            container.hitTestRegistry.unregister("taskbar:app:${entry.packageName}")
        }
    }

    val tileShape = RoundedCornerShape(if (isWin11) 4.dp else 9.dp)
    Box(
        modifier = Modifier
            .size(if (isWin11) 34.dp else 28.dp)
            .clip(tileShape)
            .background(
                when {
                    isWin11 && isFocused -> Win11Palette.HoverTile
                    isWin11 && entry.window != null -> Color.White.copy(alpha = 0.06f)
                    isWin11 -> Color.Transparent
                    isFocused -> GlassPalette.PrismCyan.copy(alpha = 0.24f)
                    entry.window != null -> Color.White.copy(alpha = 0.10f)
                    else -> Color.Transparent
                }
            )
            .border(
                width = if (isFocused) (if (isWin11) 0.55.dp else 0.85.dp) else 0.dp,
                color = when {
                    !isFocused -> Color.Transparent
                    isWin11 -> Win11Palette.CardBorder
                    else -> GlassPalette.PrismCyan.copy(alpha = 0.72f)
                },
                shape = tileShape
            )
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerIcon(coords)
            }
            .combinedClickable(
                onClick = { currentHandleTap() },
                onLongClick = { currentOpenContext() }
            ),
        contentAlignment = Alignment.Center
    ) {
        val iconSize = if (isWin11) 21.dp else 20.dp
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap!!.asImageBitmap(),
                contentDescription = entry.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(iconSize)
                    .clip(RoundedCornerShape(if (isWin11) 5.dp else 6.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clip(RoundedCornerShape(if (isWin11) 5.dp else 6.dp))
                    .background(if (isWin11) Win11Palette.CardBg else GlassPalette.GlassSurfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = entry.label.take(1).uppercase(Locale.ROOT),
                    color = if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (entry.window != null) {
            val pillWidth = if (isWin11) {
                if (isFocused) 16.dp else if (!entry.window.isMinimized) 6.dp else 4.dp
            } else {
                if (isFocused) 10.dp else if (!entry.window.isMinimized) 6.dp else 3.dp
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (isWin11) 2.dp else 1.5.dp)
                    .width(pillWidth)
                    .height(if (isWin11) 2.5.dp else 2.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isFocused -> if (isWin11) Win11Palette.ActiveTileIndicator else GlassPalette.PrismCyan
                            !entry.window.isMinimized -> if (isWin11) Win11Palette.InactiveTileIndicator else GlassPalette.TextSecondary
                            else -> if (isWin11) Win11Palette.TextMuted else GlassPalette.TextMuted
                        }
                    )
            )
        }
    }
}

private fun formatTime(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

private fun formatDate(numericWin11: Boolean = false): String =
    SimpleDateFormat(if (numericWin11) "dd/MM/yyyy" else "dd MMM", Locale.getDefault()).format(Date())

private fun readBatteryPct(context: Context): Int {
    val bm = context.getSystemService(BatteryManager::class.java) ?: return 100
    return runCatching {
        bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
    }.getOrDefault(100)
}

private fun readWifiConnected(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return runCatching {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }.getOrDefault(false)
}
