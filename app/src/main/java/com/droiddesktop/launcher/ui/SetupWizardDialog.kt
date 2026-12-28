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
import androidx.compose.foundation.layout.Spacer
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.daemon.DaemonConnectionState
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.ui.theme.GlassPalette

/**
 * Clean 3-step zero-Shizuku / zero-Accessibility onboarding dialog with a fixed header,
 * scrollable body, and sticky bottom CTA button (never overlapped because the floating
 * taskbar is hidden while this wizard is visible).
 */
@Composable
fun SetupWizardDialog(
    container: AppContainer,
    onDismiss: () -> Unit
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
    val daemonOk = daemonState == DaemonConnectionState.CONNECTED
    val nullImeActive = remember(refreshNonce, daemonState) { container.isNullImeActive() }
    val nullImeOk = remember(refreshNonce, daemonState) {
        nullImeActive || container.isNullImeEnabled()
    }
    val homeOk = remember(refreshNonce) { container.isDefaultHome() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.58f))
            .clickable(onClick = onDismiss)
            .navigationBarsPadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .heightIn(max = 680.dp)
                .fillMaxWidth()
                .liquidGlass(
                    shaderEngine = container.shaderEngine,
                    cornerRadius = 24.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 1.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(24.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.84f))
                .clickable(enabled = false) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Fixed Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "Setup DroidDesktop v0.2",
                        color = GlassPalette.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "100% legal tanpa Shizuku & tanpa Aksesibilitas — bebas blokir Setelan Terbatas.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup",
                    tint = GlassPalette.TextSecondary,
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onDismiss)
                        .padding(2.dp)
                )
            }

            // Scrollable Middle Steps
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Langkah 1: Izin Overlay (Wajib)
                WizardStepCard(
                    stepNumber = 1,
                    title = "Izin Overlay (Wajib)",
                    isDone = overlayOk
                ) {
                    Text(
                        text = "Untuk Taskbar 95%, kursor & trackpad CanvaLite, Virtual Keyboard 100%, dan Floating Pairing Card.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 11.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        WizardActionButton(
                            label = if (overlayOk) "Aktif" else "Izinkan Overlay",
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

                // Langkah 2: Developer Mode & Wireless Debugging Bawaan
                WizardStepCard(
                    stepNumber = 2,
                    title = "Developer Mode & Wireless Debugging Bawaan",
                    isDone = daemonOk
                ) {
                    Text(
                        text = when (daemonState) {
                            DaemonConnectionState.CONNECTED ->
                                "Daemon UID 2000 aktif — auto-tiling freeform, klik kiri/kanan, scroll & Silent Keyboard siap."
                            DaemonConnectionState.PAIRING ->
                                "Menunggu kode pairing Wireless Debugging — masukkan 6 digit di Floating Pairing Card."
                            DaemonConnectionState.CONNECTING ->
                                "Menghubungkan ke Wireless Debugging & menjalankan daemon lokal..."
                            DaemonConnectionState.ERROR ->
                                daemonMessage.ifBlank { "Koneksi daemon gagal — pastikan Wireless Debugging aktif." }
                            DaemonConnectionState.DISCONNECTED ->
                                if (isPaired) {
                                    "Sudah dipasangkan. Aktifkan Wireless Debugging lalu ketuk Hubungkan Daemon."
                                } else {
                                    "Pairing langsung dari DroidDesktop menggunakan Wireless Debugging bawaan Android."
                                }
                        },
                        color = GlassPalette.TextSecondary,
                        fontSize = 11.sp
                    )

                    // Live Status Chips
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LiveStatusChip(
                            label = "Opsi Pengembang",
                            active = devStatus.developerOptionsEnabled,
                            modifier = Modifier.weight(1f)
                        )
                        LiveStatusChip(
                            label = "Freeform & Resize",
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

                    if (daemonMessage.isNotBlank() && daemonState != DaemonConnectionState.ERROR) {
                        Text(
                            text = daemonMessage,
                            color = GlassPalette.TextMuted,
                            fontSize = 10.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Primary pairing button
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (daemonOk) GlassPalette.PrismEmerald.copy(alpha = 0.22f)
                                else GlassPalette.PrismCyan.copy(alpha = 0.26f)
                            )
                            .border(
                                0.9.dp,
                                if (daemonOk) GlassPalette.PrismEmerald.copy(alpha = 0.65f)
                                else GlassPalette.PrismCyan.copy(alpha = 0.78f),
                                RoundedCornerShape(12.dp)
                            )
                            .clickable { container.startBuiltInWirelessPairing(context) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Pairing Otomatis (Tanpa Shizuku)",
                            color = GlassPalette.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Secondary & Tertiary actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WizardActionButton(
                            label = "Hubungkan Daemon",
                            accent = GlassPalette.PrismBlue,
                            modifier = Modifier.weight(1f),
                            onClick = { container.daemonBridge.connectAndBootstrapDaemon() }
                        )
                        WizardActionButton(
                            label = "Opsi Pengembang",
                            accent = GlassPalette.PrismViolet,
                            modifier = Modifier.weight(1f),
                            onClick = { openDeveloperSettings(context) }
                        )
                    }
                }

                // Langkah 3: Silent Keyboard (Null IME) & Home Launcher
                WizardStepCard(
                    stepNumber = 3,
                    title = "Silent Keyboard (Null IME) & Home Launcher",
                    isDone = nullImeOk && homeOk
                ) {
                    Text(
                        text = "Cegah keyboard HP muncul otomatis (pakai OSK 100% dari Control Panel) & jadikan DroidDesktop launcher utama.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 11.sp
                    )
                    SubStepRow(
                        label = "Silent Keyboard (Null IME)",
                        isDone = nullImeOk,
                        actionLabel = when {
                            nullImeActive -> "Aktif"
                            daemonOk -> "Aktifkan Otomatis"
                            nullImeOk -> "Pilih IME"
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
                        label = "Home Launcher Default",
                        isDone = homeOk,
                        actionLabel = if (homeOk) "Default" else "Atur Home",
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

            // Sticky Pinned Bottom Footer Button (never overlapped by Taskbar)
            HorizontalDivider(thickness = 0.5.dp, color = GlassPalette.GlassBorderSubtle)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (overlayOk) GlassPalette.PrismCyan.copy(alpha = 0.30f)
                            else GlassPalette.PrismAmber.copy(alpha = 0.22f)
                        )
                        .border(
                            1.dp,
                            if (overlayOk) GlassPalette.PrismCyan.copy(alpha = 0.80f)
                            else GlassPalette.PrismAmber.copy(alpha = 0.65f),
                            RoundedCornerShape(14.dp)
                        )
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (overlayOk) "Masuk ke Desktop" else "Lanjut ke Desktop",
                        color = GlassPalette.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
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
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (isDone) GlassPalette.PrismEmerald.copy(alpha = 0.09f)
                else Color.White.copy(alpha = 0.05f)
            )
            .border(
                0.75.dp,
                if (isDone) GlassPalette.PrismEmerald.copy(alpha = 0.45f)
                else GlassPalette.GlassBorderSubtle,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isDone) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (isDone) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = "Langkah $stepNumber: $title",
                color = GlassPalette.TextPrimary,
                fontSize = 12.5.sp,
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
            .clip(RoundedCornerShape(9.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(0.7.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(9.dp))
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 9.5.sp,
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
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (isDone) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (isDone) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            color = GlassPalette.TextPrimary,
            fontSize = 11.sp,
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
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = 0.20f))
            .border(0.75.dp, accent.copy(alpha = 0.60f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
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
