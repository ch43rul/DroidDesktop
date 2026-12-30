package com.droiddesktop.launcher.ui

import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewQuilt
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.SettingsStore
import com.droiddesktop.launcher.daemon.AppScalePreset
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
import com.droiddesktop.launcher.ui.theme.GlassPalette
import com.droiddesktop.launcher.ui.theme.Win11Palette
import kotlin.math.roundToInt

/**
 * Dual-theme Control Panel / Quick Settings flyout anchored bottom-right above the System Tray:
 * - [DesktopThemeMode.WINDOWS_11]: Authentic Windows 11 Quick Settings Mica flyout with
 *   3x2 rectangular Fluent tiles, Brightness/Volume/UI Scale sliders, and Settings/Battery footer.
 * - [DesktopThemeMode.LIQUID_GLASS]: Compact 3x2 circular Liquid Glass quick-toggle grid.
 */
@Composable
fun ControlPanelOverlay(
    container: AppContainer,
    onPickGalleryWallpaper: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val isKeyboardOpen by container.isVirtualKeyboardOpen.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val availRamMb by container.memoryGuard.availableRamMb.collectAsState()
    val underPressure by container.memoryGuard.isUnderMemoryPressure.collectAsState()
    val volumeFraction by container.volumeFraction.collectAsState()
    val brightnessFraction by container.brightnessFraction.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()

    val isWin11 = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11
    val isDaemonConnected = daemonState == DaemonConnectionState.CONNECTED
    val appScalePreset = AppScalePreset.fromName(settings.appScalePreset)
    val batteryPct = remember {
        runCatching {
            context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.coerceIn(0, 100) ?: 100
        }.getOrDefault(100)
    }

    val daemonDotColor = when {
        isDaemonConnected -> GlassPalette.PrismEmerald
        devStatus.isFreeformReady -> if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }

    val scaledDensity = LocalDensity.current.density
    val panelWidth = (if (isWin11) 276f else 248f)
        .coerceAtMost((displaySize.first / scaledDensity) * 0.90f)
        .coerceAtLeast(208f).dp
    val maxHeight = 420f.coerceAtMost((displaySize.second / scaledDensity) * 0.74f).coerceAtLeast(220f).dp

    val layoutLabel = when (settings.layoutMode) {
        TilingLayoutMode.ADAPTIVE_MASTER_STACK -> "Split"
        TilingLayoutMode.EQUAL_COLUMNS -> "Kolom"
        TilingLayoutMode.FREEFORM -> "Bebas"
    }
    val glassLabel = when (settings.glassQualityPreset) {
        GlassQualityPreset.ULTRA -> "Ultra"
        GlassQualityPreset.BALANCED -> "Bal"
        GlassQualityPreset.ECO -> "Eco"
    }

    val cycleWallpaper: () -> Unit = {
        val next = when (settings.wallpaperMode) {
            WallpaperMode.LIQUID_MESH -> WallpaperMode.GALLERY_IMAGE
            WallpaperMode.GALLERY_IMAGE -> WallpaperMode.SYSTEM_WALLPAPER
            WallpaperMode.SYSTEM_WALLPAPER -> WallpaperMode.LIQUID_MESH
        }
        container.settingsStore.setWallpaperMode(next)
        if (next == WallpaperMode.GALLERY_IMAGE) {
            onPickGalleryWallpaper()
        }
    }

    val applyBrightness: (Float) -> Unit = { value ->
        if (Settings.System.canWrite(context)) {
            container.setBrightnessFraction(value)
        } else {
            runCatching {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    val panelScrollState = rememberScrollState()
    val hitEpoch = LocalHitRefreshEpoch.current
    var containerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerContainer(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "popup:control:container",
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_POPUP,
                hoverContext = HoverContext.DEFAULT
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, panelScrollState.value, containerCoords) {
        containerCoords?.let(::registerContainer)
    }

    DisposableEffect(container, isWin11) {
        onDispose {
            container.hitTestRegistry.unregisterByPrefix("popup:control:")
        }
    }

    if (isWin11) {
        // =========================================================================
        // TEMA 1: WINDOWS 11 QUICK SETTINGS MICA FLYOUT
        // =========================================================================
        Column(
            modifier = modifier
                .width(panelWidth)
                .heightIn(max = maxHeight)
                .clip(RoundedCornerShape(10.dp))
                .background(Win11Palette.FlyoutBg)
                .border(1.dp, Win11Palette.FlyoutBorder, RoundedCornerShape(10.dp))
                .onGloballyPositioned { coords ->
                    containerCoords = coords
                    registerContainer(coords)
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(panelScrollState)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 3x2 Windows 11 rectangular Fluent action tiles
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Win11QuickTile(
                            icon = Icons.Rounded.Keyboard,
                            label = "Keyboard",
                            active = isKeyboardOpen,
                            hitId = "popup:control:kbd",
                            container = container,
                            scrollValue = panelScrollState.value,
                            modifier = Modifier.weight(1f),
                            onClick = { container.toggleVirtualKeyboard() }
                        )
                        Win11QuickTile(
                            icon = Icons.AutoMirrored.Rounded.ViewQuilt,
                            label = layoutLabel,
                            active = settings.layoutMode != TilingLayoutMode.FREEFORM,
                            hitId = "popup:control:layout",
                            container = container,
                            scrollValue = panelScrollState.value,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val next = settings.layoutMode.next()
                                container.settingsStore.setLayoutMode(next)
                                container.tilingCoordinator.setLayoutMode(next)
                            }
                        )
                        Win11QuickTile(
                            icon = Icons.Rounded.Apps,
                            label = appScalePreset.label,
                            active = appScalePreset != AppScalePreset.OFF,
                            hitId = "popup:control:app_scale",
                            container = container,
                            scrollValue = panelScrollState.value,
                            modifier = Modifier.weight(1f),
                            onClick = { container.cycleAppScalePreset() }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Win11QuickTile(
                            icon = if (settings.hideNavBarEnabled) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                            label = if (settings.hideNavBarEnabled) "Nav Off" else "Nav",
                            active = settings.hideNavBarEnabled,
                            hitId = "popup:control:nav_bar",
                            container = container,
                            scrollValue = panelScrollState.value,
                            modifier = Modifier.weight(1f),
                            onClick = { container.toggleHideNavBar() }
                        )
                        Win11QuickTile(
                            icon = Icons.Rounded.Palette,
                            label = settings.desktopThemeMode.shortLabel,
                            active = true,
                            hitId = "popup:control:theme",
                            container = container,
                            scrollValue = panelScrollState.value,
                            modifier = Modifier.weight(1f),
                            onClick = { container.toggleDesktopTheme() }
                        )
                        Win11QuickTile(
                            icon = Icons.Rounded.PowerSettingsNew,
                            label = "Keluar",
                            active = false,
                            isDestructive = true,
                            hitId = "popup:control:exit",
                            container = container,
                            scrollValue = panelScrollState.value,
                            modifier = Modifier.weight(1f),
                            onClick = { container.requestExitLauncher() }
                        )
                    }
                }

                // Fluent sliders
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    SlimSliderRow(
                        icon = Icons.Rounded.Brightness6,
                        value = brightnessFraction,
                        hitId = "popup:control:bright",
                        accent = Win11Palette.AccentBlue,
                        container = container,
                        scrollValue = panelScrollState.value,
                        onValueChange = applyBrightness
                    )
                    SlimSliderRow(
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        value = volumeFraction,
                        hitId = "popup:control:vol",
                        accent = Win11Palette.AccentBlue,
                        container = container,
                        scrollValue = panelScrollState.value,
                        onValueChange = { container.setVolumeFraction(it) }
                    )
                    ScaleSliderRow(
                        scalePercent = settings.uiScalePercent,
                        accent = Win11Palette.AccentBlue,
                        container = container,
                        scrollValue = panelScrollState.value,
                        onScalePercentChange = { percent ->
                            container.settingsStore.setUiScalePercent(percent)
                        }
                    )
                }
            }

            // Darker Windows 11 Quick Settings bottom bar (Battery/RAM + Wall + Settings Gear)
            HorizontalDivider(thickness = 0.75.dp, color = Win11Palette.FlyoutBorder)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Win11Palette.FlyoutFooterBg)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BatteryFull,
                            contentDescription = null,
                            tint = if (batteryPct <= 20) Win11Palette.CloseRed else Win11Palette.TextPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "$batteryPct%",
                            color = Win11Palette.TextSecondary,
                            fontSize = 9.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(daemonDotColor)
                    )
                    Text(
                        text = "${availRamMb}M",
                        color = if (underPressure) GlassPalette.PrismAmber else Win11Palette.TextMuted,
                        fontSize = 8.5.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    ControlFooterMiniButton(
                        icon = Icons.Rounded.Wallpaper,
                        contentDescription = "Wallpaper",
                        hitId = "popup:control:wall",
                        isWin11 = true,
                        container = container,
                        onClick = cycleWallpaper
                    )
                    ControlFooterMiniButton(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        hitId = "popup:control:settings",
                        isWin11 = true,
                        container = container,
                        onClick = { container.openSystemSettings("system") }
                    )
                }
            }
        }
        return
    }

    // =========================================================================
    // TEMA 2: LIQUID GLASS CONTROL PANEL
    // =========================================================================
    Box(
        modifier = modifier
            .width(panelWidth)
            .heightIn(max = maxHeight)
            .liquidGlass(
                shaderEngine = container.shaderEngine,
                cornerRadius = 18.dp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 0.85.dp,
                elevationShadow = true
            )
            .clip(RoundedCornerShape(18.dp))
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.68f))
            .onGloballyPositioned { coords ->
                containerCoords = coords
                registerContainer(coords)
            }
            .padding(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(panelScrollState),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Compact header: "Control" + status dot + Wall + Glass + Settings + RAM chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "Control",
                        color = GlassPalette.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(daemonDotColor)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(
                                if (underPressure) GlassPalette.PrismAmber.copy(alpha = 0.18f)
                                else Color.White.copy(alpha = 0.07f)
                            )
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = if (underPressure) GlassPalette.PrismAmber else GlassPalette.PrismEmerald,
                            modifier = Modifier.size(9.dp)
                        )
                        Text(
                            text = "${availRamMb}M",
                            color = GlassPalette.TextSecondary,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ControlFooterMiniButton(
                        icon = Icons.Rounded.Wallpaper,
                        contentDescription = "Wallpaper",
                        hitId = "popup:control:wall",
                        isWin11 = false,
                        container = container,
                        onClick = cycleWallpaper
                    )
                    ControlFooterMiniButton(
                        icon = Icons.Rounded.AutoAwesome,
                        contentDescription = "Glass: $glassLabel",
                        hitId = "popup:control:glass",
                        isWin11 = false,
                        container = container,
                        onClick = {
                            val next = when (settings.glassQualityPreset) {
                                GlassQualityPreset.ULTRA -> GlassQualityPreset.BALANCED
                                GlassQualityPreset.BALANCED -> GlassQualityPreset.ECO
                                GlassQualityPreset.ECO -> GlassQualityPreset.ULTRA
                            }
                            container.settingsStore.setGlassQualityPreset(next)
                        }
                    )
                    ControlFooterMiniButton(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        hitId = "popup:control:settings",
                        isWin11 = false,
                        container = container,
                        onClick = { container.openSystemSettings("system") }
                    )
                }
            }

            // 3x2 Circular Icon Grid
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Row 1: Keyboard, Layout, App Scale (OFF / 50% / 25% / 15% / 10%)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CircleControlTile(
                        icon = Icons.Rounded.Keyboard,
                        label = "Keyboard",
                        active = isKeyboardOpen,
                        accent = GlassPalette.PrismCyan,
                        hitId = "popup:control:kbd",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.toggleVirtualKeyboard() }
                    )
                    CircleControlTile(
                        icon = Icons.AutoMirrored.Rounded.ViewQuilt,
                        label = layoutLabel,
                        active = true,
                        accent = GlassPalette.PrismBlue,
                        hitId = "popup:control:layout",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val next = settings.layoutMode.next()
                            container.settingsStore.setLayoutMode(next)
                            container.tilingCoordinator.setLayoutMode(next)
                        }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.Apps,
                        label = appScalePreset.label,
                        active = appScalePreset != AppScalePreset.OFF,
                        accent = GlassPalette.PrismCyan,
                        hitId = "popup:control:app_scale",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.cycleAppScalePreset() }
                    )
                }

                // Row 2: Hide Android Nav Bar, Theme Switch (Win 11 <-> Glass), Exit Launcher
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CircleControlTile(
                        icon = if (settings.hideNavBarEnabled) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        label = if (settings.hideNavBarEnabled) "Nav Off" else "Nav",
                        active = settings.hideNavBarEnabled,
                        accent = GlassPalette.PrismEmerald,
                        hitId = "popup:control:nav_bar",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.toggleHideNavBar() }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.Palette,
                        label = settings.desktopThemeMode.shortLabel,
                        active = true,
                        accent = GlassPalette.PrismViolet,
                        hitId = "popup:control:theme",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.toggleDesktopTheme() }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.PowerSettingsNew,
                        label = "Keluar",
                        active = true,
                        accent = GlassPalette.PrismRose,
                        hitId = "popup:control:exit",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.requestExitLauncher() }
                    )
                }
            }

            // Compact triple-slider card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(0.65.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                SlimSliderRow(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    value = volumeFraction,
                    hitId = "popup:control:vol",
                    accent = GlassPalette.PrismCyan,
                    container = container,
                    scrollValue = panelScrollState.value,
                    onValueChange = { container.setVolumeFraction(it) }
                )
                SlimSliderRow(
                    icon = Icons.Rounded.Brightness6,
                    value = brightnessFraction,
                    hitId = "popup:control:bright",
                    accent = GlassPalette.PrismCyan,
                    container = container,
                    scrollValue = panelScrollState.value,
                    onValueChange = applyBrightness
                )
                ScaleSliderRow(
                    scalePercent = settings.uiScalePercent,
                    accent = GlassPalette.PrismCyan,
                    container = container,
                    scrollValue = panelScrollState.value,
                    onScalePercentChange = { percent ->
                        container.settingsStore.setUiScalePercent(percent)
                    }
                )
            }
        }
    }
}

