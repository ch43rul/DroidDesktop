package com.droiddesktop.launcher.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PhonelinkSetup
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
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
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlin.math.roundToInt

/**
 * Compact Liquid Glass Control Panel anchored bottom-right above the System Tray.
 * Designed as a crisp 4x3 circular quick-toggle grid with 1-word labels and two slim sliders.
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
    val otgConnected by container.otgDeviceMonitor.isHardwareMouseConnected.collectAsState()
    val availRamMb by container.memoryGuard.availableRamMb.collectAsState()
    val underPressure by container.memoryGuard.isUnderMemoryPressure.collectAsState()
    val volumeFraction by container.volumeFraction.collectAsState()
    val brightnessFraction by container.brightnessFraction.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()

    val isDaemonConnected = daemonState == DaemonConnectionState.CONNECTED
    var isNullImeActive by remember { mutableStateOf(false) }
    var isDefaultHome by remember { mutableStateOf(false) }
    LaunchedEffect(daemonState) {
        val imeActive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            container.isNullImeActive()
        }
        val homeActive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            container.isDefaultHome()
        }
        isNullImeActive = imeActive
        isDefaultHome = homeActive
    }

    val daemonDotColor = when {
        isDaemonConnected -> GlassPalette.PrismEmerald
        devStatus.isFreeformReady -> GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }

    val scaledDensity = LocalDensity.current.density
    val panelWidth = 264f.coerceAtMost((displaySize.first / scaledDensity) * 0.90f).coerceAtLeast(208f).dp
    val maxHeight = 440f.coerceAtMost((displaySize.second / scaledDensity) * 0.72f).coerceAtLeast(220f).dp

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

    LaunchedEffect(hitEpoch, panelScrollState.value, containerCoords) {
        containerCoords?.let(::registerContainer)
    }

    DisposableEffect(container) {
        onDispose {
            container.hitTestRegistry.unregisterByPrefix("popup:control:")
        }
    }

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
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.64f))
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
            // Compact header: "Control" + status dot + RAM chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Control",
                        color = GlassPalette.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(daemonDotColor)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (underPressure) GlassPalette.PrismAmber.copy(alpha = 0.18f)
                            else Color.White.copy(alpha = 0.07f)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = if (underPressure) GlassPalette.PrismAmber else GlassPalette.PrismEmerald,
                        modifier = Modifier.size(10.dp)
                    )
                    Text(
                        text = "${availRamMb}M",
                        color = GlassPalette.TextSecondary,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // 4x3 Circular Icon Grid
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Row 1: Mouse/OTG, Keyboard, Layout, Glass
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CircleControlTile(
                        icon = if (otgConnected || settings.trackpadEnabled) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                        label = if (otgConnected) "OTG" else "Mouse",
                        active = otgConnected || settings.trackpadEnabled,
                        accent = if (otgConnected) GlassPalette.PrismEmerald else GlassPalette.PrismViolet,
                        hitId = "popup:control:mouse",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.toggleTrackpadMode() }
                    )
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
                        icon = Icons.Rounded.AutoAwesome,
                        label = glassLabel,
                        active = true,
                        accent = if (underPressure) GlassPalette.PrismAmber else GlassPalette.PrismCyan,
                        hitId = "popup:control:glass",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val next = when (settings.glassQualityPreset) {
                                GlassQualityPreset.ULTRA -> GlassQualityPreset.BALANCED
                                GlassQualityPreset.BALANCED -> GlassQualityPreset.ECO
                                GlassQualityPreset.ECO -> GlassQualityPreset.ULTRA
                            }
                            container.settingsStore.setGlassQualityPreset(next)
                        }
                    )
                }

                // Row 2: Pairing, Daemon, Silent, Wall
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CircleControlTile(
                        icon = Icons.Rounded.PhonelinkSetup,
                        label = "Pairing",
                        active = daemonState == DaemonConnectionState.PAIRING,
                        accent = GlassPalette.PrismCyan,
                        hitId = "popup:control:pair",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.dismissAllPopups()
                            container.startBuiltInWirelessPairing(context)
                        }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.Bolt,
                        label = "Daemon",
                        active = isDaemonConnected || daemonState == DaemonConnectionState.CONNECTING,
                        accent = if (isDaemonConnected) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
                        hitId = "popup:control:daemon",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.daemonBridge.connectAndBootstrapDaemon() }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.KeyboardHide,
                        label = "Silent",
                        active = isNullImeActive,
                        accent = GlassPalette.PrismEmerald,
                        hitId = "popup:control:silent",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isDaemonConnected) {
                                container.setSilentKeyboardEnabled(!isNullImeActive)
                            } else {
                                openImeSettings(context)
                            }
                        }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.Wallpaper,
                        label = "Wall",
                        active = settings.wallpaperMode != WallpaperMode.LIQUID_MESH,
                        accent = GlassPalette.PrismViolet,
                        hitId = "popup:control:wall",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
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
                    )
                }

                // Row 3: Freeform, Setup, Desktop, Home
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CircleControlTile(
                        icon = Icons.Rounded.GridView,
                        label = "Freeform",
                        active = devStatus.isFreeformReady,
                        accent = GlassPalette.PrismEmerald,
                        hitId = "popup:control:freeform",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isDaemonConnected) {
                                container.daemonBridge.enableFreeformSettings()
                            } else {
                                openDeveloperSettings(context)
                            }
                        }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.Tune,
                        label = "Setup",
                        active = false,
                        accent = GlassPalette.PrismCyan,
                        hitId = "popup:control:setup",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = { container.openSetupWizard() }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.DesktopWindows,
                        label = "Desktop",
                        active = false,
                        accent = GlassPalette.PrismBlue,
                        hitId = "popup:control:desktop",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.dismissAllPopups()
                            container.tilingCoordinator.showDesktop()
                        }
                    )
                    CircleControlTile(
                        icon = Icons.Rounded.Home,
                        label = "Home",
                        active = isDefaultHome,
                        accent = GlassPalette.PrismEmerald,
                        hitId = "popup:control:home",
                        container = container,
                        scrollValue = panelScrollState.value,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.onLeavingToHomeSettings()
                            openHomeSettings(context)
                        }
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
                    container = container,
                    scrollValue = panelScrollState.value,
                    onValueChange = { container.setVolumeFraction(it) }
                )
                SlimSliderRow(
                    icon = Icons.Rounded.Brightness6,
                    value = brightnessFraction,
                    hitId = "popup:control:bright",
                    container = container,
                    scrollValue = panelScrollState.value,
                    onValueChange = {
                        if (Settings.System.canWrite(context)) {
                            container.setBrightnessFraction(it)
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
                )
                ScaleSliderRow(
                    scalePercent = settings.uiScalePercent,
                    container = container,
                    scrollValue = panelScrollState.value,
                    onScalePercentChange = { percent ->
                        container.settingsStore.setUiScalePercent(percent)
                    }
                )
                AppDpiToggleRow(
                    enabled = settings.appDpiScalingEnabled,
                    daemonConnected = isDaemonConnected,
                    scalePercent = settings.uiScalePercent,
                    container = container,
                    scrollValue = panelScrollState.value,
                    onToggle = { container.toggleAppDpiScaling() }
                )
            }
        }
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
            tint = GlassPalette.PrismCyan,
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
                    thumbColor = GlassPalette.PrismCyan,
                    activeTrackColor = GlassPalette.PrismCyan,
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
            tint = GlassPalette.PrismCyan,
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
                    thumbColor = GlassPalette.PrismCyan,
                    activeTrackColor = GlassPalette.PrismCyan,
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
private fun AppDpiToggleRow(
    enabled: Boolean,
    daemonConnected: Boolean,
    scalePercent: Int,
    container: AppContainer,
    scrollValue: Int,
    onToggle: () -> Unit
) {
    val hitId = "popup:control:app_dpi"
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnToggle by rememberUpdatedState(onToggle)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerRow(coords: LayoutCoordinates) {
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
                onClick = { currentOnToggle() }
            )
        )
    }

    LaunchedEffect(hitEpoch, scrollValue, lastCoords) {
        lastCoords?.let(::registerRow)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }

    val accent = if (enabled) GlassPalette.PrismCyan else GlassPalette.TextMuted
    val badgeText = when {
        enabled && scalePercent != 100 -> "ON $scalePercent%"
        enabled -> "ON"
        else -> "OFF"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .padding(top = 2.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (enabled) GlassPalette.PrismCyan.copy(alpha = 0.16f)
                else Color.White.copy(alpha = 0.05f)
            )
            .border(
                width = if (enabled) 0.85.dp else 0.55.dp,
                color = if (enabled) GlassPalette.PrismCyan.copy(alpha = 0.72f)
                else GlassPalette.GlassBorderSubtle,
                shape = RoundedCornerShape(8.dp)
            )
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerRow(coords)
            }
            .clickable { currentOnToggle() }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.AspectRatio,
                contentDescription = "Skala App",
                tint = if (enabled) GlassPalette.PrismCyan else if (daemonConnected) GlassPalette.TextSecondary else GlassPalette.TextMuted,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = "Skala App",
                color = if (enabled) GlassPalette.TextPrimary else GlassPalette.TextSecondary,
                fontSize = 9.5.sp,
                fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (enabled) GlassPalette.PrismCyan.copy(alpha = 0.28f)
                    else Color.White.copy(alpha = 0.08f)
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = badgeText,
                color = accent,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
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

private fun openDeveloperSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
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

private fun openImeSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

private fun openHomeSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_HOME_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}
