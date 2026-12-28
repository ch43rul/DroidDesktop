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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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

/**
 * Compact 3-step zero-Shizuku / zero-Accessibility onboarding dialog with a fixed header,
 * scrollable body, notification status chip, and sticky bottom CTA button.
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
                .widthIn(max = 380.dp)
                .heightIn(max = 580.dp)
                .fillMaxWidth()
                .liquidGlass(
                    shaderEngine = container.shaderEngine,
                    cornerRadius = 16.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 0.85.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(16.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.86f))
                .clickable(enabled = false) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            // Fixed Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Setup DroidDesktop",
                        color = GlassPalette.TextPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tanpa Shizuku & tanpa Aksesibilitas.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 10.sp
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup",
                    tint = GlassPalette.TextSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onDismiss)
                        .padding(2.dp)
                )
            }

            // Scrollable Middle Steps
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Step 1: Overlay
                WizardStepCard(
                    stepNumber = 1,
                    title = "Izin Overlay",
                    isDone = overlayOk
                ) {
                    Text(
                        text = "Untuk taskbar, kursor mouse, dan keyboard mengambang.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 10.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        WizardActionButton(
                            label = if (overlayOk) "Aktif" else "Izinkan",
                            accent = if (overlayOk) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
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
                    }
                }

                // Step 2: Wireless Debugging & Daemon
                WizardStepCard(
                    stepNumber = 2,
                    title = "Wireless Debugging & Daemon",
                    isDone = daemonOk
                ) {
                    Text(
                        text = when (daemonState) {
                            DaemonConnectionState.CONNECTED -> "Daemon UID 2000 siap digunakan."
                            DaemonConnectionState.PAIRING -> "Masukkan 6 digit kode di notifikasi atas."
                            DaemonConnectionState.CONNECTING -> "Menghubungkan daemon lokal..."
                            DaemonConnectionState.ERROR -> daemonMessage.ifBlank { "Koneksi gagal." }
                            DaemonConnectionState.DISCONNECTED ->
                                if (isPaired) "Aktifkan Wireless Debugging lalu ketuk Hubungkan."
                                else "Pairing lewat notifikasi atas tanpa menutup Setelan."
                        },
                        color = GlassPalette.TextSecondary,
                        fontSize = 10.sp
                    )

                    // 2x2 Live Status Chips
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            LiveStatusChip(
                                label = "Opsi Pengembang",
                                active = devStatus.developerOptionsEnabled,
                                modifier = Modifier.weight(1f)
                            )
                            LiveStatusChip(
                                label = "Notifikasi",
                                active = notifOk,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            LiveStatusChip(
                                label = "Freeform",
                                active = devStatus.isFreeformReady,
                                modifier = Modifier.weight(1f)
                            )
                            LiveStatusChip(
                                label = "Daemon UID 2000",
                                active = daemonOk,
                                accentOverride = if (daemonState == DaemonConnectionState.CONNECTING ||
                                    daemonState == DaemonConnectionState.PAIRING
                                ) {
                                    GlassPalette.PrismCyan
                                } else {
                                    null
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Primary pairing button
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (daemonOk) GlassPalette.PrismEmerald.copy(alpha = 0.22f)
                                else GlassPalette.PrismCyan.copy(alpha = 0.26f)
                            )
                            .border(
                                0.8.dp,
                                if (daemonOk) GlassPalette.PrismEmerald.copy(alpha = 0.65f)
                                else GlassPalette.PrismCyan.copy(alpha = 0.78f),
                                RoundedCornerShape(9.dp)
                            )
                            .clickable {
                                onRequestNotificationPermission()
                                container.startBuiltInWirelessPairing(context)
                            }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Pairing Otomatis (Notif Atas)",
                            color = GlassPalette.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Secondary actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        WizardActionButton(
                            label = "Hubungkan",
                            accent = GlassPalette.PrismBlue,
                            modifier = Modifier.weight(1f),
                            onClick = { container.daemonBridge.connectAndBootstrapDaemon() }
                        )
                        WizardActionButton(
                            label = "Input Manual",
                            accent = GlassPalette.PrismViolet,
                            modifier = Modifier.weight(1f),
                            onClick = { container.floatingPairingOverlay.show() }
                        )
                    }
                }

                // Step 3: Silent IME & Home
                WizardStepCard(
                    stepNumber = 3,
                    title = "Silent Keyboard & Home",
                    isDone = nullImeOk && homeOk
                ) {
                    Text(
                        text = "Sembunyikan keyboard sistem & atur launcher default.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 10.sp
                    )
                    SubStepRow(
                        label = "Silent IME",
                        isDone = nullImeOk,
                        actionLabel = when {
                            nullImeActive -> "Aktif"
                            daemonOk -> "Aktifkan"
                            else -> "Buka IME"
                        },
                        onAction = {
                            if (daemonOk) {
                                container.applyNullImeIfPossible()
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
                    SubStepRow(
                        label = "Home Launcher",
                        isDone = homeOk,
                        actionLabel = if (homeOk) "Default" else "Atur",
                        onAction = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_HOME_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    )
                }
            }

            // Sticky bottom CTA button
            HorizontalDivider(thickness = 0.5.dp, color = GlassPalette.GlassBorderSubtle)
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
                    text = if (overlayOk) "Masuk Desktop" else "Lanjut",
                    color = GlassPalette.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun WizardStepCard(
    stepNumber: Int,
    title: String,
    isDone: Boolean,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isDone) GlassPalette.PrismEmerald.copy(alpha = 0.09f)
                else Color.White.copy(alpha = 0.05f)
            )
            .border(
                0.65.dp,
                if (isDone) GlassPalette.PrismEmerald.copy(alpha = 0.45f)
                else GlassPalette.GlassBorderSubtle,
                RoundedCornerShape(12.dp)
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = if (isDone) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (isDone) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = "$stepNumber. $title",
                color = GlassPalette.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
        content()
    }
}

@Composable
private fun LiveStatusChip(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    accentOverride: Color? = null
) {
    val accent = accentOverride ?: if (active) GlassPalette.PrismEmerald else GlassPalette.PrismAmber
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(0.6.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SubStepRow(
    label: String,
    isDone: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = if (isDone) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (isDone) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        WizardActionButton(
            label = actionLabel,
            accent = if (isDone) GlassPalette.PrismEmerald else GlassPalette.PrismCyan,
            onClick = onAction
        )
    }
}

@Composable
private fun WizardActionButton(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.20f))
            .border(0.65.dp, accent.copy(alpha = 0.60f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
