package com.droiddesktop.launcher.ui

import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact Windows 11-inspired Liquid Glass Start Menu anchored bottom-left above the Start button.
 * Supports live search (via physical or 100% Floating Glass Keyboard), pinned apps strip,
 * A–Z app grid, Daemon/Freeform status badge, Setup Wizard shortcut, and Home Settings exit.
 */
@Composable
fun StartMenuOverlay(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val apps by container.installedAppsRepository.apps.collectAsState()
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()
    val isKeyboardOpen by container.isVirtualKeyboardOpen.collectAsState()

    var searchQuery by remember { mutableStateOf("") }

    val filteredApps = remember(apps, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) apps
        else apps.filter {
            it.label.lowercase(Locale.ROOT).contains(q) ||
                it.packageName.lowercase(Locale.ROOT).contains(q)
        }
    }

    val pinnedApps = remember(apps, settings.pinnedPackages) {
        val byPkg = apps.associateBy { it.packageName }
        settings.pinnedPackages.mapNotNull { byPkg[it] }
    }

    val isDaemonConnected = daemonState == DaemonConnectionState.CONNECTED
    val statusColor = when {
        isDaemonConnected -> GlassPalette.PrismEmerald
        devStatus.isFreeformReady -> GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }
    val statusLabel = when {
        isDaemonConnected -> "Daemon"
        devStatus.isFreeformReady -> "Freeform"
        else -> "Pairing"
    }
    val density = context.resources.displayMetrics.density
    val maxWidthDp = ((displaySize.first / density) * 0.76f)
        .coerceIn(252f, 340f).dp
    val maxHeightDp = ((displaySize.second / density) * 0.56f)
        .coerceIn(260f, 400f).dp

    DisposableEffect(container) {
        onDispose {
            container.hitTestRegistry.unregisterByPrefix("popup:start:")
        }
    }

    Box(
        modifier = modifier
            .width(maxWidthDp)
            .height(maxHeightDp)
            .liquidGlass(
                shaderEngine = container.shaderEngine,
                cornerRadius = 16.dp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 0.85.dp,
                elevationShadow = true
            )
            .clip(RoundedCornerShape(16.dp))
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.62f))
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
                        id = "popup:start:container",
                        rect = rect,
                        zLayer = AppContainer.Z_POPUP,
                        hoverContext = HoverContext.DEFAULT
                    )
                )
            }
            .padding(10.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Compact search bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.65.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = GlassPalette.PrismCyan,
                    modifier = Modifier.size(14.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Cari aplikasi...",
                            color = GlassPalette.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = GlassPalette.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(GlassPalette.PrismCyan),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Hapus pencarian",
                        tint = GlassPalette.TextSecondary,
                        modifier = Modifier
                            .size(13.dp)
                            .clickable { searchQuery = "" }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Pinned apps strip
            if (pinnedApps.isNotEmpty() && searchQuery.isBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = null,
                        tint = GlassPalette.PrismCyan,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = "Pin",
                        color = GlassPalette.TextSecondary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(vertical = 1.dp)
                ) {
                    items(pinnedApps, key = { "pin:${it.componentKey}" }) { app ->
                        StartAppTile(
                            app = app,
                            container = container,
                            isPinned = true,
                            compact = true,
                            modifier = Modifier.width(52.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            // All Apps A–Z header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (searchQuery.isBlank()) "Aplikasi (${filteredApps.size})" else "Hasil (${filteredApps.size})",
                    color = GlassPalette.TextSecondary,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Tahan = pin",
                    color = GlassPalette.TextMuted,
                    fontSize = 8.5.sp
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 54.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 4.dp)
            ) {
                items(filteredApps, key = { it.componentKey }) { app ->
                    StartAppTile(
                        app = app,
                        container = container,
                        isPinned = settings.pinnedPackages.contains(app.packageName),
                        compact = false
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = GlassPalette.GlassBorderSubtle)
            Spacer(modifier = Modifier.height(6.dp))

            // Footer bar: status pill + Keyboard + Setup + Home
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val openStatusAction = {
                    if (!isDaemonConnected) {
                        container.openSetupWizard()
                    } else {
                        container.toggleControlPanel()
                    }
                }
                Row(
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(statusColor.copy(alpha = 0.16f))
                        .border(
                            0.65.dp,
                            statusColor.copy(alpha = 0.55f),
                            RoundedCornerShape(8.dp)
                        )
                        .onGloballyPositioned { coords ->
                            val pos = coords.positionOnScreen()
                            container.hitTestRegistry.register(
                                OverlayHitTarget(
                                    id = "popup:start:status",
                                    rect = PixelRect(
                                        pos.x.roundToInt(),
                                        pos.y.roundToInt(),
                                        (pos.x + coords.size.width).roundToInt(),
                                        (pos.y + coords.size.height).roundToInt()
                                    ),
                                    zLayer = AppContainer.Z_POPUP + 2,
                                    hoverContext = HoverContext.CLICKABLE,
                                    onClick = openStatusAction
                                )
                            )
                        }
                        .clickable(onClick = openStatusAction)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusLabel,
                        color = GlassPalette.TextPrimary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StartFooterIconButton(
                        icon = Icons.Rounded.Keyboard,
                        contentDescription = "Virtual Keyboard",
                        active = isKeyboardOpen,
                        hitId = "popup:start:kbd",
                        container = container,
                        onClick = { container.toggleVirtualKeyboard() }
                    )
                    StartFooterIconButton(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Setup Wizard",
                        active = false,
                        hitId = "popup:start:wizard",
                        container = container,
                        onClick = { container.openSetupWizard() }
                    )
                    StartFooterIconButton(
                        icon = Icons.AutoMirrored.Rounded.ExitToApp,
                        contentDescription = "Home Settings",
                        active = false,
                        hitId = "popup:start:home",
                        container = container,
                        onClick = {
                            container.dismissAllPopups()
                            runCatching {
                                val intent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StartAppTile(
    app: AppInfo,
    container: AppContainer,
    isPinned: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val iconBitmap by produceState<Bitmap?>(initialValue = null, key1 = app.componentKey) {
        value = withContext(Dispatchers.IO) {
            container.installedAppsRepository.getAppIcon(app.packageName, app.className)
        }
    }
    var lastCenter by remember { mutableStateOf(0f to 0f) }

    val openContext = {
        container.showContextMenu(
            ContextMenuRequest(
                x = lastCenter.first,
                y = lastCenter.second,
                title = app.label,
                actions = listOf(
                    ContextMenuAction(
                        label = "Buka",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = { container.openApp(app) }
                    ),
                    ContextMenuAction(
                        label = if (isPinned) "Unpin" else "Pin Taskbar",
                        icon = Icons.Rounded.PushPin,
                        onClick = { container.settingsStore.togglePinPackage(app.packageName) }
                    )
                )
            )
        )
    }

    DisposableEffect(app.componentKey, compact) {
        onDispose {
            container.hitTestRegistry.unregister("popup:start:app:${if (compact) "p" else "a"}:${app.componentKey}")
        }
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .onGloballyPositioned { coords ->
                val pos = coords.positionOnScreen()
                val rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                )
                lastCenter = rect.centerX to rect.centerY
                container.hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "popup:start:app:${if (compact) "p" else "a"}:${app.componentKey}",
                        rect = rect,
                        zLayer = AppContainer.Z_POPUP + 2,
                        hoverContext = HoverContext.CLICKABLE,
                        onClick = { container.openApp(app) },
                        onRightClick = { _, _ -> openContext() }
                    )
                )
            }
            .combinedClickable(
                onClick = { container.openApp(app) },
                onLongClick = { openContext() }
            )
            .padding(horizontal = 3.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(GlassPalette.GlassSurface),
            contentAlignment = Alignment.Center
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!.asImageBitmap(),
                    contentDescription = app.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(30.dp)
                )
            } else {
                Text(
                    text = app.label.take(1).uppercase(Locale.ROOT),
                    color = GlassPalette.PrismCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = app.label,
            color = GlassPalette.TextPrimary,
            fontSize = 8.5.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun StartFooterIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    hitId: String,
    container: AppContainer,
    onClick: () -> Unit
) {
    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (active) GlassPalette.PrismCyan.copy(alpha = 0.24f)
                else Color.White.copy(alpha = 0.08f)
            )
            .border(
                0.65.dp,
                if (active) GlassPalette.PrismCyan.copy(alpha = 0.7f)
                else GlassPalette.GlassBorderSubtle,
                RoundedCornerShape(8.dp)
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
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) GlassPalette.PrismCyan else GlassPalette.TextPrimary,
            modifier = Modifier.size(13.dp)
        )
    }
}