@Composable
private fun Win11QuickTile(
    icon: ImageVector,
    label: String,
    active: Boolean,
    hitId: String,
    container: AppContainer,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = false,
    scrollValue: Int = 0,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerTile(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = hitId,
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_POPUP + 2,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, scrollValue, lastCoords) {
        lastCoords?.let(::registerTile)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }

    val tileBg = when {
        isDestructive -> Win11Palette.CloseRed.copy(alpha = 0.24f)
        active -> Win11Palette.AccentBlue
        else -> Win11Palette.CardBg
    }
    val tileBorder = when {
        isDestructive -> Win11Palette.CloseRed.copy(alpha = 0.55f)
        active -> Win11Palette.AccentBlue
        else -> Win11Palette.CardBorder
    }
    val iconTint = when {
        isDestructive -> Color(0xFFFF9EA8)
        active -> Win11Palette.OnAccent
        else -> Win11Palette.TextPrimary
    }

    Column(
        modifier = modifier
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerTile(coords)
            }
            .clickable { currentOnClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(tileBg)
                .border(0.7.dp, tileBorder, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = label,
            color = Win11Palette.TextPrimary,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ControlFooterMiniButton(
    icon: ImageVector,
    contentDescription: String,
    hitId: String,
    isWin11: Boolean,
    container: AppContainer,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerBtn(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = hitId,
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_POPUP + 2,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, lastCoords) {
        lastCoords?.let(::registerBtn)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }

    val shape = RoundedCornerShape(if (isWin11) 5.dp else 7.dp)
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(shape)
            .background(if (isWin11) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f))
            .border(0.6.dp, if (isWin11) Win11Palette.CardBorder else GlassPalette.GlassBorderSubtle, shape)
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerBtn(coords)
            }
            .clickable { currentOnClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isWin11) Win11Palette.TextPrimary else GlassPalette.PrismCyan,
            modifier = Modifier.size(13.dp)
        )
    }
}

