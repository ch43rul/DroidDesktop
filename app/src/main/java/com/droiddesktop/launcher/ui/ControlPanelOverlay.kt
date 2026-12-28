package com.droiddesktop.launcher.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.AppContainer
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
 * Liquid Glass Control Panel anchored bottom-right above the System Tray.
 * Houses the ONLY trigger for the 100% Floating Glass Keyboard, CanvaLite Trackpad/OTG/Touch
 * toggle + gesture hint, Glass Quality preset selector, Auto-Tiling layout switcher, built-in
 * Wireless Debugging Daemon / Freeform / Null IME controls, Volume & Brightness sliders,
 * Wallpaper picker, and live RAM monitor.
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
    val totalRamMb by container.memoryGuard.totalRamMb.collectAsState()
    val underPressure by container.memoryGuard.isUnderMemoryPressure.collectAsState()
    val volumeFraction by container.volumeFraction.collectAsState()
    val brightnessFraction by container.brightnessFraction.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()

    val isDaemonConnected = daemonState == DaemonConnectionState.CONNECTED
    val daemonDotColor = when {
        isDaemonConnected -> GlassPalette.PrismEmerald
        devStatus.isFreeformReady -> GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }
    val daemonStatusLabel = when (daemonState) {
        DaemonConnectionState.CONNECTED -> "UID 2000 Aktif"
        DaemonConnectionState.CONNECTING -> "Menghubungkan..."
        DaemonConnectionState.PAIRING -> "Pairing..."
        DaemonConnectionState.ERROR -> "Error"
        DaemonConnectionState.DISCONNECTED ->
            if (devStatus.isFreeformReady) "Freeform Dev" else "Perlu Pairing"
    }
    val isNullImeActive = container.isNullImeActive()
    val canWriteBrightness = Settings.System.canWrite(context)
    val panelWidth = ((displaySize.first / context.resources.displayMetrics.density) * 0.84f)
        .coerceIn(296f, 380f).dp
    val maxHeight = ((displaySize.second / context.resources.displayMetrics.density) * 0.72f)
        .coerceIn(320f, 620f).dp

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
                cornerRadius = 22.dp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 1.dp,
                elevationShadow = true
            )
            .clip(RoundedCornerShape(22.dp))
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.60f))
            .onGloballyPositioned { coords ->
                val pos = coords.positionOnScreen()
                val rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                )
                container.hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "popup:control:container",
                        rect = rect,
                        zLayer = AppContainer.Z_POPUP,
                        hoverContext = HoverContext.DEFAULT
                    )
                )
            }
            .padding(14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Control Center",
                    color = GlassPalette.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (underPressure) GlassPalette.PrismAmber.copy(alpha = 0.18f)
                            else Color.White.copy(alpha = 0.07f)
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = if (underPressure) GlassPalette.PrismAmber else GlassPalette.PrismEmerald,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "$availRamMb / $totalRamMb MB",
                        color = GlassPalette.TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Primary Quick Tiles: Virtual Keyboard & Trackpad Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickToggleTile(
                    title = "Virtual Keyboard",
                    subtitle = if (isKeyboardOpen) "100% OSK Aktif" else "Ketuk untuk buka",
                    icon = Icons.Rounded.Keyboard,
                    active = isKeyboardOpen,
                    accent = GlassPalette.PrismCyan,
                    hitId = "popup:control:kbd",
                    container = container,
                    modifier = Modifier.weight(1f),
                    onClick = { container.toggleVirtualKeyboard() }
                )
                QuickToggleTile(
                    title = when {
                        otgConnected -> "Mouse OTG"
                        settings.trackpadEnabled -> "Trackpad CanvaLite"
                        else -> "Sentuh Langsung"
                    },
                    subtitle = when {
                        otgConnected -> "Hardware aktif"
                        settings.trackpadEnabled -> "Kursor aktif"
                        else -> "Direct touch"
                    },
                    icon = if (otgConnected || settings.trackpadEnabled) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                    active = otgConnected || settings.trackpadEnabled,
                    accent = if (otgConnected) GlassPalette.PrismEmerald else GlassPalette.PrismViolet,
                    hitId = "popup:control:trackpad",
                    container = container,
                    modifier = Modifier.weight(1f),
                    onClick = { container.settingsStore.setTrackpadEnabled(!settings.trackpadEnabled) }
                )
            }

            // CanvaLite Gesture Hint & OTG Badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(0.6.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "2 jari = Scroll/Klik Kanan • 3 jari = Panel • Tahan 0.5d = Klik Kanan",
                    color = GlassPalette.TextSecondary,
                    fontSize = 9.5.sp,
                    maxLines = 2,
                    modifier = Modifier.weight(1f)
                )
                if (otgConnected) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(GlassPalette.PrismEmerald.copy(alpha = 0.18f))
                            .border(0.6.dp, GlassPalette.PrismEmerald.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Usb,
                            contentDescription = "Mouse OTG",
                            tint = GlassPalette.PrismEmerald,
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = "OTG",
                            color = GlassPalette.PrismEmerald,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Liquid Glass Physics Preset
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = GlassPalette.PrismCyan,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Liquid Glass Physics",
                            color = GlassPalette.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (underPressure) {
                        Text(
                            text = "Eco otomatis (RAM)",
                            color = GlassPalette.PrismAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(GlassPalette.PrismAmber.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                SegmentedRow(
                    items = GlassQualityPreset.entries,
                    selected = settings.glassQualityPreset,
                    labelOf = { it.displayName },
                    hitPrefix = "popup:control:glass:",
                    container = container,
                    onSelected = { container.settingsStore.setGlassQualityPreset(it) }
                )
            }

            // Auto-Tiling Layout Switcher
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = "Auto-Tiling Layout",
                    color = GlassPalette.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                SegmentedRow(
                    items = TilingLayoutMode.entries,
                    selected = settings.layoutMode,
                    labelOf = { it.displayName },
                    hitPrefix = "popup:control:layout:",
                    container = container,
                    onSelected = { container.settingsStore.setLayoutMode(it) }
                )
            }

            // Sliders: Volume & Brightness
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(0.75.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ControlSliderRow(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    label = "Volume ${(volumeFraction * 100).roundToInt()}%",
                    value = volumeFraction,
                    onValueChange = { container.setVolumeFraction(it) }
                )
                ControlSliderRow(
                    icon = Icons.Rounded.Brightness6,
                    label = if (canWriteBrightness) {
                        "Kecerahan ${(brightnessFraction * 100).roundToInt()}%"
                    } else {
                        "Kecerahan (butuh izin)"
                    },
                    value = brightnessFraction,
                    onValueChange = {
                        if (Settings.System.canWrite(context)) {
                            container.setBrightnessFraction(it)
                        } else {
                            runCatching {
                                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                                    data = android.net.Uri.parse("package:${context.packageName}")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                        }
                    }
                )
            }

            // Wallpaper Picker
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wallpaper,
                        contentDescription = null,
                        tint = GlassPalette.PrismViolet,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Wallpaper Desktop",
                        color = GlassPalette.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                SegmentedRow(
                    items = WallpaperMode.entries,
                    selected = settings.wallpaperMode,
                    labelOf = { it.displayName },
                    hitPrefix = "popup:control:wp:",
                    container = container,
                    onSelected = { mode ->
                        container.settingsStore.setWallpaperMode(mode)
                        if (mode == WallpaperMode.GALLERY_IMAGE) {
                            onPickGalleryWallpaper()
                        }
                    }
                )
                if (settings.wallpaperMode == WallpaperMode.GALLERY_IMAGE) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(GlassPalette.PrismCyan.copy(alpha = 0.14f))
                            .border(0.75.dp, GlassPalette.PrismCyan.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .clickable { onPickGalleryWallpaper() }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = GlassPalette.PrismCyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Pilih Gambar dari Galeri",
                            color = GlassPalette.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = GlassPalette.GlassBorderSubtle)

            // Daemon Wireless Debugging & Freeform Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(0.75.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(14.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(daemonDotColor)
                        )
                        Text(
                            text = "Daemon: $daemonStatusLabel",
                            color = GlassPalette.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (isNullImeActive) "Silent IME" else "Sys IME",
                        color = if (isNullImeActive) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HealthChipButton(
                        label = "Pairing Baru",
                        hitId = "popup:control:pair",
                        container = container,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.dismissAllPopups()
                            container.startBuiltInWirelessPairing(context)
                        }
                    )
                    HealthChipButton(
                        label = "Hubungkan Daemon",
                        hitId = "popup:control:daemon",
                        container = container,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.daemonBridge.connectAndBootstrapDaemon()
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HealthChipButton(
                        label = "Enable Freeform",
                        hitId = "popup:control:freeform",
                        container = container,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isDaemonConnected) {
                                container.daemonBridge.enableFreeformSettings()
                            } else {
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
                        }
                    )
                    HealthChipButton(
                        label = if (isNullImeActive) "Restore IME" else "Silent Keyboard",
                        hitId = "popup:control:ime",
                        container = container,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isNullImeActive) {
                                container.restorePreviousIme()
                            } else if (isDaemonConnected) {
                                container.applyNullImeIfPossible()
                            } else {
                                runCatching {
                                    val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                }
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .onGloballyPositioned { coords ->
                            val pos = coords.positionOnScreen()
                            container.hitTestRegistry.register(
                                OverlayHitTarget(
                                    id = "popup:control:wizard",
                                    rect = PixelRect(
                                        pos.x.roundToInt(),
                                        pos.y.roundToInt(),
                                        (pos.x + coords.size.width).roundToInt(),
                                        (pos.y + coords.size.height).roundToInt()
                                    ),
                                    zLayer = AppContainer.Z_POPUP + 2,
                                    hoverContext = HoverContext.CLICKABLE,
                                    onClick = { container.openSetupWizard() }
                                )
                            )
                        }
                        .clickable { container.openSetupWizard() }
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = GlassPalette.PrismCyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Buka Setup Wizard",
                        color = GlassPalette.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickToggleTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    active: Boolean,
    accent: Color,
    hitId: String,
    container: AppContainer,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (active) accent.copy(alpha = 0.22f)
                else Color.White.copy(alpha = 0.06f)
            )
            .border(
                width = 1.dp,
                color = if (active) accent.copy(alpha = 0.72f) else GlassPalette.GlassBorderSubtle,
                shape = RoundedCornerShape(16.dp)
            )
            .onGloballyPositioned { coords ->
                val pos = coords.positionOnScreen()
                val rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                )
                container.hitTestRegistry.register(
                    OverlayHitTarget(
                        id = hitId,
                        rect = rect,
                        zLayer = AppContainer.Z_POPUP + 2,
                        hoverContext = HoverContext.CLICKABLE,
                        onClick = onClick
                    )
                )
            }
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (active) accent else GlassPalette.TextPrimary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = title,
            color = GlassPalette.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = subtitle,
            color = GlassPalette.TextSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun <T> SegmentedRow(
    items: List<T>,
    selected: T,
    labelOf: (T) -> String,
    hitPrefix: String,
    container: AppContainer,
    onSelected: (T) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.75.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(12.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        items.forEachIndexed { idx, item ->
            val isSelected = item == selected
            val hitId = "$hitPrefix$idx"
            DisposableEffect(hitId) {
                onDispose { container.hitTestRegistry.unregister(hitId) }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(
                        if (isSelected) GlassPalette.PrismCyan.copy(alpha = 0.28f)
                        else Color.Transparent
                    )
                    .border(
                        width = if (isSelected) 0.75.dp else 0.dp,
                        color = if (isSelected) GlassPalette.PrismCyan.copy(alpha = 0.75f) else Color.Transparent,
                        shape = RoundedCornerShape(9.dp)
                    )
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionOnScreen()
                        val rect = PixelRect(
                            pos.x.roundToInt(),
                            pos.y.roundToInt(),
                            (pos.x + coords.size.width).roundToInt(),
                            (pos.y + coords.size.height).roundToInt()
                        )
                        container.hitTestRegistry.register(
                            OverlayHitTarget(
                                id = hitId,
                                rect = rect,
                                zLayer = AppContainer.Z_POPUP + 2,
                                hoverContext = HoverContext.CLICKABLE,
                                onClick = { onSelected(item) }
                            )
                        )
                    }
                    .clickable { onSelected(item) }
                    .padding(vertical = 7.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = labelOf(item),
                    color = if (isSelected) GlassPalette.TextPrimary else GlassPalette.TextSecondary,
                    fontSize = 10.5.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ControlSliderRow(
    icon: ImageVector,
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = GlassPalette.PrismCyan,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                color = GlassPalette.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
            colors = SliderDefaults.colors(
                thumbColor = GlassPalette.PrismCyan,
                activeTrackColor = GlassPalette.PrismCyan,
                inactiveTrackColor = Color.White.copy(alpha = 0.16f)
            )
        )
    }
}

@Composable
private fun HealthChipButton(
    label: String,
    hitId: String,
    container: AppContainer,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(GlassPalette.PrismBlue.copy(alpha = 0.16f))
            .border(0.75.dp, GlassPalette.PrismBlue.copy(alpha = 0.48f), RoundedCornerShape(10.dp))
            .onGloballyPositioned { coords ->
                val pos = coords.positionOnScreen()
                val rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                )
                container.hitTestRegistry.register(
                    OverlayHitTarget(
                        id = hitId,
                        rect = rect,
                        zLayer = AppContainer.Z_POPUP + 2,
                        hoverContext = HoverContext.CLICKABLE,
                        onClick = onClick
                    )
                )
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
