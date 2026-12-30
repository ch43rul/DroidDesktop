package com.droiddesktop.launcher.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.BuildConfig
import com.droiddesktop.launcher.R
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.SettingsStore
import com.droiddesktop.launcher.daemon.AppScalePreset
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.daemon.SystemSettingsPolicy
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
import com.droiddesktop.launcher.ui.theme.GlassPalette
import com.droiddesktop.launcher.ui.theme.Win11Palette
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private enum class Win11SettingsCategory(
    val id: String,
    val title: String,
    val icon: ImageVector,
    val tint: Color
) {
    SYSTEM("system", "System", Icons.Rounded.Computer, Color(0xFF60CDFF)),
    DEVICES("devices", "Bluetooth & devices", Icons.Rounded.Bluetooth, Color(0xFF4CC2FF)),
    NETWORK("network", "Network & internet", Icons.Rounded.Wifi, Color(0xFF34D399)),
    PERSONALIZATION("personalization", "Personalization", Icons.Rounded.Palette, Color(0xFFC084FC)),
    APPS("apps", "Apps", Icons.Rounded.Apps, Color(0xFF60A5FA)),
    TIME("time", "Time & language", Icons.Rounded.Schedule, Color(0xFFFBBF24)),
    DEVELOPER("developer", "Developer & daemon", Icons.Rounded.Build, Color(0xFF38BDF8)),
    ABOUT("about", "About", Icons.Rounded.Info, Color(0xFFA78BFA));

    companion object {
        fun fromId(id: String?): Win11SettingsCategory =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SYSTEM
    }
}

/**
 * Full Windows 11-styled System Settings window that reads and modifies real Android / XOS
 * system settings via native Android APIs + DroidDesktop UID 2000 daemon + direct Android
 * settings fallbacks.
 */
