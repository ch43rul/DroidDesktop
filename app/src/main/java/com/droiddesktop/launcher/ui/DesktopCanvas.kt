package com.droiddesktop.launcher.ui

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.LiquidMeshWallpaper
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full-screen interactive desktop workspace hosting:
 * - Interactive AGSL [LiquidMeshWallpaper] (pauses automatically when windows cover the desktop)
 * - Subtle ambient Liquid Glass clock/status widget
 * - Draggable desktop shortcut icons persisted via [AppContainer.settingsStore]
 * - Right-click (0.5s hold / 2-finger tap / CanvaLite RMB) desktop context menu
 * - Fallback embedded taskbar & popups when system overlay permission is not yet active
 * - [SetupWizardDialog]
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DesktopCanvas(
    container: AppContainer,
    onPickGalleryWallpaper: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val apps by container.installedAppsRepository.apps.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val layoutMode by container.tilingCoordinator.layoutMode.collectAsState()
    val taskbarAttached by container.taskbarAttached.collectAsState()
    val startOpen by container.isStartMenuOpen.collectAsState()
    val controlOpen by container.isControlPanelOpen.collectAsState()
    val contextMenu by container.contextMenuState.collectAsState()
    val wizardOpen by container.isSetupWizardOpen.collectAsState()

    val iconCellW = with(density) { 84.dp.toPx() }
    val iconCellH = with(density) { 96.dp.toPx() }
    val topMarginPx = with(density) { 108.dp.toPx() }
    val leftMarginPx = with(density) { 20.dp.toPx() }
    val reservedBottomPx = with(density) {
        (FloatingTaskbarOverlay.TASKBAR_HEIGHT_DP +
            FloatingTaskbarOverlay.TASKBAR_BOTTOM_MARGIN_DP + 16f).dp.toPx()
    }

    // Desktop shows pinned apps first followed by installed apps up to a clean desktop cap.
    val desktopApps = remember(apps, settings.pinnedPackages) {
        val byPkg = apps.associateBy { it.packageName }
        val pinnedFirst = settings.pinnedPackages.mapNotNull { byPkg[it] }
        val pinnedSet = pinnedFirst.map { it.componentKey }.toHashSet()
        val others = apps.filterNot { pinnedSet.contains(it.componentKey) }
        (pinnedFirst + others).take(16)
    }

    val openDesktopContextMenu: (Float, Float) -> Unit = { x, y ->
        container.showContextMenu(
            ContextMenuRequest(
                x = x,
                y = y,
                title = "DroidDesktop",
                actions = listOf(
                    ContextMenuAction(
                        label = "Ganti Wallpaper",
                        icon = Icons.Rounded.Wallpaper,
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
                    ),
                    ContextMenuAction(
                        label = "Auto-Arrange Ikon",
                        icon = Icons.Rounded.GridView,
                        onClick = { container.settingsStore.resetDesktopIconPositions() }
                    ),
                    ContextMenuAction(
                        label = "Buka Virtual Keyboard",
                        icon = Icons.Rounded.Keyboard,
                        onClick = { container.toggleVirtualKeyboard() }
                    ),
                    ContextMenuAction(
                        label = "Control Panel",
                        icon = Icons.Rounded.Tune,
                        onClick = { container.toggleControlPanel() }
                    ),
                    ContextMenuAction(
                        label = "Setup Wizard",
                        icon = Icons.Rounded.Settings,
                        onClick = { container.openSetupWizard() }
                    ),
                    ContextMenuAction(
                        label = "Show Desktop",
                        icon = Icons.Rounded.DesktopWindows,
                        onClick = { container.tilingCoordinator.showDesktop() }
                    )
                )
            )
        )
    }

    DisposableEffect(container) {
        onDispose {
            container.hitTestRegistry.unregister("desktop:bg")
            container.hitTestRegistry.unregisterByPrefix("desktop:icon:")
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val pos = coords.positionOnScreen()
                container.hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "desktop:bg",
                        rect = PixelRect(
                            pos.x.roundToInt(),
                            pos.y.roundToInt(),
                            (pos.x + coords.size.width).roundToInt(),
                            (pos.y + coords.size.height).roundToInt()
                        ),
                        zLayer = AppContainer.Z_DESKTOP_BG,
                        hoverContext = HoverContext.DEFAULT,
                        onClick = { container.dismissAllPopups() },
                        onRightClick = openDesktopContextMenu
                    )
                )
            }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { container.dismissAllPopups() },
                onLongClick = {
                    openDesktopContextMenu(displaySize.first * 0.45f, displaySize.second * 0.42f)
                }
            )
    ) {
        // Wallpaper surface
        LiquidMeshWallpaper(
            modifier = Modifier.fillMaxSize(),
            shaderEngine = container.shaderEngine,
            wallpaperMode = settings.wallpaperMode,
            customWallpaperUri = settings.customWallpaperUri
        )

        // Subtle ambient Liquid Glass clock & status widget (top-left)
        DesktopAmbientWidget(
            layoutModeLabel = layoutMode.displayName,
            daemonState = daemonState,
            isFreeformReady = devStatus.isFreeformReady,
            container = container,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 20.dp, top = 36.dp)
        )

        // Draggable desktop shortcut icons
        val maxRows = ((displaySize.second - topMarginPx - reservedBottomPx) / iconCellH)
            .toInt().coerceAtLeast(1)
        val maxX = (displaySize.first - iconCellW - 8f).coerceAtLeast(leftMarginPx)
        val maxY = (displaySize.second - reservedBottomPx - iconCellH).coerceAtLeast(topMarginPx)

        desktopApps.forEachIndexed { index, app ->
            val col = index / maxRows
            val row = index % maxRows
            val defaultX = (leftMarginPx + col * iconCellW).coerceIn(8f, maxX)
            val defaultY = (topMarginPx + row * iconCellH).coerceIn(topMarginPx, maxY)
            val saved = settings.desktopIconPositions[app.componentKey]
            val posX = (saved?.first ?: defaultX).coerceIn(8f, maxX)
            val posY = (saved?.second ?: defaultY).coerceIn(topMarginPx, maxY)

            DraggableDesktopIcon(
                app = app,
                initialX = posX,
                initialY = posY,
                maxX = maxX,
                maxY = maxY,
                minY = topMarginPx,
                isPinned = settings.pinnedPackages.contains(app.packageName),
                container = container
            )
        }

        // Embedded fallback taskbar & popups ONLY when system overlay isn't attached yet
        if (!taskbarAttached) {
            val sideInsetDp = ((displaySize.first / density.density) * 0.025f).coerceAtLeast(8f).dp
            val popupBottomDp = (FloatingTaskbarOverlay.TASKBAR_HEIGHT_DP +
                FloatingTaskbarOverlay.TASKBAR_BOTTOM_MARGIN_DP + 12f).dp

            if (startOpen) {
                StartMenuOverlay(
                    container = container,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = sideInsetDp, bottom = popupBottomDp)
                )
            }
            if (controlOpen) {
                ControlPanelOverlay(
                    container = container,
                    onPickGalleryWallpaper = onPickGalleryWallpaper,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = sideInsetDp, bottom = popupBottomDp)
                )
            }
            contextMenu?.let { req ->
                DesktopContextMenu(
                    request = req,
                    screenWidthPx = displaySize.first,
                    screenHeightPx = displaySize.second,
                    shaderEngine = container.shaderEngine,
                    onDismiss = { container.dismissContextMenu() }
                )
            }

            TaskbarPillContent(
                container = container,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(FloatingTaskbarOverlay.TASKBAR_WIDTH_FRACTION)
                    .padding(bottom = FloatingTaskbarOverlay.TASKBAR_BOTTOM_MARGIN_DP.dp)
            )
        }

        // Setup Wizard dialog always hosted cleanly inside DesktopActivity
        if (wizardOpen) {
            SetupWizardDialog(
                container = container,
                onDismiss = { container.dismissSetupWizard(markDismissed = true) }
            )
        }
    }
}

