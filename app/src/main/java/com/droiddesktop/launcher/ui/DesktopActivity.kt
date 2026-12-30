package com.droiddesktop.launcher.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.droiddesktop.launcher.DroidDesktopApp
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.DisplayInsetsReader
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme

/**
 * Fullscreen edge-to-edge HOME launcher activity hosting [DesktopCanvas], preserving
 * Android's system navigation bar (translucent edge-to-edge), requesting notification
 * permission once for Heads-Up Wireless Debugging pairing, and updating metrics on rotation.
 */
class DesktopActivity : ComponentActivity() {

    private lateinit var container: AppContainer

    private val pickWallpaperLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            container.settingsStore.setCustomWallpaperUri(uri.toString())
            container.settingsStore.setWallpaperMode(WallpaperMode.GALLERY_IMAGE)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* SetupWizard status chips refresh automatically on resume / recomposition. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as DroidDesktopApp).container

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        configureTranslucentSystemBars()
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, windowInsetsCompat ->
            val platformInsets = windowInsetsCompat.toWindowInsets()
            if (platformInsets != null) {
                val safeInsets = DisplayInsetsReader.updateFromViewInsets(view, platformInsets)
                val wm = getSystemService(WindowManager::class.java)
                val bounds = wm?.let { runCatching { it.currentWindowMetrics.bounds }.getOrNull() }
                val w = bounds?.width()?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val h = bounds?.height()?.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                if (w > 0 && h > 0) {
                    container.updateDisplayMetrics(this@DesktopActivity, w, h, safeInsets)
                }
            }
            windowInsetsCompat
        }

        // Start foreground overlay service, load apps, OTG monitor, and built-in ADB daemon bridge.
        DesktopOverlayForegroundService.start(this)
        container.installedAppsRepository.loadApps()
        container.daemonBridge.start()
        container.daemonBridge.refreshDeveloperModeStatus()
        container.otgDeviceMonitor.start()
        container.attachOverlaysIfPermitted(getSystemService(WindowManager::class.java))

        // Prompt once smoothly for POST_NOTIFICATIONS on Android 13+ so Heads-Up pairing works.
        promptNotificationPermissionOnceOnFirstLaunch()

        // Open setup wizard automatically on first boot until overlay permission is granted or dismissed.
        val settings = container.settingsStore.settingsFlow.value
        if (!settings.setupWizardDismissed && !container.isOverlayGranted()) {
            container.openSetupWizard(launchActivityIfBackground = false)
        }

        // Back button dismisses dialogs / settings / popups instead of leaving the Home desktop.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    container.isExitConfirmOpen.value -> container.dismissExitLauncher()
                    container.isSystemSettingsOpen.value -> container.closeSystemSettings()
                    container.contextMenuState.value != null -> container.dismissContextMenu()
                    container.isStartMenuOpen.value || container.isControlPanelOpen.value -> container.dismissAllPopups()
                    container.floatingPairingOverlay.isVisible -> container.floatingPairingOverlay.hide()
                    container.isSetupWizardOpen.value -> container.dismissSetupWizard(markDismissed = false)
                    container.isVirtualKeyboardOpen.value -> container.toggleVirtualKeyboard()
                }
            }
        })

        handleActionIntent(intent)

        setContent {
            val effectiveUiScale by container.effectiveOverlayUiScale.collectAsState()
            val currentSettings by container.settingsStore.settingsFlow.collectAsState()
            androidx.compose.runtime.LaunchedEffect(currentSettings.hideNavBarEnabled) {
                applySystemNavigationBarVisibility(currentSettings.hideNavBarEnabled)
            }
            DroidDesktopTheme(uiScale = effectiveUiScale) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { size ->
                            if (size.width > 0 && size.height > 0) {
                                container.updateDisplayMetrics(this@DesktopActivity, size.width, size.height)
                            }
                        }
                ) {
                    DesktopCanvas(
                        container = container,
                        onPickGalleryWallpaper = { launchWallpaperPicker() },
                        onRequestNotificationPermission = { requestNotificationPermissionIfNeeded() }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleActionIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        container.onDesktopReentered()
        DesktopOverlayForegroundService.start(this)
        configureTranslucentSystemBars()
        applySystemNavigationBarVisibility(container.settingsStore.settingsFlow.value.hideNavBarEnabled)
        container.setActivityResumed(true)
        container.daemonBridge.start()
        container.daemonBridge.refreshDeveloperModeStatus()
        if (!container.daemonBridge.isReady) {
            container.daemonBridge.discovery.startDiscovery()
        }
        container.otgDeviceMonitor.start()
        container.sensorTiltTracker.start()
        container.attachOverlaysIfPermitted(getSystemService(WindowManager::class.java))
        pushCurrentDisplayMetrics()
        if (container.daemonBridge.isReady && container.settingsStore.settingsFlow.value.silentKeyboardEnabled) {
            container.applyNullImeIfPossible()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && container.settingsStore.settingsFlow.value.hideNavBarEnabled) {
            applySystemNavigationBarVisibility(true)
        }
    }

    override fun onPause() {
        container.setActivityResumed(false)
        super.onPause()
    }

    override fun onStop() {
        container.onActivityStopped()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        pushCurrentDisplayMetrics()
    }

    private fun promptNotificationPermissionOnceOnFirstLaunch() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (isNotificationPermissionGranted()) return
        val prefs = getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_NOTIF_PROMPT_SHOWN, false)) {
            prefs.edit().putBoolean(KEY_NOTIF_PROMPT_SHOWN, true).apply()
            requestNotificationPermissionIfNeeded()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isNotificationPermissionGranted()) {
            runCatching {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun isNotificationPermissionGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun handleActionIntent(intent: Intent?) {
        if (intent?.action == ACTION_PICK_WALLPAPER) {
            launchWallpaperPicker()
        }
    }

    private fun launchWallpaperPicker() {
        runCatching {
            pickWallpaperLauncher.launch(arrayOf("image/*"))
        }
    }

    private fun pushCurrentDisplayMetrics() {
        val wm = getSystemService(WindowManager::class.java)
        val insets = DisplayInsetsReader.read(this, wm)
        val bounds = wm?.let { runCatching { it.currentWindowMetrics.bounds }.getOrNull() }
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            container.updateDisplayMetrics(this, bounds.width(), bounds.height(), insets)
        } else {
            val dm = resources.displayMetrics
            container.updateDisplayMetrics(this, dm.widthPixels, dm.heightPixels, insets)
        }
    }

    private fun configureTranslucentSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun applySystemNavigationBarVisibility(hidden: Boolean) {
        DisplayInsetsReader.ignoreHiddenNavBar = hidden
        DisplayInsetsReader.clearCache()
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hidden) {
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
        }
        window.decorView.post {
            window.decorView.requestApplyInsets()
            pushCurrentDisplayMetrics()
        }
    }

    companion object {
        const val ACTION_PICK_WALLPAPER = "com.droiddesktop.launcher.action.PICK_WALLPAPER"
        private const val UI_PREFS_NAME = "droiddesktop_ui"
        private const val KEY_NOTIF_PROMPT_SHOWN = "notification_prompt_shown"
    }
}