@Composable
fun Windows11SettingsWindow(
    container: AppContainer,
    onPickGalleryWallpaper: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val initialSectionId by container.systemSettingsInitialSection.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val otgConnected by container.otgDeviceMonitor.isHardwareMouseConnected.collectAsState()
    val apps by container.installedAppsRepository.apps.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()
    val availRamMb by container.memoryGuard.availableRamMb.collectAsState()
    val brightnessFraction by container.brightnessFraction.collectAsState()
    val isKeyboardOpen by container.isVirtualKeyboardOpen.collectAsState()

    val isDaemonConnected = daemonState == DaemonConnectionState.CONNECTED
    val isWin11Theme = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11
    val oemLauncherLabel = remember { container.resolveOemHomeLauncherLabel() }

    var selectedCategory by remember(initialSectionId) {
        mutableStateOf(Win11SettingsCategory.fromId(initialSectionId))
    }
    var sidebarSearch by remember { mutableStateOf("") }
    var appFilterQuery by remember { mutableStateOf("") }

    // Live Android / XOS system state read from ContentResolver & daemon
    var autoBrightness by remember {
        mutableStateOf(readSystemInt(context, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1)
    }
    var autoRotate by remember {
        mutableStateOf(readSystemInt(context, Settings.System.ACCELEROMETER_ROTATION, 0) == 1)
    }
    var screenTimeoutMs by remember {
        mutableIntStateOf(readSystemInt(context, Settings.System.SCREEN_OFF_TIMEOUT, 60_000))
    }
    var stayAwake by remember {
        mutableStateOf(readGlobalInt(context, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0) > 0)
    }
    var wifiEnabled by remember {
        mutableStateOf(readGlobalInt(context, Settings.Global.WIFI_ON, 0) > 0)
    }
    var bluetoothEnabled by remember {
        mutableStateOf(readGlobalInt(context, Settings.Global.BLUETOOTH_ON, 0) > 0)
    }
    var airplaneEnabled by remember {
        mutableStateOf(readGlobalInt(context, Settings.Global.AIRPLANE_MODE_ON, 0) > 0)
    }
    var mobileDataEnabled by remember {
        mutableStateOf(readGlobalInt(context, "mobile_data", 1) > 0)
    }
    var use24Hour by remember {
        mutableStateOf(readSystemString(context, Settings.System.TIME_12_24) != "12")
    }
    var fontScale by remember {
        mutableFloatStateOf(readSystemFloat(context, Settings.System.FONT_SCALE, 1.0f))
    }

    // Live Android AudioManager streams
    val audioManager = remember { context.getSystemService(AudioManager::class.java) }
    var mediaVol by remember { mutableFloatStateOf(container.readStreamVolumeFraction(AudioManager.STREAM_MUSIC)) }
    var ringVol by remember { mutableFloatStateOf(container.readStreamVolumeFraction(AudioManager.STREAM_RING)) }
    var notifVol by remember { mutableFloatStateOf(container.readStreamVolumeFraction(AudioManager.STREAM_NOTIFICATION)) }
    var alarmVol by remember { mutableFloatStateOf(container.readStreamVolumeFraction(AudioManager.STREAM_ALARM)) }
    var ringerMode by remember {
        mutableIntStateOf(runCatching { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }.getOrDefault(AudioManager.RINGER_MODE_NORMAL))
    }

    var liveTimeText by remember { mutableStateOf(SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())) }
    var liveDateText by remember { mutableStateOf(SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.getDefault()).format(Date())) }

    // Refresh live Android & daemon values when opened or daemon connects
    LaunchedEffect(isDaemonConnected, selectedCategory) {
        mediaVol = container.readStreamVolumeFraction(AudioManager.STREAM_MUSIC)
        ringVol = container.readStreamVolumeFraction(AudioManager.STREAM_RING)
        notifVol = container.readStreamVolumeFraction(AudioManager.STREAM_NOTIFICATION)
        alarmVol = container.readStreamVolumeFraction(AudioManager.STREAM_ALARM)
        ringerMode = runCatching { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
            .getOrDefault(AudioManager.RINGER_MODE_NORMAL)

        if (isDaemonConnected) {
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_SYSTEM, "screen_brightness_mode") { v ->
                if (v != null) autoBrightness = v == "1"
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_SYSTEM, "accelerometer_rotation") { v ->
                if (v != null) autoRotate = v == "1"
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_SYSTEM, "screen_off_timeout") { v ->
                v?.toIntOrNull()?.let { screenTimeoutMs = it }
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_GLOBAL, "stay_on_while_plugged_in") { v ->
                v?.toIntOrNull()?.let { stayAwake = it > 0 }
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_GLOBAL, "wifi_on") { v ->
                v?.toIntOrNull()?.let { wifiEnabled = it > 0 }
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_GLOBAL, "bluetooth_on") { v ->
                v?.toIntOrNull()?.let { bluetoothEnabled = it > 0 }
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_GLOBAL, "airplane_mode_on") { v ->
                v?.toIntOrNull()?.let { airplaneEnabled = it > 0 }
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_GLOBAL, "mobile_data") { v ->
                v?.toIntOrNull()?.let { mobileDataEnabled = it > 0 }
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_SYSTEM, "time_12_24") { v ->
                if (v == "12" || v == "24") use24Hour = v == "24"
            }
            container.daemonBridge.getSystemSetting(SystemSettingsPolicy.NS_SYSTEM, "font_scale") { v ->
                v?.toFloatOrNull()?.let { fontScale = it }
            }
        }
    }

    LaunchedEffect(selectedCategory) {
        if (selectedCategory == Win11SettingsCategory.TIME) {
            while (true) {
                liveTimeText = SimpleDateFormat(if (use24Hour) "HH:mm:ss" else "hh:mm:ss a", Locale.getDefault()).format(Date())
                liveDateText = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.getDefault()).format(Date())
                delay(1000L)
            }
        }
    }

    fun writeAndroidSystemSetting(
        namespace: String,
        key: String,
        value: String,
        fallbackAction: String? = null,
        onApplied: (() -> Unit)? = null
    ) {
        // 1) Try direct Settings.System when namespace == system and app has WRITE_SETTINGS
        if (namespace == SystemSettingsPolicy.NS_SYSTEM && Settings.System.canWrite(context)) {
            val wroteDirect = runCatching {
                val asInt = value.toIntOrNull()
                val asFloat = value.toFloatOrNull()
                when {
                    key == "font_scale" && asFloat != null ->
                        Settings.System.putFloat(context.contentResolver, key, asFloat)
                    asInt != null ->
                        Settings.System.putInt(context.contentResolver, key, asInt)
                    else ->
                        Settings.System.putString(context.contentResolver, key, value)
                }
            }.getOrDefault(false)
            if (wroteDirect) {
                onApplied?.invoke()
                return
            }
        }
        // 2) Try UID 2000 daemon (handles global/secure/system seamlessly without WRITE_SETTINGS!)
        if (isDaemonConnected) {
            container.daemonBridge.setSystemSetting(namespace, key, value) { ok ->
                if (ok) {
                    onApplied?.invoke()
                } else if (fallbackAction != null) {
                    launchAndroidSettings(context, fallbackAction)
                }
            }
            return
        }
        // 3) Graceful fallback to Android Settings screen
        if (fallbackAction != null) {
            Toast.makeText(context, "Hubungkan Daemon atau ubah di Pengaturan Android", Toast.LENGTH_SHORT).show()
            launchAndroidSettings(context, fallbackAction)
        } else {
            Toast.makeText(context, "Aktifkan Daemon atau izin Write Settings terlebih dahulu", Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleRadio(radio: String, enable: Boolean, fallbackAction: String, onLocalUpdate: (Boolean) -> Unit) {
        if (isDaemonConnected) {
            onLocalUpdate(enable)
            container.daemonBridge.setRadioState(radio, enable) { ok ->
                if (!ok) {
                    onLocalUpdate(!enable)
                    launchAndroidSettings(context, fallbackAction)
                }
            }
        } else {
            Toast.makeText(context, "Membuka Pengaturan Android (hubungkan Daemon untuk kontrol langsung)", Toast.LENGTH_SHORT).show()
            launchAndroidSettings(context, fallbackAction)
        }
    }

    val filteredCategories = remember(sidebarSearch) {
        val q = sidebarSearch.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) Win11SettingsCategory.entries
        else Win11SettingsCategory.entries.filter {
            it.title.lowercase(Locale.ROOT).contains(q) || it.id.contains(q)
        }
    }

    val bottomPaddingDp = if (isWin11Theme) 52.dp else 56.dp

    // Scrim backdrop hosting the Windows 11 Settings desktop window
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null
            ) { /* absorb backdrop taps */ }
            .padding(start = 12.dp, end = 12.dp, top = 26.dp, bottom = bottomPaddingDp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Win11Palette.ContentBg)
                .border(1.dp, Win11Palette.FlyoutBorder, RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null
                ) {}
        ) {
            // =================================================================
            // WINDOWS 11 SETTINGS WINDOW TITLEBAR (Branded with DroidDesktop Logo)
            // =================================================================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .background(Win11Palette.SidebarBg)
                    .padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(
                            id = if (isWin11Theme) R.drawable.ic_droiddesktop_win11 else R.drawable.ic_droiddesktop_glass
                        ),
                        contentDescription = "DroidDesktop",
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Settings",
                        color = Win11Palette.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (isDaemonConnected) GlassPalette.PrismEmerald.copy(alpha = 0.16f)
                                else GlassPalette.PrismAmber.copy(alpha = 0.16f)
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (isDaemonConnected) "XOS Live Control" else "Android Mode",
                            color = if (isDaemonConnected) GlassPalette.PrismEmerald else GlassPalette.PrismAmber,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Windows 11 Minimize & Red Close Caption Buttons
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .size(width = 30.dp, height = 24.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Remove,
                            contentDescription = "Minimize",
                            tint = Win11Palette.TextPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(width = 32.dp, height = 24.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Win11Palette.CloseRed)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Tutup Settings",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = Win11Palette.FlyoutBorder)

            // =================================================================
            // RESPONSIVE 2-PANE BODY (Sidebar + Scrollable Fluent Settings Pane)
            // =================================================================
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                val isCompactWidth = maxWidth < 480.dp
                val sidebarWidth = if (maxWidth >= 680.dp) 184.dp else 148.dp

                if (isCompactWidth) {
                    // Stacked compact layout for portrait phones
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Win11Palette.SidebarBg)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Win11SettingsCategory.entries.forEach { cat ->
                                val active = cat == selectedCategory
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (active) Win11Palette.CardBg else Color.Transparent)
                                        .border(
                                            0.6.dp,
                                            if (active) Win11Palette.AccentBlue.copy(alpha = 0.6f) else Color.Transparent,
                                            RoundedCornerShape(6.dp)
                                        )
                                        .clickable { selectedCategory = cat }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(cat.icon, contentDescription = null, tint = cat.tint, modifier = Modifier.size(13.dp))
                                    Text(
                                        text = cat.title.substringBefore(" &"),
                                        color = Win11Palette.TextPrimary,
                                        fontSize = 9.5.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        HorizontalDivider(thickness = 0.75.dp, color = Win11Palette.FlyoutBorder)
                        SettingsCategoryContentPane(
                            category = selectedCategory,
                            container = container,
                            context = context,
                            settings = settings,
                            isDaemonConnected = isDaemonConnected,
                            devFreeformReady = devStatus.isFreeformReady,
                            otgConnected = otgConnected,
                            isKeyboardOpen = isKeyboardOpen,
                            apps = apps,
                            appFilterQuery = appFilterQuery,
                            onAppFilterChange = { appFilterQuery = it },
                            displaySize = displaySize,
                            availRamMb = availRamMb,
                            oemLauncherLabel = oemLauncherLabel,
                            brightnessFraction = brightnessFraction,
                            autoBrightness = autoBrightness,
                            autoRotate = autoRotate,
                            screenTimeoutMs = screenTimeoutMs,
                            stayAwake = stayAwake,
                            wifiEnabled = wifiEnabled,
                            bluetoothEnabled = bluetoothEnabled,
                            airplaneEnabled = airplaneEnabled,
                            mobileDataEnabled = mobileDataEnabled,
                            use24Hour = use24Hour,
                            fontScale = fontScale,
                            mediaVol = mediaVol,
                            ringVol = ringVol,
                            notifVol = notifVol,
                            alarmVol = alarmVol,
                            ringerMode = ringerMode,
                            liveTimeText = liveTimeText,
                            liveDateText = liveDateText,
                            onAutoBrightnessChange = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "screen_brightness_mode",
                                    if (enabled) "1" else "0",
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { autoBrightness = enabled }
                            },
                            onAutoRotateChange = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "accelerometer_rotation",
                                    if (enabled) "1" else "0",
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { autoRotate = enabled }
                            },
                            onScreenTimeoutChange = { ms ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "screen_off_timeout",
                                    ms.toString(),
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { screenTimeoutMs = ms }
                            },
                            onStayAwakeChange = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_GLOBAL,
                                    "stay_on_while_plugged_in",
                                    if (enabled) "7" else "0",
                                    Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
                                ) { stayAwake = enabled }
                            },
                            onWifiToggle = { enabled ->
                                toggleRadio(SystemSettingsPolicy.RADIO_WIFI, enabled, Settings.ACTION_WIFI_SETTINGS) {
                                    wifiEnabled = it
                                }
                            },
                            onBluetoothToggle = { enabled ->
                                toggleRadio(SystemSettingsPolicy.RADIO_BLUETOOTH, enabled, Settings.ACTION_BLUETOOTH_SETTINGS) {
                                    bluetoothEnabled = it
                                }
                            },
                            onAirplaneToggle = { enabled ->
                                toggleRadio(SystemSettingsPolicy.RADIO_AIRPLANE, enabled, Settings.ACTION_AIRPLANE_MODE_SETTINGS) {
                                    airplaneEnabled = it
                                }
                            },
                            onMobileDataToggle = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_GLOBAL,
                                    "mobile_data",
                                    if (enabled) "1" else "0",
                                    Settings.ACTION_WIRELESS_SETTINGS
                                ) { mobileDataEnabled = enabled }
                            },
                            on24HourToggle = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "time_12_24",
                                    if (enabled) "24" else "12",
                                    Settings.ACTION_DATE_SETTINGS
                                ) { use24Hour = enabled }
                            },
                            onFontScaleChange = { scale ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "font_scale",
                                    String.format(Locale.US, "%.2f", scale),
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { fontScale = scale }
                            },
                            onMediaVolChange = { v ->
                                mediaVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_MUSIC, v)
                            },
                            onRingVolChange = { v ->
                                ringVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_RING, v)
                            },
                            onNotifVolChange = { v ->
                                notifVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_NOTIFICATION, v)
                            },
                            onAlarmVolChange = { v ->
                                alarmVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_ALARM, v)
                            },
                            onRingerModeChange = { mode ->
                                val ok = runCatching {
                                    audioManager?.ringerMode = mode
                                    true
                                }.getOrDefault(false)
                                if (ok) {
                                    ringerMode = mode
                                } else {
                                    launchAndroidSettings(context, Settings.ACTION_SOUND_SETTINGS)
                                }
                            },
                            onPickGalleryWallpaper = onPickGalleryWallpaper,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                } else {
                    // Authentic Windows 11 Desktop 2-Pane Split (Left Sidebar + Right Content)
                    Row(modifier = Modifier.fillMaxSize()) {
                        // Left Navigation Sidebar
                        Column(
                            modifier = Modifier
                                .width(sidebarWidth)
                                .fillMaxHeight()
                                .background(Win11Palette.SidebarBg)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // User / Device Header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { selectedCategory = Win11SettingsCategory.ABOUT }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF0C1019))
                                        .border(0.7.dp, Win11Palette.CardBorder, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_droiddesktop_win11),
                                        contentDescription = "DroidDesktop",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "DroidDesktop",
                                        color = Win11Palette.TextPrimary,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = Build.MODEL.ifBlank { "Android XOS" },
                                        color = Win11Palette.TextMuted,
                                        fontSize = 8.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Sidebar Search Box
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Win11Palette.InputBg)
                                    .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(5.dp))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        if (sidebarSearch.isEmpty()) {
                                            Text(
                                                text = "Cari pengaturan",
                                                color = Win11Palette.TextMuted,
                                                fontSize = 9.5.sp,
                                                maxLines = 1
                                            )
                                        }
                                        BasicTextField(
                                            value = sidebarSearch,
                                            onValueChange = { sidebarSearch = it },
                                            singleLine = true,
                                            textStyle = TextStyle(
                                                color = Win11Palette.TextPrimary,
                                                fontSize = 9.5.sp
                                            ),
                                            cursorBrush = SolidColor(Win11Palette.AccentBlue),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = Win11Palette.TextSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .align(Alignment.BottomCenter)
                                        .background(Win11Palette.AccentBlue.copy(alpha = 0.6f))
                                )
                            }

                            Spacer(modifier = Modifier.height(2.dp))

                            // Category navigation items
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                filteredCategories.forEach { cat ->
                                    val active = cat == selectedCategory
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(32.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (active) Win11Palette.HoverTile else Color.Transparent)
                                            .clickable { selectedCategory = cat }
                                            .padding(end = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .height(16.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(if (active) Win11Palette.AccentBlue else Color.Transparent)
                                        )
                                        Icon(
                                            imageVector = cat.icon,
                                            contentDescription = null,
                                            tint = cat.tint,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = cat.title,
                                            color = if (active) Win11Palette.TextPrimary else Win11Palette.TextSecondary,
                                            fontSize = 10.sp,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        // Vertical hairline divider
                        Box(
                            modifier = Modifier
                                .width(0.75.dp)
                                .fillMaxHeight()
                                .background(Win11Palette.FlyoutBorder)
                        )

                        // Right Settings Content Pane
                        SettingsCategoryContentPane(
                            category = selectedCategory,
                            container = container,
                            context = context,
                            settings = settings,
                            isDaemonConnected = isDaemonConnected,
                            devFreeformReady = devStatus.isFreeformReady,
                            otgConnected = otgConnected,
                            isKeyboardOpen = isKeyboardOpen,
                            apps = apps,
                            appFilterQuery = appFilterQuery,
                            onAppFilterChange = { appFilterQuery = it },
                            displaySize = displaySize,
                            availRamMb = availRamMb,
                            oemLauncherLabel = oemLauncherLabel,
                            brightnessFraction = brightnessFraction,
                            autoBrightness = autoBrightness,
                            autoRotate = autoRotate,
                            screenTimeoutMs = screenTimeoutMs,
                            stayAwake = stayAwake,
                            wifiEnabled = wifiEnabled,
                            bluetoothEnabled = bluetoothEnabled,
                            airplaneEnabled = airplaneEnabled,
                            mobileDataEnabled = mobileDataEnabled,
                            use24Hour = use24Hour,
                            fontScale = fontScale,
                            mediaVol = mediaVol,
                            ringVol = ringVol,
                            notifVol = notifVol,
                            alarmVol = alarmVol,
                            ringerMode = ringerMode,
                            liveTimeText = liveTimeText,
                            liveDateText = liveDateText,
                            onAutoBrightnessChange = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "screen_brightness_mode",
                                    if (enabled) "1" else "0",
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { autoBrightness = enabled }
                            },
                            onAutoRotateChange = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "accelerometer_rotation",
                                    if (enabled) "1" else "0",
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { autoRotate = enabled }
                            },
                            onScreenTimeoutChange = { ms ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "screen_off_timeout",
                                    ms.toString(),
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { screenTimeoutMs = ms }
                            },
                            onStayAwakeChange = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_GLOBAL,
                                    "stay_on_while_plugged_in",
                                    if (enabled) "7" else "0",
                                    Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
                                ) { stayAwake = enabled }
                            },
                            onWifiToggle = { enabled ->
                                toggleRadio(SystemSettingsPolicy.RADIO_WIFI, enabled, Settings.ACTION_WIFI_SETTINGS) {
                                    wifiEnabled = it
                                }
                            },
                            onBluetoothToggle = { enabled ->
                                toggleRadio(SystemSettingsPolicy.RADIO_BLUETOOTH, enabled, Settings.ACTION_BLUETOOTH_SETTINGS) {
                                    bluetoothEnabled = it
                                }
                            },
                            onAirplaneToggle = { enabled ->
                                toggleRadio(SystemSettingsPolicy.RADIO_AIRPLANE, enabled, Settings.ACTION_AIRPLANE_MODE_SETTINGS) {
                                    airplaneEnabled = it
                                }
                            },
                            onMobileDataToggle = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_GLOBAL,
                                    "mobile_data",
                                    if (enabled) "1" else "0",
                                    Settings.ACTION_WIRELESS_SETTINGS
                                ) { mobileDataEnabled = enabled }
                            },
                            on24HourToggle = { enabled ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "time_12_24",
                                    if (enabled) "24" else "12",
                                    Settings.ACTION_DATE_SETTINGS
                                ) { use24Hour = enabled }
                            },
                            onFontScaleChange = { scale ->
                                writeAndroidSystemSetting(
                                    SystemSettingsPolicy.NS_SYSTEM,
                                    "font_scale",
                                    String.format(Locale.US, "%.2f", scale),
                                    Settings.ACTION_DISPLAY_SETTINGS
                                ) { fontScale = scale }
                            },
                            onMediaVolChange = { v ->
                                mediaVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_MUSIC, v)
                            },
                            onRingVolChange = { v ->
                                ringVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_RING, v)
                            },
                            onNotifVolChange = { v ->
                                notifVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_NOTIFICATION, v)
                            },
                            onAlarmVolChange = { v ->
                                alarmVol = v
                                container.setStreamVolumeFraction(AudioManager.STREAM_ALARM, v)
                            },
                            onRingerModeChange = { mode ->
                                val ok = runCatching {
                                    audioManager?.ringerMode = mode
                                    true
                                }.getOrDefault(false)
                                if (ok) {
                                    ringerMode = mode
                                } else {
                                    launchAndroidSettings(context, Settings.ACTION_SOUND_SETTINGS)
                                }
                            },
                            onPickGalleryWallpaper = onPickGalleryWallpaper,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryContentPane(
    category: Win11SettingsCategory,
    container: AppContainer,
    context: Context,
    settings: com.droiddesktop.launcher.core.DroidDesktopSettings,
    isDaemonConnected: Boolean,
    devFreeformReady: Boolean,
    otgConnected: Boolean,
    isKeyboardOpen: Boolean,
    apps: List<com.droiddesktop.launcher.core.AppInfo>,
    appFilterQuery: String,
    onAppFilterChange: (String) -> Unit,
    displaySize: Pair<Int, Int>,
    availRamMb: Long,
    oemLauncherLabel: String,
    brightnessFraction: Float,
    autoBrightness: Boolean,
    autoRotate: Boolean,
    screenTimeoutMs: Int,
    stayAwake: Boolean,
    wifiEnabled: Boolean,
    bluetoothEnabled: Boolean,
    airplaneEnabled: Boolean,
    mobileDataEnabled: Boolean,
    use24Hour: Boolean,
    fontScale: Float,
    mediaVol: Float,
    ringVol: Float,
    notifVol: Float,
    alarmVol: Float,
    ringerMode: Int,
    liveTimeText: String,
    liveDateText: String,
    onAutoBrightnessChange: (Boolean) -> Unit,
    onAutoRotateChange: (Boolean) -> Unit,
    onScreenTimeoutChange: (Int) -> Unit,
    onStayAwakeChange: (Boolean) -> Unit,
    onWifiToggle: (Boolean) -> Unit,
    onBluetoothToggle: (Boolean) -> Unit,
    onAirplaneToggle: (Boolean) -> Unit,
    onMobileDataToggle: (Boolean) -> Unit,
    on24HourToggle: (Boolean) -> Unit,
    onFontScaleChange: (Float) -> Unit,
    onMediaVolChange: (Float) -> Unit,
    onRingVolChange: (Float) -> Unit,
    onNotifVolChange: (Float) -> Unit,
    onAlarmVolChange: (Float) -> Unit,
    onRingerModeChange: (Int) -> Unit,
    onPickGalleryWallpaper: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentScroll = rememberScrollState()
    LaunchedEffect(category) {
        contentScroll.scrollTo(0)
    }

    Column(
        modifier = modifier
            .background(Win11Palette.ContentBg)
            .verticalScroll(contentScroll)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = category.title,
            color = Win11Palette.TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(2.dp))

        when (category) {
            Win11SettingsCategory.SYSTEM -> {
                val appPreset = AppScalePreset.fromName(settings.appScalePreset)

                Win11SectionLabel("Display & Skala")
                Win11SliderCard(
                    icon = Icons.Rounded.Brightness6,
                    title = "Kecerahan layar",
                    valueText = "${(brightnessFraction * 100f).roundToInt()}%",
                    value = brightnessFraction,
                    onValueChange = { v ->
                        if (Settings.System.canWrite(context)) {
                            container.setBrightnessFraction(v)
                        } else if (isDaemonConnected) {
                            val raw = (v.coerceIn(0.05f, 1f) * 255f).roundToInt().coerceIn(10, 255)
                            container.daemonBridge.setSystemSetting(
                                SystemSettingsPolicy.NS_SYSTEM,
                                "screen_brightness",
                                raw.toString()
                            )
                        } else {
                            openWriteSettingsPermission(context)
                        }
                    }
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.Brightness6,
                    title = "Kecerahan otomatis",
                    subtitle = "Sesuaikan layar secara adaptif di XOS",
                    checked = autoBrightness,
                    onCheckedChange = onAutoBrightnessChange
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.ScreenRotation,
                    title = "Rotasi otomatis layar",
                    subtitle = "Putar orientasi otomatis saat perangkat miring",
                    checked = autoRotate,
                    onCheckedChange = onAutoRotateChange
                )
                Win11ChipRowCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Batas waktu layar mati",
                    subtitle = "Durasi layar aktif sebelum terkunci",
                    options = listOf(
                        "30d" to 30_000,
                        "1m" to 60_000,
                        "2m" to 120_000,
                        "5m" to 300_000,
                        "10m" to 600_000
                    ),
                    selectedValue = screenTimeoutMs,
                    onSelect = onScreenTimeoutChange
                )
                Win11ChipRowCard(
                    icon = Icons.Rounded.Apps,
                    title = "Skala Aplikasi (DPI Override)",
                    subtitle = "Otomatis di-reset saat keluar ke XOS",
                    options = AppScalePreset.entries.map { it.label to it },
                    selectedValue = appPreset,
                    onSelect = { preset -> container.settingsStore.setAppScalePreset(preset) }
                )
                Win11SliderCard(
                    icon = Icons.Rounded.Computer,
                    title = "Skala UI Desktop",
                    valueText = "${settings.uiScalePercent}%",
                    value = (settings.uiScalePercent - SettingsStore.MIN_UI_SCALE_PERCENT).toFloat() /
                        (SettingsStore.MAX_UI_SCALE_PERCENT - SettingsStore.MIN_UI_SCALE_PERCENT).toFloat(),
                    onValueChange = { frac ->
                        val min = SettingsStore.MIN_UI_SCALE_PERCENT
                        val max = SettingsStore.MAX_UI_SCALE_PERCENT
                        val step = SettingsStore.UI_SCALE_STEP_PERCENT
                        val raw = min + frac * (max - min)
                        val snapped = ((raw / step.toFloat()).roundToInt() * step).coerceIn(min, max)
                        container.settingsStore.setUiScalePercent(snapped)
                    }
                )

                Win11SectionLabel("Suara (Audio Android)")
                Win11SliderCard(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    title = "Volume Media",
                    valueText = "${(mediaVol * 100f).roundToInt()}%",
                    value = mediaVol,
                    onValueChange = onMediaVolChange
                )
                Win11SliderCard(
                    icon = Icons.Rounded.Notifications,
                    title = "Volume Dering",
                    valueText = "${(ringVol * 100f).roundToInt()}%",
                    value = ringVol,
                    onValueChange = onRingVolChange
                )
                Win11SliderCard(
                    icon = Icons.Rounded.Notifications,
                    title = "Volume Notifikasi",
                    valueText = "${(notifVol * 100f).roundToInt()}%",
                    value = notifVol,
                    onValueChange = onNotifVolChange
                )
                Win11SliderCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Volume Alarm",
                    valueText = "${(alarmVol * 100f).roundToInt()}%",
                    value = alarmVol,
                    onValueChange = onAlarmVolChange
                )
                Win11ChipRowCard(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    title = "Mode Dering",
                    subtitle = "Profil suara sistem Android",
                    options = listOf(
                        "Normal" to AudioManager.RINGER_MODE_NORMAL,
                        "Getar" to AudioManager.RINGER_MODE_VIBRATE,
                        "Senyap" to AudioManager.RINGER_MODE_SILENT
                    ),
                    selectedValue = ringerMode,
                    onSelect = onRingerModeChange
                )

                Win11SectionLabel("Multitasking & Navigasi")
                Win11ChipRowCard(
                    icon = Icons.Rounded.Apps,
                    title = "Mode Multi-Window",
                    subtitle = "Tata letak jendela aplikasi",
                    options = listOf(
                        "Split" to TilingLayoutMode.ADAPTIVE_MASTER_STACK,
                        "Kolom" to TilingLayoutMode.EQUAL_COLUMNS,
                        "Bebas" to TilingLayoutMode.FREEFORM
                    ),
                    selectedValue = settings.layoutMode,
                    onSelect = { mode ->
                        container.settingsStore.setLayoutMode(mode)
                        container.tilingCoordinator.setLayoutMode(mode)
                    }
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.Computer,
                    title = "Sembunyikan tombol navigasi Android",
                    subtitle = "Sembunyikan Back/Home/Recents saat di desktop",
                    checked = settings.hideNavBarEnabled,
                    onCheckedChange = { container.toggleHideNavBar() }
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.Brightness6,
                    title = "Tetap menyala saat mengisi daya",
                    subtitle = "Cegah layar tidur saat tersambung charger",
                    checked = stayAwake,
                    onCheckedChange = onStayAwakeChange
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Settings,
                    title = "Pengaturan Layar & Suara XOS",
                    subtitle = "Buka halaman Display Android bawaan",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_DISPLAY_SETTINGS) }
                )
            }

            Win11SettingsCategory.DEVICES -> {
                Win11SectionLabel("Bluetooth")
                Win11ToggleCard(
                    icon = Icons.Rounded.Bluetooth,
                    title = "Bluetooth",
                    subtitle = if (bluetoothEnabled) "Aktif" else "Nonaktif",
                    checked = bluetoothEnabled,
                    onCheckedChange = onBluetoothToggle
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Bluetooth,
                    title = "Perangkat Bluetooth tersambung",
                    subtitle = "Kelola pairing mouse, keyboard & audio Bluetooth",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS) }
                )

                Win11SectionLabel("Mouse & Trackpad")
                Win11ToggleCard(
                    icon = Icons.Rounded.Mouse,
                    title = "Mode Mouse Pad Virtual",
                    subtitle = if (otgConnected) "Mouse OTG fisik terdeteksi" else "Gunakan layar sebagai trackpad kursor",
                    checked = settings.trackpadEnabled,
                    onCheckedChange = { container.toggleTrackpadMode() }
                )
                Win11SliderCard(
                    icon = Icons.Rounded.Mouse,
                    title = "Sensitivitas Kursor",
                    valueText = String.format(Locale.US, "%.2fx", settings.pointerSensitivity),
                    value = (settings.pointerSensitivity - SettingsStore.MIN_SENSITIVITY) /
                        (SettingsStore.MAX_SENSITIVITY - SettingsStore.MIN_SENSITIVITY),
                    onValueChange = { f ->
                        val v = SettingsStore.MIN_SENSITIVITY +
                            f * (SettingsStore.MAX_SENSITIVITY - SettingsStore.MIN_SENSITIVITY)
                        container.settingsStore.setPointerSensitivity(v)
                    }
                )
                Win11SliderCard(
                    icon = Icons.Rounded.Mouse,
                    title = "Akselerasi Kursor",
                    valueText = String.format(Locale.US, "%.2fx", settings.pointerAcceleration),
                    value = (settings.pointerAcceleration - SettingsStore.MIN_ACCELERATION) /
                        (SettingsStore.MAX_ACCELERATION - SettingsStore.MIN_ACCELERATION),
                    onValueChange = { f ->
                        val v = SettingsStore.MIN_ACCELERATION +
                            f * (SettingsStore.MAX_ACCELERATION - SettingsStore.MIN_ACCELERATION)
                        container.settingsStore.setPointerAcceleration(v)
                    }
                )

                Win11SectionLabel("Virtual Keyboard")
                Win11ChipRowCard(
                    icon = Icons.Rounded.Keyboard,
                    title = "Model Virtual Keyboard",
                    subtitle = "Simple, Standard, atau Full Desktop",
                    options = listOf(
                        "Simple" to "SIMPLE",
                        "Standard" to "STANDARD",
                        "Full" to "FULL"
                    ),
                    selectedValue = settings.keyboardScale.uppercase(Locale.ROOT),
                    onSelect = { scale -> container.settingsStore.setKeyboardScale(scale) }
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.Keyboard,
                    title = "Keyboard Senyap (Null IME)",
                    subtitle = "Cegah keyboard Android menutupi layar; otomatis pulih saat keluar",
                    checked = settings.silentKeyboardEnabled,
                    onCheckedChange = { container.setSilentKeyboardEnabled(it) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Keyboard,
                    title = if (isKeyboardOpen) "Tutup Virtual Keyboard" else "Tampilkan Virtual Keyboard",
                    subtitle = "Buka keyboard mengambang DroidDesktop",
                    onClick = { container.toggleVirtualKeyboard() }
                )
            }

            Win11SettingsCategory.NETWORK -> {
                Win11SectionLabel("Koneksi Utama")
                Win11ToggleCard(
                    icon = Icons.Rounded.Wifi,
                    title = "Wi-Fi",
                    subtitle = if (wifiEnabled) "Terhubung / Aktif" else "Nonaktif",
                    checked = wifiEnabled,
                    onCheckedChange = onWifiToggle
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.SignalCellularAlt,
                    title = "Data Seluler",
                    subtitle = if (mobileDataEnabled) "Aktif" else "Nonaktif",
                    checked = mobileDataEnabled,
                    onCheckedChange = onMobileDataToggle
                )
                Win11ToggleCard(
                    icon = Icons.Rounded.AirplanemodeActive,
                    title = "Mode Pesawat",
                    subtitle = "Matikan semua koneksi nirkabel",
                    checked = airplaneEnabled,
                    onCheckedChange = onAirplaneToggle
                )

                Win11SectionLabel("Pengaturan Jaringan Android")
                Win11ActionCard(
                    icon = Icons.Rounded.Wifi,
                    title = "Pilih Jaringan Wi-Fi",
                    subtitle = "Buka daftar Wi-Fi Android",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_WIFI_SETTINGS) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.SignalCellularAlt,
                    title = "SIM, Hotspot & Jaringan Seluler",
                    subtitle = "Atur kartu SIM, tethering & hotspot",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_WIRELESS_SETTINGS) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Language,
                    title = "VPN",
                    subtitle = "Konfigurasi profil VPN sistem",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_VPN_SETTINGS) }
                )
            }

            Win11SettingsCategory.PERSONALIZATION -> {
                Win11SectionLabel("Pilih Tema Desktop (2 Tema)")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ThemePreviewCard(
                        mode = DesktopThemeMode.WINDOWS_11,
                        selected = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11,
                        onSelect = { container.setDesktopTheme(DesktopThemeMode.WINDOWS_11) },
                        modifier = Modifier.weight(1f)
                    )
                    ThemePreviewCard(
                        mode = DesktopThemeMode.LIQUID_GLASS,
                        selected = settings.desktopThemeMode == DesktopThemeMode.LIQUID_GLASS,
                        onSelect = { container.setDesktopTheme(DesktopThemeMode.LIQUID_GLASS) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Win11SectionLabel("Wallpaper & Efek")
                Win11ChipRowCard(
                    icon = Icons.Rounded.Wallpaper,
                    title = "Sumber Wallpaper",
                    subtitle = "Default mengikuti tema aktif (Win 11 Bloom / Glass)",
                    options = listOf(
                        "Default" to WallpaperMode.LIQUID_MESH,
                        "Galeri" to WallpaperMode.GALLERY_IMAGE,
                        "Sistem" to WallpaperMode.SYSTEM_WALLPAPER
                    ),
                    selectedValue = settings.wallpaperMode,
                    onSelect = { mode ->
                        container.settingsStore.setWallpaperMode(mode)
                        if (mode == WallpaperMode.GALLERY_IMAGE) {
                            onPickGalleryWallpaper()
                        }
                    }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Wallpaper,
                    title = "Pilih Gambar dari Galeri",
                    subtitle = "Gunakan foto sendiri sebagai wallpaper desktop",
                    onClick = {
                        container.settingsStore.setWallpaperMode(WallpaperMode.GALLERY_IMAGE)
                        onPickGalleryWallpaper()
                    }
                )
                Win11ChipRowCard(
                    icon = Icons.Rounded.Palette,
                    title = "Kualitas Efek Visual",
                    subtitle = "Kualitas shading Liquid Glass",
                    options = listOf(
                        "Ultra" to GlassQualityPreset.ULTRA,
                        "Bal" to GlassQualityPreset.BALANCED,
                        "Eco" to GlassQualityPreset.ECO
                    ),
                    selectedValue = settings.glassQualityPreset,
                    onSelect = { container.settingsStore.setGlassQualityPreset(it) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Apps,
                    title = "Rapikan Ikon Desktop",
                    subtitle = "Kembalikan posisi ikon desktop ke grid default",
                    onClick = {
                        container.settingsStore.resetDesktopIconPositions()
                        Toast.makeText(context, "Posisi ikon desktop dirapikan", Toast.LENGTH_SHORT).show()
                    }
                )
            }

            Win11SettingsCategory.APPS -> {
                val isDefaultHome = remember { container.isDefaultHome() }
                Win11SectionLabel("Dual-OS Launcher")
                Win11ActionCard(
                    icon = Icons.Rounded.PowerSettingsNew,
                    title = "Keluar Bersih ke $oemLauncherLabel",
                    subtitle = "Reset DPI, multi-window, animasi, keyboard & overlay sebelum kembali ke XOS",
                    accentTint = Win11Palette.CloseRed,
                    onClick = { container.requestExitLauncher() }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Apps,
                    title = "Default Home Launcher",
                    subtitle = if (isDefaultHome) "DroidDesktop aktif sebagai Home default" else "Ketuk untuk mengatur Home default Android",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_HOME_SETTINGS) }
                )

                Win11SectionLabel("Aplikasi Terpasang (${apps.size})")
                // Quick app search box
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Win11Palette.InputBg)
                        .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (appFilterQuery.isEmpty()) {
                        Text(
                            text = "Filter aplikasi terpasang...",
                            color = Win11Palette.TextMuted,
                            fontSize = 9.5.sp
                        )
                    }
                    BasicTextField(
                        value = appFilterQuery,
                        onValueChange = onAppFilterChange,
                        singleLine = true,
                        textStyle = TextStyle(color = Win11Palette.TextPrimary, fontSize = 9.5.sp),
                        cursorBrush = SolidColor(Win11Palette.AccentBlue),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val shownApps = remember(apps, appFilterQuery) {
                    val q = appFilterQuery.trim().lowercase(Locale.ROOT)
                    val list = if (q.isEmpty()) apps else apps.filter {
                        it.label.lowercase(Locale.ROOT).contains(q) ||
                            it.packageName.lowercase(Locale.ROOT).contains(q)
                    }
                    list.take(30)
                }

                shownApps.forEach { app ->
                    val pinned = settings.pinnedPackages.contains(app.packageName)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(Win11Palette.CardBg)
                            .border(0.6.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.label,
                                color = Win11Palette.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = app.packageName,
                                color = Win11Palette.TextMuted,
                                fontSize = 8.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Win11SmallButton(
                                label = if (pinned) "Unpin" else "Pin",
                                highlighted = pinned,
                                onClick = { container.settingsStore.togglePinPackage(app.packageName) }
                            )
                            Win11SmallButton(
                                label = "Info",
                                highlighted = false,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.parse("package:${app.packageName}")
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }

            Win11SettingsCategory.TIME -> {
                Win11SectionLabel("Waktu Saat Ini")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(Win11Palette.CardBg)
                        .border(0.7.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = liveTimeText,
                        color = Win11Palette.AccentBlue,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "$liveDateText • ${TimeZone.getDefault().id}",
                        color = Win11Palette.TextSecondary,
                        fontSize = 9.5.sp
                    )
                }

                Win11ToggleCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Format Jam 24-Jam",
                    subtitle = "Tampilkan waktu sistem dalam format 24 jam",
                    checked = use24Hour,
                    onCheckedChange = on24HourToggle
                )
                Win11ChipRowCard(
                    icon = Icons.Rounded.Language,
                    title = "Ukuran Font Sistem Android",
                    subtitle = "Skala teks global Android/XOS",
                    options = listOf(
                        "0.85x" to 0.85f,
                        "1.00x" to 1.00f,
                        "1.15x" to 1.15f,
                        "1.30x" to 1.30f
                    ),
                    selectedValue = listOf(0.85f, 1.00f, 1.15f, 1.30f).minByOrNull { kotlin.math.abs(it - fontScale) } ?: 1.00f,
                    onSelect = onFontScaleChange
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Tanggal & Zona Waktu Android",
                    subtitle = "Ubah sinkronisasi waktu otomatis & zona waktu",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_DATE_SETTINGS) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Language,
                    title = "Bahasa & Wilayah",
                    subtitle = "Atur bahasa sistem Android/XOS",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_LOCALE_SETTINGS) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Keyboard,
                    title = "Keyboard & Metode Input",
                    subtitle = "Kelola IME keyboard Android bawaan",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_INPUT_METHOD_SETTINGS) }
                )
            }

            Win11SettingsCategory.DEVELOPER -> {
                val overlayOk = container.isOverlayGranted()
                val writeOk = Settings.System.canWrite(context)

                Win11SectionLabel("Status Daemon ADB (UID 2000)")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(Win11Palette.CardBg)
                        .border(0.7.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isDaemonConnected) "Daemon Terhubung" else "Daemon Belum Terhubung",
                            color = if (isDaemonConnected) GlassPalette.PrismEmerald else GlassPalette.PrismAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (devFreeformReady) "Multi-window Freeform siap digunakan" else "Aktifkan pairing wireless debugging untuk kontrol penuh",
                            color = Win11Palette.TextSecondary,
                            fontSize = 9.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Win11SmallButton(
                            label = "Pairing",
                            highlighted = !isDaemonConnected,
                            onClick = { container.startBuiltInWirelessPairing(context) }
                        )
                        Win11SmallButton(
                            label = "Reconnect",
                            highlighted = false,
                            onClick = { container.daemonBridge.connectAndBootstrapDaemon() }
                        )
                    }
                }

                Win11ActionCard(
                    icon = Icons.Rounded.Build,
                    title = "Bar Input Pairing Manual",
                    subtitle = "Tampilkan panel atas untuk memasukkan port & kode pairing",
                    onClick = { container.floatingPairingOverlay.show(startExpanded = true, manualMode = true) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Apps,
                    title = "Aktifkan Flag Freeform Multi-Window",
                    subtitle = "Sinkronkan ulang izin multi-window di sesi desktop ini",
                    onClick = {
                        container.daemonBridge.enableFreeformSettings()
                        container.daemonBridge.refreshDeveloperModeStatus()
                        Toast.makeText(context, "Flag freeform disinkronkan", Toast.LENGTH_SHORT).show()
                    }
                )

                Win11SectionLabel("Izin Sistem")
                Win11ActionCard(
                    icon = Icons.Rounded.Check,
                    title = "Izin Overlay (${if (overlayOk) "Aktif" else "Belum Aktif"})",
                    subtitle = "Diperlukan untuk taskbar, titlebar & kursor",
                    accentTint = if (overlayOk) GlassPalette.PrismEmerald else GlassPalette.PrismAmber,
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                    }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Check,
                    title = "Izin Ubah Pengaturan (${if (writeOk) "Aktif" else "Belum Aktif"})",
                    subtitle = "Diperlukan untuk kecerahan & timeout layar langsung",
                    accentTint = if (writeOk) GlassPalette.PrismEmerald else GlassPalette.PrismAmber,
                    onClick = { openWriteSettingsPermission(context) }
                )
                Win11ActionCard(
                    icon = Icons.Rounded.Build,
                    title = "Opsi Pengembang Android",
                    subtitle = "Buka Developer Options / Wireless Debugging",
                    onClick = { launchAndroidSettings(context, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
                )
            }

            Win11SettingsCategory.ABOUT -> {
                // Hero brand card with official DroidDesktop logo
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Win11Palette.CardBg)
                        .border(0.75.dp, Win11Palette.CardBorder, RoundedCornerShape(8.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_droiddesktop_badge),
                        contentDescription = "DroidDesktop Logo",
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "DroidDesktop Launcher",
                            color = Win11Palette.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Versi ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                            color = Win11Palette.AccentBlue,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Dual-OS Native Desktop Mode untuk Android & XOS",
                            color = Win11Palette.TextSecondary,
                            fontSize = 9.sp
                        )
                    }
                }

                Win11SectionLabel("Spesifikasi Perangkat")
                val dm = context.resources.displayMetrics
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(Win11Palette.CardBg)
                        .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    SpecRow("Perangkat", "${Build.MANUFACTURER} ${Build.MODEL}")
                    SpecRow("Sistem Operasi", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    SpecRow("Build XOS / ROM", Build.DISPLAY)
                    SpecRow("Resolusi Layar", "${displaySize.first} × ${displaySize.second} px (${dm.densityDpi} dpi)")
                    SpecRow("RAM Tersedia", "$availRamMb MB")
                    SpecRow("Launcher Bawaan", oemLauncherLabel)
                }

                Spacer(modifier = Modifier.height(4.dp))
                Win11ActionCard(
                    icon = Icons.Rounded.PowerSettingsNew,
                    title = "Keluar Bersih ke $oemLauncherLabel",
                    subtitle = "Pulihkan seluruh pengaturan sistem XOS sebelum berpindah launcher",
                    accentTint = Win11Palette.CloseRed,
                    onClick = { container.requestExitLauncher() }
                )
            }
        }
    }
}

