package com.droiddesktop.launcher.ui

import android.graphics.Bitmap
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.R
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.core.AppInfo
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
import com.droiddesktop.launcher.ui.theme.GlassPalette
import com.droiddesktop.launcher.ui.theme.Win11Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dual-theme Start Menu:
 * - [DesktopThemeMode.WINDOWS_11]: Authentic centered Windows 11 Dark Mica Start Menu with
 *   pill Search bar, Pinned + "Semua >" toggle, Recommended quick cards, and darker profile/power footer.
 * - [DesktopThemeMode.LIQUID_GLASS]: Compact translucent Liquid Glass Start Menu anchored bottom-left.
 */
@Composable
fun StartMenuOverlay(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val apps by container.installedAppsRepository.apps.collectAsState()
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val displaySize by container.currentDisplaySize.collectAsState()
    val isKeyboardOpen by container.isVirtualKeyboardOpen.collectAsState()

    val isWin11 = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11
    var searchQuery by remember { mutableStateOf("") }
    var showAllApps by remember { mutableStateOf(false) }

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

    val win11PinnedGridApps = remember(apps, pinnedApps) {
        val pinnedSet = pinnedApps.map { it.componentKey }.toHashSet()
        val extras = apps.filterNot { pinnedSet.contains(it.componentKey) }
        (pinnedApps + extras).take(12)
    }

    val isDaemonConnected = daemonState == DaemonConnectionState.CONNECTED
    val statusColor = when {
        isDaemonConnected -> GlassPalette.PrismEmerald
        devStatus.isFreeformReady -> if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan
        else -> GlassPalette.PrismAmber
    }
    val scaledDensity = LocalDensity.current.density
    val hitEpoch = LocalHitRefreshEpoch.current
    var containerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerContainer(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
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

    LaunchedEffect(hitEpoch, isWin11, showAllApps, containerCoords) {
        containerCoords?.let(::registerContainer)
    }

    DisposableEffect(container, isWin11) {
        onDispose {
            container.hitTestRegistry.unregisterByPrefix("popup:start:")
        }
    }

    if (isWin11) {
        // =========================================================================
        // TEMA 1: WINDOWS 11 DARK MICA START MENU
        // =========================================================================
        val maxWidthDp = 372f.coerceAtMost((displaySize.first / scaledDensity) * 0.92f).coerceAtLeast(248f).dp
        val maxHeightDp = 376f.coerceAtMost((displaySize.second / scaledDensity) * 0.68f).coerceAtLeast(220f).dp
        val showingAllList = showAllApps || searchQuery.isNotBlank()

        Column(
            modifier = modifier
                .width(maxWidthDp)
                .height(maxHeightDp)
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
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                // Windows 11 Search Pill with bottom electric-blue accent underline
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(Win11Palette.InputBg)
                        .border(0.75.dp, Win11Palette.CardBorder, RoundedCornerShape(15.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(30.dp)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = Win11Palette.AccentBlue,
                            modifier = Modifier.size(14.dp)
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Cari aplikasi & pengaturan",
                                    color = Win11Palette.TextMuted,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = Win11Palette.TextPrimary,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Normal
                                ),
                                cursorBrush = SolidColor(Win11Palette.AccentBlue),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Hapus",
                                tint = Win11Palette.TextSecondary,
                                modifier = Modifier
                                    .size(13.dp)
                                    .clickable { searchQuery = "" }
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.92f)
                            .height(1.5.dp)
                            .align(Alignment.BottomCenter)
                            .background(Win11Palette.AccentBlue.copy(alpha = 0.75f))
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Section header: Pinned / Semua + toggle pill
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (showingAllList) "Semua aplikasi" else "Disematkan",
                        color = Win11Palette.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (searchQuery.isBlank()) {
                        Win11SectionToggleChip(
                            label = if (showAllApps) "Kembali" else "Semua",
                            isBack = showAllApps,
                            container = container,
                            onClick = { showAllApps = !showAllApps }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(7.dp))

                if (showingAllList) {
                    // All apps grid (scrollable)
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 56.dp),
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
                                compact = false,
                                isWin11 = true
                            )
                        }
                    }
                } else {
                    // Pinned Apps Grid
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 56.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(bottom = 4.dp)
                    ) {
                        items(win11PinnedGridApps, key = { "w11pin:${it.componentKey}" }) { app ->
                            StartAppTile(
                                app = app,
                                container = container,
                                isPinned = settings.pinnedPackages.contains(app.packageName),
                                compact = true,
                                isWin11 = true
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // Recommended section (authentic Win11 quick cards)
                    Text(
                        text = "Disarankan",
                        color = Win11Palette.TextPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(5.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Win11RecommendedCard(
                            icon = Icons.Rounded.Settings,
                            title = "Settings",
                            subtitle = "Sistem Android",
                            tint = Win11Palette.AccentBlue,
                            hitId = "popup:start:rec_settings",
                            container = container,
                            modifier = Modifier.weight(1f),
                            onClick = { container.openSystemSettings("system") }
                        )
                        Win11RecommendedCard(
                            icon = Icons.Rounded.Build,
                            title = "Daemon",
                            subtitle = if (isDaemonConnected) "Terhubung" else "Setup",
                            tint = statusColor,
                            hitId = "popup:start:rec_daemon",
                            container = container,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (isDaemonConnected) container.openSystemSettings("developer")
                                else container.openSetupWizard()
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Win11RecommendedCard(
                            icon = Icons.Rounded.Palette,
                            title = "Tema",
                            subtitle = "Ganti ke Glass",
                            tint = GlassPalette.PrismViolet,
                            hitId = "popup:start:rec_theme",
                            container = container,
                            modifier = Modifier.weight(1f),
                            onClick = { container.toggleDesktopTheme() }
                        )
                        Win11RecommendedCard(
                            icon = Icons.Rounded.Keyboard,
                            title = "Keyboard",
                            subtitle = if (isKeyboardOpen) "Aktif" else "Virtual",
                            tint = if (isKeyboardOpen) GlassPalette.PrismEmerald else Win11Palette.TextSecondary,
                            hitId = "popup:start:rec_kbd",
                            container = container,
                            modifier = Modifier.weight(1f),
                            onClick = { container.toggleVirtualKeyboard() }
                        )
                    }
                }
            }

            // Darker Windows 11 Start Menu bottom footer bar
            HorizontalDivider(thickness = 0.75.dp, color = Win11Palette.FlyoutBorder)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Win11Palette.FlyoutFooterBg)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // User / DroidDesktop brand profile button -> opens Settings About
                val currentOpenAbout by rememberUpdatedState { container.openSystemSettings("about") }
                var profileCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

                fun registerProfile(coords: LayoutCoordinates) {
                    if (!coords.isAttached) return
                    val pos = coords.positionOnScreen()
                    container.hitTestRegistry.register(
                        OverlayHitTarget(
                            id = "popup:start:profile",
                            rect = PixelRect(
                                pos.x.roundToInt(),
                                pos.y.roundToInt(),
                                (pos.x + coords.size.width).roundToInt(),
                                (pos.y + coords.size.height).roundToInt()
                            ),
                            zLayer = AppContainer.Z_POPUP + 2,
                            hoverContext = HoverContext.CLICKABLE,
                            onClick = { currentOpenAbout() }
                        )
                    )
                }

                LaunchedEffect(hitEpoch, profileCoords) {
                    profileCoords?.let(::registerProfile)
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .onGloballyPositioned { coords ->
                            profileCoords = coords
                            registerProfile(coords)
                        }
                        .clickable { currentOpenAbout() }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF0C1019))
                            .border(0.6.dp, Win11Palette.CardBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_droiddesktop_win11),
                            contentDescription = "DroidDesktop",
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Text(
                        text = "DroidDesktop",
                        color = Win11Palette.TextPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                }

                // Right footer actions: Settings, Keyboard, Power / Clean Exit
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    StartFooterIconButton(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        active = false,
                        isWin11 = true,
                        hitId = "popup:start:settings",
                        container = container,
                        onClick = { container.openSystemSettings("system") }
                    )
                    StartFooterIconButton(
                        icon = Icons.Rounded.Keyboard,
                        contentDescription = "Keyboard",
                        active = isKeyboardOpen,
                        isWin11 = true,
                        hitId = "popup:start:kbd",
                        container = container,
                        onClick = { container.toggleVirtualKeyboard() }
                    )
                    StartFooterIconButton(
                        icon = Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Keluar Launcher",
                        active = false,
                        isWin11 = true,
                        isDestructive = true,
                        hitId = "popup:start:exit",
                        container = container,
                        onClick = { container.requestExitLauncher() }
                    )
                }
            }
        }
        return
    }

    // =========================================================================
    // TEMA 2: LIQUID GLASS START MENU
    // =========================================================================
    val maxWidthDp = 290f.coerceAtMost((displaySize.first / scaledDensity) * 0.90f).coerceAtLeast(208f).dp
    val maxHeightDp = 340f.coerceAtMost((displaySize.second / scaledDensity) * 0.60f).coerceAtLeast(200f).dp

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
                containerCoords = coords
                registerContainer(coords)
            }
            .padding(10.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Compact search bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.65.dp, GlassPalette.GlassBorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = GlassPalette.PrismCyan,
                    modifier = Modifier.size(13.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Cari...",
                            color = GlassPalette.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = GlassPalette.TextPrimary,
                            fontSize = 10.5.sp,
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

            Spacer(modifier = Modifier.height(6.dp))

            if (pinnedApps.isNotEmpty() && searchQuery.isBlank()) {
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
                            isWin11 = false,
                            modifier = Modifier.width(52.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider(thickness = 0.5.dp, color = GlassPalette.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(6.dp))
            }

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
                        compact = false,
                        isWin11 = false
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = GlassPalette.GlassBorderSubtle)
            Spacer(modifier = Modifier.height(6.dp))

            // Compact footer: status dot + Keyboard + Settings + Setup + Exit Launcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val openStatusAction = {
                    if (!isDaemonConnected) {
                        container.openSetupWizard()
                    } else {
                        container.openSystemSettings("developer")
                    }
                }
                val currentOpenStatusAction by rememberUpdatedState(openStatusAction)
                var statusCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

                fun registerStatus(coords: LayoutCoordinates) {
                    if (!coords.isAttached) return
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
                            onClick = { currentOpenStatusAction() }
                        )
                    )
                }

                LaunchedEffect(hitEpoch, statusCoords) {
                    statusCoords?.let(::registerStatus)
                }

                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(statusColor.copy(alpha = 0.16f))
                        .border(
                            0.65.dp,
                            statusColor.copy(alpha = 0.55f),
                            RoundedCornerShape(8.dp)
                        )
                        .onGloballyPositioned { coords ->
                            statusCoords = coords
                            registerStatus(coords)
                        }
                        .clickable { currentOpenStatusAction() },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StartFooterIconButton(
                        icon = Icons.Rounded.Keyboard,
                        contentDescription = "Virtual Keyboard",
                        active = isKeyboardOpen,
                        isWin11 = false,
                        hitId = "popup:start:kbd",
                        container = container,
                        onClick = { container.toggleVirtualKeyboard() }
                    )
                    StartFooterIconButton(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        active = false,
                        isWin11 = false,
                        hitId = "popup:start:settings",
                        container = container,
                        onClick = { container.openSystemSettings("system") }
                    )
                    StartFooterIconButton(
                        icon = Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Keluar Launcher",
                        active = false,
                        isWin11 = false,
                        isDestructive = true,
                        hitId = "popup:start:exit",
                        container = container,
                        onClick = { container.requestExitLauncher() }
                    )
                }
            }
        }
    }
}

