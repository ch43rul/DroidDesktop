package com.droiddesktop.launcher.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhonelinkSetup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.ui.theme.GlassPalette

private enum class SetupBadgeState {
    DONE,
    ACTIVE,
    ERROR,
    PENDING,
    NEUTRAL
}

/**
 * Ultra-minimal icon-first Setup dialog: fixed header, scrollable 4×2 circular Liquid Glass
 * action grid with live status badges, single-line status pill, and sticky primary CTA.
 */
@Composable
fun SetupWizardDialog(
    container: AppContainer,
    onDismiss: () -> Unit,
    onRequestNotificationPermission: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val daemonState by container.daemonBridge.connectionState.collectAsState()
    val daemonMessage by container.daemonBridge.statusMessage.collectAsState()
    val devStatus by container.daemonBridge.developerModeStatus.collectAsState()
    val isPaired by container.daemonBridge.isPaired.collectAsState()
    val pairingOverlayOpen by container.isPairingOverlayOpen.collectAsState()
    var refreshNonce by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshNonce++
                container.daemonBridge.start()
                container.daemonBridge.refreshDeveloperModeStatus()
                container.attachOverlaysIfPermitted()
                container.syncOverlayTrackpadAndCursorState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val overlayOk = remember(refreshNonce) { container.isOverlayGranted() }
    val notifOk = remember(refreshNonce) {
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        enabled && granted
    }
    val daemonOk = daemonState == DaemonConnectionState.CONNECTED
    val nullImeActive = remember(refreshNonce, daemonState) { container.isNullImeActive() }
    val nullImeOk = remember(refreshNonce, daemonState) {
        nullImeActive || container.isNullImeEnabled()
    }
    val homeOk = remember(refreshNonce) { container.isDefaultHome() }

    val statusDotColor = when (daemonState) {
        DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
        DaemonConnectionState.PAIRING, DaemonConnectionState.CONNECTING -> GlassPalette.PrismCyan
        DaemonConnectionState.ERROR -> GlassPalette.PrismRose
        DaemonConnectionState.DISCONNECTED ->
            if (overlayOk) GlassPalette.PrismCyan else GlassPalette.PrismAmber
    }
    val statusText = when (daemonState) {
        DaemonConnectionState.CONNECTED -> "Daemon aktif"
        DaemonConnectionState.PAIRING -> "Masukkan 6 digit di bar atas"
        DaemonConnectionState.CONNECTING -> "Menghubungkan daemon..."
        DaemonConnectionState.ERROR -> daemonMessage.ifBlank { "Koneksi gagal" }
        DaemonConnectionState.DISCONNECTED -> when {
            !overlayOk -> "Aktifkan izin Overlay"
            isPaired -> "Ketuk Daemon untuk hubungkan"
            else -> "Ketuk Pairing → bar input atas"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(onClick = onDismiss)
            .navigationBarsPadding()
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .liquidGlass(
                    shaderEngine = container.shaderEngine,
                    cornerRadius = 20.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 0.85.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(20.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.86f))
                .clickable(enabled = false) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Fixed minimal header: "Setup" + close button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Setup",
                    color = GlassPalette.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup",
                    tint = GlassPalette.TextSecondary,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                        .padding(3.dp)
                )
            }

            // Scrollable body for small landscape screens
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Row 1: Overlay, Notif, Pairing, Daemon
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SetupCircleTile(
                        icon = Icons.Rounded.Layers,
                        label = "Overlay",
                        badgeState = if (overlayOk) SetupBadgeState.DONE else SetupBadgeState.PENDING,
                        accent = if (overlayOk) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runCatching {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                                context.startActivity(intent)
                            }
                        }
                    )
                    SetupCircleTile(
                        icon = Icons.Rounded.Notifications,
                        label = "Notif",
                        badgeState = if (notifOk) SetupBadgeState.DONE else SetupBadgeState.PENDING,
                        accent = if (notifOk) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onRequestNotificationPermission()
                            val permGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                                ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) == PackageManager.PERMISSION_GRANTED
                            if (permGranted && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                                runCatching {
                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                }
                            }
                            refreshNonce++
                        }
                    )
                    SetupCircleTile(
                        icon = Icons.Rounded.PhonelinkSetup,
                        label = "Pairing",
                        badgeState = when {
                            daemonOk || isPaired -> SetupBadgeState.DONE
                            daemonState == DaemonConnectionState.PAIRING -> SetupBadgeState.ACTIVE
                            else -> SetupBadgeState.PENDING
                        },
                        accent = when {
                            daemonOk || isPaired -> GlassPalette.PrismEmerald
                            else -> GlassPalette.PrismCyan
                        },
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onRequestNotificationPermission()
                            container.startBuiltInWirelessPairing(context)
                        }
                    )
                    SetupCircleTile(
                        icon = Icons.Rounded.Bolt,
                        label = "Daemon",
                        badgeState = when (daemonState) {
                            DaemonConnectionState.CONNECTED -> SetupBadgeState.DONE
                            DaemonConnectionState.CONNECTING,
                            DaemonConnectionState.PAIRING -> SetupBadgeState.ACTIVE
                            DaemonConnectionState.ERROR -> SetupBadgeState.ERROR
                            DaemonConnectionState.DISCONNECTED -> SetupBadgeState.PENDING
                        },
                        accent = when (daemonState) {
                            DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
                            DaemonConnectionState.ERROR -> GlassPalette.PrismRose
                            else -> GlassPalette.PrismBlue
                        },
                        modifier = Modifier.weight(1f),
                        onClick = { container.daemonBridge.connectAndBootstrapDaemon() }
                    )
                }

                // Row 2: Freeform, Silent, Home, Manual
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SetupCircleTile(
                        icon = Icons.Rounded.GridView,
                        label = "Freeform",
                        badgeState = if (devStatus.isFreeformReady) SetupBadgeState.DONE else SetupBadgeState.PENDING,
                        accent = if (devStatus.isFreeformReady) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (daemonOk) {
                                container.daemonBridge.enableFreeformSettings()
                                container.daemonBridge.refreshDeveloperModeStatus()
                                refreshNonce++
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
                    SetupCircleTile(
                        icon = Icons.Rounded.KeyboardHide,
                        label = "Silent",
                        badgeState = when {
                            nullImeActive -> SetupBadgeState.DONE
                            nullImeOk -> SetupBadgeState.ACTIVE
                            else -> SetupBadgeState.PENDING
                        },
                        accent = if (nullImeOk) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (daemonOk) {
                                container.setSilentKeyboardEnabled(!nullImeActive)
                                refreshNonce++
                            } else {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                            }
                        }
                    )
                    SetupCircleTile(
                        icon = Icons.Rounded.Home,
                        label = "Home",
                        badgeState = if (homeOk) SetupBadgeState.DONE else SetupBadgeState.PENDING,
                        accent = if (homeOk) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            container.onLeavingToHomeSettings()
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_HOME_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    )
                    SetupCircleTile(
                        icon = Icons.Rounded.Dialpad,
                        label = "Manual",
                        badgeState = if (pairingOverlayOpen) SetupBadgeState.ACTIVE else SetupBadgeState.NEUTRAL,
                        accent = GlassPalette.PrismViolet,
                        modifier = Modifier.weight(1f),
                        onClick = { container.floatingPairingOverlay.show(startExpanded = true, manualMode = true) }
                    )
                }

                // Single-line live status pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(statusDotColor.copy(alpha = 0.12f))
                        .border(0.6.dp, statusDotColor.copy(alpha = 0.42f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                    Text(
                        text = statusText,
                        color = GlassPalette.TextPrimary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Sticky bottom primary button
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (overlayOk) GlassPalette.PrismCyan.copy(alpha = 0.30f)
                        else GlassPalette.PrismAmber.copy(alpha = 0.22f)
                    )
                    .border(
                        0.85.dp,
                        if (overlayOk) GlassPalette.PrismCyan.copy(alpha = 0.80f)
                        else GlassPalette.PrismAmber.copy(alpha = 0.65f),
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (overlayOk) "Masuk" else "Lanjut",
                    color = GlassPalette.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SetupCircleTile(
    icon: ImageVector,
    label: String,
    badgeState: SetupBadgeState,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isHighlighted = badgeState == SetupBadgeState.DONE ||
        badgeState == SetupBadgeState.ACTIVE ||
        badgeState == SetupBadgeState.ERROR
    val circleAccent = when (badgeState) {
        SetupBadgeState.DONE -> GlassPalette.PrismEmerald
        SetupBadgeState.ERROR -> GlassPalette.PrismRose
        SetupBadgeState.ACTIVE -> accent
        SetupBadgeState.PENDING, SetupBadgeState.NEUTRAL -> accent
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(modifier = Modifier.size(42.dp)) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape)
                    .background(
                        if (isHighlighted) circleAccent.copy(alpha = 0.24f)
                        else Color.White.copy(alpha = 0.07f)
                    )
                    .border(
                        width = if (isHighlighted) 0.9.dp else 0.65.dp,
                        color = if (isHighlighted) circleAccent.copy(alpha = 0.78f)
                        else GlassPalette.GlassBorderSubtle,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (isHighlighted) circleAccent else GlassPalette.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (badgeState != SetupBadgeState.NEUTRAL) {
                val badgeColor = when (badgeState) {
                    SetupBadgeState.DONE -> GlassPalette.PrismEmerald
                    SetupBadgeState.ACTIVE -> GlassPalette.PrismCyan
                    SetupBadgeState.ERROR -> GlassPalette.PrismRose
                    SetupBadgeState.PENDING -> GlassPalette.PrismAmber
                    SetupBadgeState.NEUTRAL -> Color.Transparent
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(if (badgeState == SetupBadgeState.DONE) 13.dp else 8.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                        .border(1.dp, GlassPalette.DeepObsidian, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (badgeState == SetupBadgeState.DONE) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = GlassPalette.DeepObsidian,
                            modifier = Modifier.size(8.5.dp)
                        )
                    }
                }
            }
        }

        Text(
            text = label,
            color = if (isHighlighted) GlassPalette.TextPrimary else GlassPalette.TextSecondary,
            fontSize = 8.5.sp,
            fontWeight = if (isHighlighted) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
