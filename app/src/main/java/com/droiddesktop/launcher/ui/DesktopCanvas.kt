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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.LiquidMeshWallpaper
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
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
 * - Compact ambient Liquid Glass clock/status widget
 * - Collision-free draggable desktop shortcut icons via [DesktopIconGridLayout]
 * - Right-click (0.5s hold / 2-finger tap / CanvaLite RMB) desktop context menu
 * - Fallback embedded taskbar & popups when system overlay permission is not yet active
 * - [SetupWizardDialog]
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DesktopCanvas(
    container: AppContainer,
    onPickGalleryWallpaper: () -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val effectiveUiScale by container.effectiveOverlayUiScale.collectAsState()
    val apps by container.installedAppsRepository.apps.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val taskbarAttached by container.taskbarAttached.collectAsState()
    val safeInsets by container.safeInsets.collectAsState()
    val startOpen by container.isStartMenuOpen.collectAsState()
    val controlOpen by container.isControlPanelOpen.collectAsState()
    val contextMenu by container.contextMenuState.collectAsState()
    val wizardOpen by container.isSetupWizardOpen.collectAsState()
    val systemSettingsOpen by container.isSystemSettingsOpen.collectAsState()
    val exitConfirmOpen by container.isExitConfirmOpen.collectAsState()
    val isActivityResumed by container.isActivityResumed.collectAsState()
    val chromeSlots by container.tilingCoordinator.chromeEligibleSlots.collectAsState()
    val desktopTargetsActive = isActivityResumed || chromeSlots.isNotEmpty()
    val currentDesktopTargetsActive by rememberUpdatedState(desktopTargetsActive)
    val isWin11 = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11

    val fallbackStatusBarDp = remember(context, density.density) {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) {
            (context.resources.getDimensionPixelSize(resId) / density.density).dp
        } else {
            24.dp
        }
    }
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    val statusBarDp = when {
        statusBarTopPx > 0 -> with(density) { statusBarTopPx.toDp() }
        safeInsets.top > 0 -> with(density) { safeInsets.top.toDp() }
        else -> fallbackStatusBarDp
    }
    val leftInsetDp = with(density) { safeInsets.left.toDp() }
    val rightInsetDp = with(density) { safeInsets.right.toDp() }
    val navBarBottomPx = safeInsets.bottom

    val iconCellW = with(density) { 56.dp.toPx() }
    val iconCellH = with(density) { 64.dp.toPx() }
    val topMarginPx = with(density) { (statusBarDp + if (isWin11) 14.dp else 54.dp).toPx() }
    val leftMarginPx = with(density) { (leftInsetDp + 10.dp).toPx() }
    val rightMarginPx = with(density) { (rightInsetDp + 10.dp).toPx() }
    val reservedBottomPx = FloatingTaskbarOverlay
        .taskbarReservedBottomPx(
            context.resources.displayMetrics.density,
            navBarBottomPx,
            effectiveUiScale,
            settings.desktopThemeMode
        )
        .toFloat()

    // Desktop shows pinned apps first followed by installed apps up to 24 (capped by grid capacity).
    val desktopApps = remember(apps, settings.pinnedPackages) {
        val byPkg = apps.associateBy { it.packageName }
        val pinnedFirst = settings.pinnedPackages.mapNotNull { byPkg[it] }
        val pinnedSet = pinnedFirst.map { it.componentKey }.toHashSet()
        val others = apps.filterNot { pinnedSet.contains(it.componentKey) }
        (pinnedFirst + others).take(24)
    }
    val appsByKey = remember(desktopApps) { desktopApps.associateBy { it.componentKey } }

    val placedIcons = remember(
        desktopApps,
        settings.desktopIconPositions,
        displaySize,
        leftMarginPx,
        rightMarginPx,
        topMarginPx,
        reservedBottomPx,
        iconCellW,
        iconCellH
    ) {
        DesktopIconGridLayout.computeLayout(
            keys = desktopApps.map { it.componentKey },
            savedPositions = settings.desktopIconPositions,
            displayWidthPx = displaySize.first,
            displayHeightPx = displaySize.second,
            leftMarginPx = leftMarginPx,
            rightMarginPx = rightMarginPx,
            topMarginPx = topMarginPx,
            bottomReservedPx = reservedBottomPx,
            cellWidthPx = iconCellW,
            cellHeightPx = iconCellH
        )
    }

    val openDesktopContextMenu: (Float, Float) -> Unit = { x, y ->
        container.showContextMenu(
            ContextMenuRequest(
                x = x,
                y = y,
                title = "DroidDesktop",
                actions = listOf(
                    ContextMenuAction(
                        label = "Settings",
                        icon = Icons.Rounded.Settings,
                        onClick = { container.openSystemSettings("system") }
                    ),
                    ContextMenuAction(
                        label = "Tema: ${settings.desktopThemeMode.toggle().shortLabel}",
                        icon = Icons.Rounded.Palette,
                        onClick = { container.toggleDesktopTheme() }
                    ),
                    ContextMenuAction(
                        label = "Wall",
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
                        label = "Rapi",
                        icon = Icons.Rounded.GridView,
                        onClick = { container.settingsStore.resetDesktopIconPositions() }
                    ),
                    ContextMenuAction(
                        label = "Kbd",
                        icon = Icons.Rounded.Keyboard,
                        onClick = { container.toggleVirtualKeyboard() }
                    ),
                    ContextMenuAction(
                        label = "Keluar",
                        icon = Icons.Rounded.PowerSettingsNew,
                        isDestructive = true,
                        onClick = { container.requestExitLauncher() }
                    )
                )
            )
        )
    }
    val currentOpenDesktopContextMenu by rememberUpdatedState(openDesktopContextMenu)
    var bgCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerDesktopBg(coords: LayoutCoordinates) {
        if (!currentDesktopTargetsActive || !coords.isAttached) return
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
                onRightClick = { rx, ry -> currentOpenDesktopContextMenu(rx, ry) }
            )
        )
    }

    LaunchedEffect(bgCoords, desktopTargetsActive) {
        if (desktopTargetsActive) {
            bgCoords?.let(::registerDesktopBg)
        } else {
            container.hitTestRegistry.unregister("desktop:bg")
            container.hitTestRegistry.unregisterByPrefix("desktop:icon:")
        }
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
                bgCoords = coords
                registerDesktopBg(coords)
            }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { container.dismissAllPopups() },
                onLongClick = {
                    currentOpenDesktopContextMenu(displaySize.first * 0.45f, displaySize.second * 0.42f)
                }
            )
    ) {
        // Wallpaper surface (Win11 Bloom vs Liquid Glass dark ribbon)
        LiquidMeshWallpaper(
            modifier = Modifier.fillMaxSize(),
            shaderEngine = container.shaderEngine,
            wallpaperMode = settings.wallpaperMode,
            customWallpaperUri = settings.customWallpaperUri,
            themeMode = settings.desktopThemeMode
        )

        // Ambient clock pill shown in Liquid Glass theme (Windows 11 keeps a clean desktop)
        if (!isWin11) {
            DesktopAmbientWidget(
                daemonState = daemonState,
                isFreeformReady = devStatus.isFreeformReady,
                container = container,
                modifier = Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .absolutePadding(left = leftInsetDp + 12.dp, top = statusBarDp + 6.dp)
            )
        }

        // Collision-free draggable desktop shortcut icons
        val maxX = (displaySize.first - rightMarginPx - iconCellW).coerceAtLeast(leftMarginPx)
        val maxY = (displaySize.second - reservedBottomPx - iconCellH).coerceAtLeast(topMarginPx)

        placedIcons.forEach { placed ->
            val app = appsByKey[placed.key] ?: return@forEach
            DraggableDesktopIcon(
                app = app,
                placedX = placed.x,
                placedY = placed.y,
                displaySize = displaySize,
                minX = leftMarginPx,
                maxX = maxX,
                minY = topMarginPx,
                maxY = maxY,
                isPinned = settings.pinnedPackages.contains(app.packageName),
                desktopTargetsActive = desktopTargetsActive,
                container = container
            )
        }

        // Embedded fallback taskbar & popups ONLY when system overlay isn't attached yet
        if (!taskbarAttached) {
            val navBarBottomDp = with(density) { navBarBottomPx.toDp() }
            val safeWidthDp = ((displaySize.first - safeInsets.left - safeInsets.right).coerceAtLeast(320)) / density.density
            val sideInsetDp = if (isWin11) 8.dp else (safeWidthDp * 0.025f).coerceAtLeast(8f).dp
            val popupBottomDp = navBarBottomDp + if (isWin11) {
                (FloatingTaskbarOverlay.WIN11_TASKBAR_HEIGHT_DP + 8f).dp
            } else {
                (FloatingTaskbarOverlay.TASKBAR_HEIGHT_DP +
                    FloatingTaskbarOverlay.TASKBAR_BOTTOM_MARGIN_DP + 6f).dp
            }

            if (startOpen) {
                StartMenuOverlay(
                    container = container,
                    modifier = if (isWin11) {
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = popupBottomDp)
                    } else {
                        Modifier
                            .align(AbsoluteAlignment.BottomLeft)
                            .absolutePadding(left = leftInsetDp + sideInsetDp, bottom = popupBottomDp)
                    }
                )
            }
            if (controlOpen) {
                ControlPanelOverlay(
                    container = container,
                    onPickGalleryWallpaper = onPickGalleryWallpaper,
                    modifier = Modifier
                        .align(AbsoluteAlignment.BottomRight)
                        .absolutePadding(right = rightInsetDp + sideInsetDp, bottom = popupBottomDp)
                )
            }
            contextMenu?.let { req ->
                DesktopContextMenu(
                    request = req,
                    screenWidthPx = displaySize.first,
                    screenHeightPx = displaySize.second,
                    shaderEngine = container.shaderEngine,
                    onDismiss = { container.dismissContextMenu() },
                    container = container,
                    bottomReservedPx = reservedBottomPx.roundToInt(),
                    uiScale = effectiveUiScale,
                    leftInsetPx = safeInsets.left,
                    rightInsetPx = safeInsets.right,
                    topInsetPx = with(density) { statusBarDp.roundToPx() }
                )
            }

            TaskbarPillContent(
                container = container,
                modifier = if (isWin11) {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .absolutePadding(left = leftInsetDp, right = rightInsetDp)
                        .fillMaxWidth()
                        .padding(bottom = navBarBottomDp)
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .absolutePadding(left = leftInsetDp, right = rightInsetDp)
                        .fillMaxWidth(FloatingTaskbarOverlay.TASKBAR_WIDTH_FRACTION)
                        .padding(bottom = navBarBottomDp + FloatingTaskbarOverlay.TASKBAR_BOTTOM_MARGIN_DP.dp)
                }
            )
        }

        // Full Windows 11-style System Settings Window
        if (systemSettingsOpen) {
            Windows11SettingsWindow(
                container = container,
                onPickGalleryWallpaper = onPickGalleryWallpaper,
                onDismiss = { container.closeSystemSettings() }
            )
        }

        // Setup Wizard dialog always hosted cleanly inside DesktopActivity
        if (wizardOpen) {
            SetupWizardDialog(
                container = container,
                onDismiss = { container.dismissSetupWizard(markDismissed = true) },
                onRequestNotificationPermission = onRequestNotificationPermission
            )
        }

        // Dedicated Clean Exit Confirmation Dialog (always topmost)
        if (exitConfirmOpen) {
            ExitConfirmDialog(
                container = container,
                onDismiss = { container.dismissExitLauncher() }
            )
        }
    }
}