@Composable
private fun DesktopAmbientWidget(
    layoutModeLabel: String,
    daemonState: DaemonConnectionState,
    isFreeformReady: Boolean,
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    var clock by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    var date by remember { mutableStateOf(SimpleDateFormat("EEEE, dd MMMM", Locale.getDefault()).format(Date())) }

    val statusColor = when {
        daemonState == DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
        isFreeformReady -> GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }
    val statusLabel = when {
        daemonState == DaemonConnectionState.CONNECTED -> "Daemon"
        isFreeformReady -> "Freeform Dev"
        else -> "Pairing"
    }

    LaunchedEffect(Unit) {
        while (true) {
            clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            date = SimpleDateFormat("EEEE, dd MMMM", Locale.getDefault()).format(Date())
            delay(15_000L)
        }
    }

    Row(
        modifier = modifier
            .liquidGlass(
                shaderEngine = container.shaderEngine,
                cornerRadius = 18.dp,
                tintColor = GlassPalette.GlassSurface,
                borderWidth = 0.75.dp
            )
            .clip(RoundedCornerShape(18.dp))
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.24f))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = clock,
            color = GlassPalette.TextPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = date,
                color = GlassPalette.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = GlassPalette.PrismCyan,
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = "$layoutModeLabel • $statusLabel",
                    color = GlassPalette.TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DraggableDesktopIcon(
    app: AppInfo,
    initialX: Float,
    initialY: Float,
    maxX: Float,
    maxY: Float,
    minY: Float,
    isPinned: Boolean,
    container: AppContainer
) {
    var x by remember(app.componentKey, initialX) { mutableStateOf(initialX) }
    var y by remember(app.componentKey, initialY) { mutableStateOf(initialY) }

    val iconBitmap by produceState<Bitmap?>(initialValue = null, key1 = app.componentKey) {
        value = withContext(Dispatchers.IO) {
            container.installedAppsRepository.getAppIcon(app.packageName, app.className)
        }
    }

    val openContext = {
        container.showContextMenu(
            ContextMenuRequest(
                x = x + 60f,
                y = y + 20f,
                title = app.label,
                actions = listOf(
                    ContextMenuAction(
                        label = "Buka Aplikasi",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = { container.openApp(app) }
                    ),
                    ContextMenuAction(
                        label = if (isPinned) "Unpin dari Taskbar" else "Pin ke Taskbar",
                        icon = Icons.Rounded.PushPin,
                        onClick = { container.settingsStore.togglePinPackage(app.packageName) }
                    )
                )
            )
        )
    }

    DisposableEffect(app.componentKey) {
        onDispose {
            container.hitTestRegistry.unregister("desktop:icon:${app.componentKey}")
        }
    }

    Column(
        modifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .width(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .onGloballyPositioned { coords ->
                val pos = coords.positionOnScreen()
                container.hitTestRegistry.register(
                    OverlayHitTarget(
                        id = "desktop:icon:${app.componentKey}",
                        rect = PixelRect(
                            pos.x.roundToInt(),
                            pos.y.roundToInt(),
                            (pos.x + coords.size.width).roundToInt(),
                            (pos.y + coords.size.height).roundToInt()
                        ),
                        zLayer = AppContainer.Z_DESKTOP_ICON,
                        hoverContext = HoverContext.DRAGGABLE_CONTENT,
                        onClick = { container.openApp(app) },
                        onRightClick = { _, _ -> openContext() },
                        onDragMove = { rx, ry ->
                            x = (rx - coords.size.width * 0.5f).coerceIn(8f, maxX)
                            y = (ry - coords.size.height * 0.5f).coerceIn(minY, maxY)
                        },
                        onDragEnd = { _, _ ->
                            container.settingsStore.saveDesktopIconPosition(app.componentKey, x, y)
                        }
                    )
                )
            }
            .pointerInput(app.componentKey, maxX, maxY, minY) {
                detectDragGestures(
                    onDrag = { change, dragAmount ->
                        change.consume()
                        x = (x + dragAmount.x).coerceIn(8f, maxX)
                        y = (y + dragAmount.y).coerceIn(minY, maxY)
                    },
                    onDragEnd = {
                        container.settingsStore.saveDesktopIconPosition(app.componentKey, x, y)
                    }
                )
            }
            .combinedClickable(
                onClick = { container.openApp(app) },
                onLongClick = { openContext() }
            )
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(GlassPalette.GlassSurface.copy(alpha = 0.55f))
                .border(0.75.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!.asImageBitmap(),
                    contentDescription = app.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(46.dp)
                )
            } else {
                Text(
                    text = app.label.take(1).uppercase(Locale.ROOT),
                    color = GlassPalette.PrismCyan,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = app.label,
            color = GlassPalette.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
