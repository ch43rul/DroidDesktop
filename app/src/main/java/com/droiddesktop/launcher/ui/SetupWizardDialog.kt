package com.droiddesktop.launcher.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.shizuku.ShizukuConnectionState
import com.droiddesktop.launcher.ui.theme.GlassPalette

/**
 * Guided 5-step Liquid Glass onboarding dialog prioritizing the 100% legal
 * Overlay + Shizuku flow (never blocked by Android Restricted Settings), with
 * Accessibility Service clearly marked optional plus an official App Info shortcut.
 */
@Composable
fun SetupWizardDialog(
    container: AppContainer,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val shizukuState by container.shizukuBridge.connectionState.collectAsState()
    var refreshNonce by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshNonce++
                container.shizukuBridge.start()
                container.attachOverlaysIfPermitted()
                container.syncOverlayTrackpadAndCursorState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val overlayOk = remember(refreshNonce) { container.isOverlayGranted() }
    val shizukuOk = shizukuState == ShizukuConnectionState.CONNECTED
    val nullImeOk = remember(refreshNonce, shizukuState) {
        container.isNullImeActive() || container.isNullImeEnabled()
    }
    val homeOk = remember(refreshNonce) { container.isDefaultHome() }
    val accessibilityOk = remember(refreshNonce) { container.isAccessibilityEnabled() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(onClick = onDismiss)
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .heightIn(max = 660.dp)
                .fillMaxWidth()
                .liquidGlass(
                    shaderEngine = container.shaderEngine,
                    cornerRadius = 24.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 1.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(24.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.78f))
                .clickable(enabled = false) {}
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Setup DroidDesktop",
                        color = GlassPalette.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Cukup aktifkan Langkah 1 & 2 (Overlay + Shizuku) — 100% legal tanpa terblokir Setelan Terbatas.",
                        color = GlassPalette.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup",
                    tint = GlassPalette.TextSecondary,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .clickable(onClick = onDismiss)
                )
            }

            WizardStepRow(
                stepNumber = 1,
                title = "Izin Overlay (Wajib)",
                description = "Untuk taskbar 95%, kursor & trackpad XFCE invisible, titlebar, Virtual Keyboard 100%, dan Genie Effect. Tidak diblokir Setelan Terbatas.",
                isDone = overlayOk,
                actionLabel = if (overlayOk) "Aktif" else "Izinkan",
                onAction = {
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                        context.startActivity(intent)
                    }
                }
            )

            WizardStepRow(
                stepNumber = 2,
                title = "Shizuku (Wajib untuk Auto-Tiling & Klik App Lain)",
                description = when (shizukuState) {
                    ShizukuConnectionState.CONNECTED -> "Terhubung (UID 2000 shell aktif) — auto-tiling, klik kiri/kanan, scroll & task sync berjalan."
                    ShizukuConnectionState.BINDER_READY_NO_PERMISSION -> "Shizuku berjalan — ketuk Izinkan untuk memberikan akses."
                    ShizukuConnectionState.PERMISSION_DENIED -> "Izin Shizuku ditolak — ubah izin di aplikasi Shizuku."
                    ShizukuConnectionState.CONNECTING -> "Menghubungkan ke service privileged..."
                    ShizukuConnectionState.DISCONNECTED -> "Jalankan Shizuku via Wireless Debugging (tanpa root & tanpa Setelan Terbatas)."
                },
                isDone = shizukuOk,
                actionLabel = when {
                    shizukuOk -> "Terhubung"
                    shizukuState == ShizukuConnectionState.BINDER_READY_NO_PERMISSION -> "Izinkan"
                    else -> "Buka Shizuku"
                },
                onAction = {
                    if (shizukuState == ShizukuConnectionState.BINDER_READY_NO_PERMISSION) {
                        container.shizukuBridge.requestPermission()
                    } else {
                        val launchShizuku = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                        if (launchShizuku != null) {
                            launchShizuku.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(launchShizuku) }
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    }
                }
            )

            WizardStepRow(
                stepNumber = 3,
                title = "Built-in Silent Keyboard (Null IME)",
                description = "Mencegah keyboard bawaan HP muncul otomatis — pakai Virtual Keyboard Full 100% dari Control Panel.",
                isDone = nullImeOk,
                actionLabel = when {
                    container.isNullImeActive() -> "Aktif"
                    shizukuOk -> "Aktifkan Otomatis"
                    nullImeOk -> "Pilih"
                    else -> "Buka IME"
                },
                onAction = {
                    if (shizukuOk) {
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

            WizardStepRow(
                stepNumber = 4,
                title = "Jadikan Home Launcher Default",
                description = "Opsional/direkomendasikan agar tombol Home selalu kembali ke DroidDesktop.",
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

            WizardStepRow(
                stepNumber = 5,
                title = "Accessibility Service (Opsional — Continuous Drag)",
                description = "DroidDesktop SUDAH berjalan penuh hanya dengan Langkah 1 + 2 (Overlay + Shizuku). " +
                    "Aktifkan ini hanya bila ingin continuous cross-app drag. Jika muncul \"Setelan Terbatas\", " +
                    "ketuk Info Aplikasi → menu ⋮ kanan atas (atau gulir ke bawah di Android 15+/HiOS/XOS) → Izinkan setelan terbatas.",
                isDone = accessibilityOk,
                actionLabel = if (accessibilityOk) "Aktif" else "Buka Aksesibilitas",
                secondaryActionLabel = if (accessibilityOk) null else "Info Aplikasi (Buka Setelan Terbatas)",
                onSecondaryAction = {
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                        context.startActivity(intent)
                    }
                },
                onAction = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    }
                }
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassPalette.PrismCyan.copy(alpha = 0.28f))
                        .border(1.dp, GlassPalette.PrismCyan.copy(alpha = 0.78f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = if (overlayOk && shizukuOk) "Masuk ke Desktop" else "Lanjut ke Desktop",
                        color = GlassPalette.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardStepRow(
    stepNumber: Int,
    title: String,
    description: String,
    isDone: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null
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
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isDone) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (isDone) GlassPalette.PrismEmerald else GlassPalette.TextMuted,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "$stepNumber. $title",
                    color = GlassPalette.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = description,
                    color = GlassPalette.TextSecondary,
                    fontSize = 11.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isDone) GlassPalette.PrismEmerald.copy(alpha = 0.18f)
                        else GlassPalette.PrismCyan.copy(alpha = 0.22f)
                    )
                    .border(
                        0.75.dp,
                        if (isDone) GlassPalette.PrismEmerald.copy(alpha = 0.5f)
                        else GlassPalette.PrismCyan.copy(alpha = 0.65f),
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    text = actionLabel,
                    color = GlassPalette.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (secondaryActionLabel != null && onSecondaryAction != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.End)
                    .clip(RoundedCornerShape(10.dp))
                    .background(GlassPalette.PrismAmber.copy(alpha = 0.16f))
                    .border(0.75.dp, GlassPalette.PrismAmber.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onSecondaryAction)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = secondaryActionLabel,
                    color = GlassPalette.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