@Composable
private fun CircleControlTile(
    icon: ImageVector,
    label: String,
    active: Boolean,
    accent: Color,
    hitId: String,
    container: AppContainer,
    modifier: Modifier = Modifier,
    scrollValue: Int = 0,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerTile(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = hitId,
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_POPUP + 2,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, scrollValue, lastCoords) {
        lastCoords?.let(::registerTile)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerTile(coords)
            }
            .clickable { currentOnClick() }
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(
                    if (active) accent.copy(alpha = 0.24f)
                    else Color.White.copy(alpha = 0.07f)
                )
                .border(
                    width = if (active) 0.9.dp else 0.65.dp,
                    color = if (active) accent.copy(alpha = 0.78f) else GlassPalette.GlassBorderSubtle,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) accent else GlassPalette.TextPrimary,
                modifier = Modifier.size(17.dp)
            )
        }
        Text(
            text = label,
            color = if (active) GlassPalette.TextPrimary else GlassPalette.TextSecondary,
            fontSize = 8.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun sliderFractionAt(rx: Float, rect: PixelRect, rawDensity: Float): Float {
    val w = rect.width.toFloat().coerceAtLeast(1f)
    val inset = (10f * rawDensity).coerceAtMost(w * 0.2f)
    return ((rx - (rect.left + inset)) / (w - 2f * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
}

@Composable
private fun SlimSliderRow(
    icon: ImageVector,
    value: Float,
    hitId: String,
    accent: Color,
    container: AppContainer,
    scrollValue: Int,
    onValueChange: (Float) -> Unit
) {
    val pct = (value.coerceIn(0f, 1f) * 100f).roundToInt()
    val rawDensity = LocalContext.current.resources.displayMetrics.density
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    var sliderCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerSlider(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        val rect = PixelRect(
            pos.x.roundToInt(),
            pos.y.roundToInt(),
            (pos.x + coords.size.width).roundToInt(),
            (pos.y + coords.size.height).roundToInt()
        )
        val applyAt: (Float, Float) -> Unit = { rx, _ ->
            currentOnValueChange(sliderFractionAt(rx, rect, rawDensity))
        }
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = hitId,
                rect = rect,
                zLayer = AppContainer.Z_POPUP + 3,
                hoverContext = HoverContext.DRAGGABLE_CONTENT,
                onClickAt = applyAt,
                onDragStart = applyAt,
                onDragMove = applyAt
            )
        )
    }

    LaunchedEffect(hitEpoch, scrollValue, sliderCoords) {
        sliderCoords?.let(::registerSlider)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(14.dp)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .onGloballyPositioned { coords ->
                    sliderCoords = coords
                    registerSlider(coords)
                }
        ) {
            Slider(
                value = value.coerceIn(0f, 1f),
                onValueChange = { currentOnValueChange(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp),
                colors = SliderDefaults.colors(
                    thumbColor = accent,
                    activeTrackColor = accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                )
            )
        }
        Text(
            text = "$pct%",
            color = GlassPalette.TextSecondary,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(26.dp)
        )
    }
}

@Composable
private fun ScaleSliderRow(
    scalePercent: Int,
    accent: Color,
    container: AppContainer,
    scrollValue: Int,
    onScalePercentChange: (Int) -> Unit
) {
    val clamped = scalePercent.coerceIn(
        SettingsStore.MIN_UI_SCALE_PERCENT,
        SettingsStore.MAX_UI_SCALE_PERCENT
    )
    val step = SettingsStore.UI_SCALE_STEP_PERCENT
    val min = SettingsStore.MIN_UI_SCALE_PERCENT
    val max = SettingsStore.MAX_UI_SCALE_PERCENT
    val currentClamped by rememberUpdatedState(clamped)
    val currentOnScalePercentChange by rememberUpdatedState(onScalePercentChange)
    val rawDensity = LocalContext.current.resources.displayMetrics.density
    val hitEpoch = LocalHitRefreshEpoch.current
    val sliderHitId = "popup:control:scale_slider"
    var sliderCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val stepDown = {
        currentOnScalePercentChange((currentClamped - step).coerceIn(min, max))
    }
    val stepUp = {
        currentOnScalePercentChange((currentClamped + step).coerceIn(min, max))
    }

    fun registerScaleSlider(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        val rect = PixelRect(
            pos.x.roundToInt(),
            pos.y.roundToInt(),
            (pos.x + coords.size.width).roundToInt(),
            (pos.y + coords.size.height).roundToInt()
        )
        val applyAt: (Float, Float) -> Unit = { rx, _ ->
            val fraction = sliderFractionAt(rx, rect, rawDensity)
            val raw = min + fraction * (max - min)
            val snapped = ((raw / step.toFloat()).roundToInt() * step).coerceIn(min, max)
            if (snapped != currentClamped) {
                currentOnScalePercentChange(snapped)
            }
        }
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = sliderHitId,
                rect = rect,
                zLayer = AppContainer.Z_POPUP + 3,
                hoverContext = HoverContext.DRAGGABLE_CONTENT,
                onClickAt = applyAt,
                onDragStart = applyAt,
                onDragMove = applyAt
            )
        )
    }

    LaunchedEffect(hitEpoch, scrollValue, sliderCoords) {
        sliderCoords?.let(::registerScaleSlider)
    }

    DisposableEffect(sliderHitId) {
        onDispose { container.hitTestRegistry.unregister(sliderHitId) }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.AspectRatio,
            contentDescription = "Skala UI",
            tint = accent,
            modifier = Modifier.size(14.dp)
        )
        ScaleStepButton(
            label = "-",
            hitId = "popup:control:scale_down",
            container = container,
            scrollValue = scrollValue,
            onClick = stepDown
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .onGloballyPositioned { coords ->
                    sliderCoords = coords
                    registerScaleSlider(coords)
                }
        ) {
            Slider(
                value = clamped.toFloat(),
                valueRange = min.toFloat()..max.toFloat(),
                steps = ((max - min) / step) - 1,
                onValueChange = { raw ->
                    val snapped = ((raw / step.toFloat()).roundToInt() * step).coerceIn(min, max)
                    if (snapped != currentClamped) {
                        currentOnScalePercentChange(snapped)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp),
                colors = SliderDefaults.colors(
                    thumbColor = accent,
                    activeTrackColor = accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                )
            )
        }
        ScaleStepButton(
            label = "+",
            hitId = "popup:control:scale_up",
            container = container,
            scrollValue = scrollValue,
            onClick = stepUp
        )
        Text(
            text = "$clamped%",
            color = GlassPalette.TextSecondary,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(32.dp)
        )
    }
}

@Composable
private fun ScaleStepButton(
    label: String,
    hitId: String,
    container: AppContainer,
    scrollValue: Int = 0,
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
                id = hitId,
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_POPUP + 2,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, scrollValue, lastCoords) {
        lastCoords?.let(::registerButton)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.09f))
            .border(0.5.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(6.dp))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerButton(coords)
            }
            .clickable { currentOnClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 11.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