@Composable
private fun Win11SectionToggleChip(
    label: String,
    isBack: Boolean,
    container: AppContainer,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerChip(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "popup:start:all_toggle",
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

    LaunchedEffect(hitEpoch, isBack, lastCoords) {
        lastCoords?.let(::registerChip)
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Win11Palette.CardBg)
            .border(0.6.dp, Win11Palette.CardBorder, RoundedCornerShape(4.dp))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerChip(coords)
            }
            .clickable { currentOnClick() }
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (isBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = null,
                tint = Win11Palette.TextPrimary,
                modifier = Modifier.size(12.dp)
            )
        }
        Text(
            text = label,
            color = Win11Palette.TextPrimary,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium
        )
        if (!isBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = Win11Palette.TextPrimary,
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

@Composable
private fun Win11RecommendedCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    hitId: String,
    container: AppContainer,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerCard(coords: LayoutCoordinates) {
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

    LaunchedEffect(hitEpoch, lastCoords) {
        lastCoords?.let(::registerCard)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(0.5.dp, Win11Palette.CardBorder, RoundedCornerShape(6.dp))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerCard(coords)
            }
            .clickable { currentOnClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = tint,
                modifier = Modifier.size(13.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Win11Palette.TextPrimary,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = Win11Palette.TextMuted,
                fontSize = 8.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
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
    isWin11: Boolean,
    modifier: Modifier = Modifier
) {
    val iconBitmap by produceState<Bitmap?>(initialValue = null, key1 = app.componentKey) {
        value = withContext(Dispatchers.IO) {
            container.installedAppsRepository.getAppIcon(app.packageName, app.className)
        }
    }
    var lastCenter by remember { mutableStateOf(0f to 0f) }
    val hitEpoch = LocalHitRefreshEpoch.current
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val hitId = "popup:start:app:${if (compact) "p" else "a"}:${app.componentKey}"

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

    fun registerTile(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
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
                id = hitId,
                rect = rect,
                zLayer = AppContainer.Z_POPUP + 2,
                hoverContext = HoverContext.CLICKABLE,
                onClick = { currentOpenApp() },
                onRightClick = { _, _ -> currentOpenContext() }
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, lastCoords) {
        lastCoords?.let(::registerTile)
    }

    DisposableEffect(hitId) {
        onDispose {
            container.hitTestRegistry.unregister(hitId)
        }
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(if (isWin11) 6.dp else 10.dp))
            .background(if (isWin11) Color.Transparent else Color.White.copy(alpha = 0.04f))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerTile(coords)
            }
            .combinedClickable(
                onClick = { currentOpenApp() },
                onLongClick = { currentOpenContext() }
            )
            .padding(horizontal = 3.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(if (isWin11) 7.dp else 9.dp))
                .background(if (isWin11) Win11Palette.CardBg else GlassPalette.GlassSurface),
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
                    color = if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = app.label,
            color = if (isWin11) Win11Palette.TextPrimary else GlassPalette.TextPrimary,
            fontSize = 8.5.sp,
            lineHeight = 10.sp,
            fontWeight = if (isWin11) FontWeight.Normal else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun StartFooterIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    isWin11: Boolean,
    hitId: String,
    container: AppContainer,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val hitEpoch = LocalHitRefreshEpoch.current
    val currentOnClick by rememberUpdatedState(onClick)
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerButton(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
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
                onClick = { currentOnClick() }
            )
        )
    }

    LaunchedEffect(hitEpoch, isWin11, lastCoords) {
        lastCoords?.let(::registerButton)
    }

    DisposableEffect(hitId) {
        onDispose { container.hitTestRegistry.unregister(hitId) }
    }

    val shape = RoundedCornerShape(if (isWin11) 5.dp else 8.dp)
    val bg = when {
        isDestructive -> (if (isWin11) Win11Palette.CloseRed else GlassPalette.PrismRose).copy(alpha = 0.18f)
        active -> (if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan).copy(alpha = 0.24f)
        isWin11 -> Color.White.copy(alpha = 0.05f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val borderColor = when {
        isDestructive -> (if (isWin11) Win11Palette.CloseRed else GlassPalette.PrismRose).copy(alpha = 0.50f)
        active -> (if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan).copy(alpha = 0.7f)
        isWin11 -> Win11Palette.CardBorder
        else -> GlassPalette.GlassBorderSubtle
    }
    val iconTint = when {
        isDestructive -> if (isWin11) Color(0xFFFF8A96) else GlassPalette.PrismRose
        active -> if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan
        isWin11 -> Win11Palette.TextPrimary
        else -> GlassPalette.TextPrimary
    }

    Box(
        modifier = Modifier
            .size(if (isWin11) 28.dp else 26.dp)
            .clip(shape)
            .background(bg)
            .border(0.65.dp, borderColor, shape)
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerButton(coords)
            }
            .clickable { currentOnClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier.size(14.dp)
        )
    }
}