@Composable
private fun ThemePreviewCard(
    mode: DesktopThemeMode,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isWin11 = mode == DesktopThemeMode.WINDOWS_11
    val borderColor = if (selected) Win11Palette.AccentBlue else Win11Palette.CardBorder

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Win11Palette.CardBg)
            .border(if (selected) 1.5.dp else 0.75.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable { onSelect() }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Mini visual desktop preview thumbnail
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (isWin11) {
                        Brush.linearGradient(
                            listOf(Color(0xFF09132A), Color(0xFF0F3D82), Color(0xFF1F7AE0))
                        )
                    } else {
                        Brush.linearGradient(
                            listOf(Color(0xFF080D18), Color(0xFF112942), Color(0xFF1E3A5F))
                        )
                    }
                )
                .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
        ) {
            Image(
                painter = painterResource(
                    id = if (isWin11) R.drawable.win11_bloom_wallpaper else R.drawable.default_desktop_wallpaper
                ),
                contentDescription = mode.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // Mini taskbar preview inside thumbnail
            if (isWin11) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .align(Alignment.BottomCenter)
                        .background(Win11Palette.TaskbarBg),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_droiddesktop_win11),
                            contentDescription = null,
                            modifier = Modifier.size(9.dp)
                        )
                        Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.5f)))
                        Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(Win11Palette.AccentBlue))
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.88f)
                        .height(13.dp)
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(GlassPalette.DeepObsidian.copy(alpha = 0.72f))
                        .border(0.5.dp, GlassPalette.PrismCyan.copy(alpha = 0.5f), RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_droiddesktop_glass),
                            contentDescription = null,
                            modifier = Modifier.size(8.dp)
                        )
                        Box(Modifier.size(6.dp).clip(CircleShape).background(GlassPalette.PrismCyan))
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mode.displayName,
                    color = Win11Palette.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = if (isWin11) "Dark Mica • Taskbar Tengah" else "Obsidian • Floating Glass",
                    color = Win11Palette.TextMuted,
                    fontSize = 8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Win11Palette.AccentBlue),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Aktif",
                        tint = Win11Palette.OnAccent,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun Win11SectionLabel(text: String) {
    Text(
        text = text,
        color = Win11Palette.TextSecondary,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 6.dp, bottom = 1.dp)
    )
}