@Composable
private fun DesktopAmbientWidget(
    daemonState: DaemonConnectionState,
    isFreeformReady: Boolean,
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    var clock by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    var date by remember { mutableStateOf(SimpleDateFormat("dd MMM", Locale.getDefault()).format(Date())) }

    val statusColor = when {
        daemonState == DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
        isFreeformReady -> GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }

    LaunchedEffect(Unit) {
        while (true) {
            clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            date = SimpleDateFormat("dd MMM", Locale.getDefault()).format(Date())
            delay(15_000L)
        }
    }

    Row(
        modifier = modifier
            .liquidGlass(
                shaderEngine = container.shaderEngine,
                cornerRadius = 14.dp,
                tintColor = GlassPalette.GlassSurface,
                borderWidth = 0.65.dp
            )
            .clip(RoundedCornerShape(14.dp))
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.28f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            text = clock,
            color = GlassPalette.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
            maxLines = 1
        )
        Text(
            text = date,
            color = GlassPalette.TextSecondary,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .size(5.5.dp)
                .clip(CircleShape)
                .background(statusColor)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DraggableDesktopIcon(
    app: AppInfo,
    placedX: Float,
    placedY: Float,
    displaySize: Pair<Int, Int>,
    minX: Float,
    maxX: Float,
    minY: Float,
    maxY: Float,
    isPinned: Boolean,
    desktopTargetsActive: Boolean,
    container: AppContainer
) {
    var x by remember(app.componentKey, displaySize, placedX, placedY) { mutableStateOf(placedX) }
    var y by remember(app.componentKey, displaySize, placedX, placedY) { mutableStateOf(placedY) }

    val iconBitmap by produceState<Bitmap?>(initialValue = null, key1 = app.componentKey) {
        value = withContext(Dispatchers.IO) {
            container.installedAppsRepository.getAppIcon(app.packageName, app.className)
        }
    }

    val openContext = {
        container.showContextMenu(
            ContextMenuRequest(
                x = x + 48f,
                y = y + 16f,
                title = app.label,
                actions = listOf(
                    ContextMenuAction(
                        label = "Buka",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = { container.openApp(app) }
                    ),
                    ContextMenuAction(
                        label = if (isPinned) "Unpin" else "Pin",
                        icon = Icons.Rounded.PushPin,
                        onClick = { container.settingsStore.togglePinPackage(app.packageName) }
                    )
                )
            )
        )
    }
    val currentOpenApp by rememberUpdatedState { container.openApp(app) }
    val currentOpenContext by rememberUpdatedState(openContext)
    val currentMinX by rememberUpdatedState(minX)
    val currentMaxX by rememberUpdatedState(maxX)
    val currentMinY by rememberUpdatedState(minY)
    val currentMaxY by rememberUpdatedState(maxY)
    val currentComponentKey by rememberUpdatedState(app.componentKey)
    val currentDesktopTargetsActive by rememberUpdatedState(desktopTargetsActive)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val onDragMoveCb by rememberUpdatedState<(Float, Float) -> Unit> { rx, ry ->
        val coords = lastCoords
        val w = coords?.takeIf { it.isAttached }?.size?.width ?: 0
        val h = coords?.takeIf { it.isAttached }?.size?.height ?: 0
        x = (rx - w * 0.5f).coerceIn(currentMinX, currentMaxX)
        y = (ry - h * 0.5f).coerceIn(currentMinY, currentMaxY)
    }
    val onDragEndCb by rememberUpdatedState<(Float, Float) -> Unit> { _, _ ->
        container.settingsStore.saveDesktopIconPosition(currentComponentKey, x, y)
    }

    fun registerIcon(coords: LayoutCoordinates) {
        if (!currentDesktopTargetsActive || !coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "desktop:icon:${currentComponentKey}",
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_DESKTOP_ICON,
                hoverContext = HoverContext.DRAGGABLE_CONTENT,
                onClick = { currentOpenApp() },
                onRightClick = { _, _ -> currentOpenContext() },
                onDragMove = { rx, ry -> onDragMoveCb(rx, ry) },
                onDragEnd = { rx, ry -> onDragEndCb(rx, ry) }
            )
        )
    }

    LaunchedEffect(lastCoords, app.componentKey, minX, maxX, minY, maxY, desktopTargetsActive) {
        if (desktopTargetsActive) {
            lastCoords?.let(::registerIcon)
        } else {
            container.hitTestRegistry.unregister("desktop:icon:${app.componentKey}")
        }
    }

    DisposableEffect(app.componentKey) {
        onDispose {
            container.hitTestRegistry.unregister("desktop:icon:${app.componentKey}")
        }
    }

    Column(
        modifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .width(52.dp)
            .clip(RoundedCornerShape(10.dp))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerIcon(coords)
            }
            .pointerInput(app.componentKey, minX, maxX, minY, maxY) {
                detectDragGestures(
                    onDrag = { change, dragAmount ->
                        change.consume()
                        x = (x + dragAmount.x).coerceIn(currentMinX, currentMaxX)
                        y = (y + dragAmount.y).coerceIn(currentMinY, currentMaxY)
                    },
                    onDragEnd = {
                        container.settingsStore.saveDesktopIconPosition(currentComponentKey, x, y)
                    }
                )
            }
            .combinedClickable(
                onClick = { currentOpenApp() },
                onLongClick = { currentOpenContext() }
            )
            .padding(vertical = 3.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(GlassPalette.GlassSurface.copy(alpha = 0.55f))
                .border(0.65.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!.asImageBitmap(),
                    contentDescription = app.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(34.dp)
                )
            } else {
                Text(
                    text = app.label.take(1).uppercase(Locale.ROOT),
                    color = GlassPalette.PrismCyan,
                    fontSize = 14.sp,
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