@Composable
private fun Win11ToggleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Win11Palette.CardBg)
            .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Win11Palette.TextPrimary, modifier = Modifier.size(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = Win11Palette.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, color = Win11Palette.TextMuted, fontSize = 8.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Win11Palette.OnAccent,
                checkedTrackColor = Win11Palette.AccentBlue,
                uncheckedThumbColor = Win11Palette.TextSecondary,
                uncheckedTrackColor = Win11Palette.InputBg,
                uncheckedBorderColor = Win11Palette.CardBorder
            )
        )
    }
}

@Composable
private fun Win11SliderCard(
    icon: ImageVector,
    title: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Win11Palette.CardBg)
            .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(icon, contentDescription = null, tint = Win11Palette.TextPrimary, modifier = Modifier.size(15.dp))
                Text(text = title, color = Win11Palette.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
            }
            Text(text = valueText, color = Win11Palette.AccentBlue, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp),
            colors = SliderDefaults.colors(
                thumbColor = Win11Palette.AccentBlue,
                activeTrackColor = Win11Palette.AccentBlue,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
    }
}

@Composable
private fun <T> Win11ChipRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    options: List<Pair<String, T>>,
    selectedValue: T,
    onSelect: (T) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Win11Palette.CardBg)
            .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Icon(icon, contentDescription = null, tint = Win11Palette.TextPrimary, modifier = Modifier.size(15.dp))
            Column {
                Text(text = title, color = Win11Palette.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
                Text(text = subtitle, color = Win11Palette.TextMuted, fontSize = 8.5.sp)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { (label, value) ->
                val selected = value == selectedValue
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (selected) Win11Palette.AccentBlue else Win11Palette.CardBgElevated)
                        .border(
                            0.65.dp,
                            if (selected) Win11Palette.AccentBlue else Win11Palette.CardBorder,
                            RoundedCornerShape(5.dp)
                        )
                        .clickable { onSelect(value) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selected) Win11Palette.OnAccent else Win11Palette.TextPrimary,
                        fontSize = 9.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun Win11ActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentTint: Color = Win11Palette.TextPrimary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Win11Palette.CardBg)
            .border(0.65.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = accentTint, modifier = Modifier.size(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = Win11Palette.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, color = Win11Palette.TextMuted, fontSize = 8.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = Win11Palette.TextSecondary,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun Win11SmallButton(
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (highlighted) Win11Palette.AccentBlue else Win11Palette.CardBgElevated)
            .border(
                0.65.dp,
                if (highlighted) Win11Palette.AccentBlue else Win11Palette.CardBorder,
                RoundedCornerShape(5.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (highlighted) Win11Palette.OnAccent else Win11Palette.TextPrimary,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun SpecRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = Win11Palette.TextSecondary,
            fontSize = 9.5.sp,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            color = Win11Palette.TextPrimary,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.58f)
        )
    }
}

private fun launchAndroidSettings(context: Context, action: String) {
    val launched = runCatching {
        context.startActivity(Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        true
    }.getOrDefault(false)
    if (!launched) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }
}

private fun openWriteSettingsPermission(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

private fun readSystemInt(context: Context, key: String, default: Int): Int =
    runCatching { Settings.System.getInt(context.contentResolver, key, default) }.getOrDefault(default)

private fun readSystemFloat(context: Context, key: String, default: Float): Float =
    runCatching { Settings.System.getFloat(context.contentResolver, key, default) }.getOrDefault(default)

private fun readSystemString(context: Context, key: String): String? =
    runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()

private fun readGlobalInt(context: Context, key: String, default: Int): Int =
    runCatching { Settings.Global.getInt(context.contentResolver, key, default) }.getOrDefault(default)
