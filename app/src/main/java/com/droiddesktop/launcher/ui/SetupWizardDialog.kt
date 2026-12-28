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
 * Guided 5-step Liquid Glass onboarding dialog covering Overlay permission, Accessibility Service,
 * Shizuku Wireless Debugging, Built-in Null IME, and Default Home Launcher selection.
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
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val overlayOk = remember(refreshNonce) { container.isOverlayGranted() }
    val accessibilityOk = remember(refreshNonce) { container.isAccessibilityEnabled() }
    val shizukuOk = shizukuState == ShizukuConnectionState.CONNECTED
    val nullImeOk = remember(refreshNonce, shizukuState) {
        container.isNullImeActive() || container.isNullImeEnabled()
    }
    val homeOk = remember(refreshNonce) { container.isDefaultHome() }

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
                .heightIn(max = 640.dp)
                .fillMaxWidth()
                .liquidGlass(
                    shaderEngine = container.shaderEngine,
                    cornerRadius = 24.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 1.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(24.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.72f))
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
                        text = "Aktifkan 5 komponen agar auto-tiling, trackpad XFCE & Liquid Glass optimal.",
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
                title = "Izin Overlay (Taskbar & Window Chrome)",
                description = "Diperlukan untuk taskbar 95%, titlebar, Virtual Keyboard 100%, dan Genie overlay.",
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
                title = "Accessibility Service (Trackpad XFCE)",
                description = "Mengaktifkan trackpad layar penuh invisible, klik kanan tahan 0.5 detik, dan fallback gesture.",
                isDone = accessibilityOk,
                actionLabel = if (accessibilityOk) "Aktif" else "Buka Pengaturan",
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

            WizardStepRow(
                stepNumber = 3,
                title = "Shizuku (Freeform Multi-Window & Cursor)",
                description = when (shizukuState) {
                    ShizukuConnectionState.CONNECTED -> "Terhubung (UID 2000 shell aktif)."
                    ShizukuConnectionState.BINDER_READY_NO_PERMISSION -> "Shizuku berjalan — ketuk Izinkan untuk akses."
                    ShizukuConnectionState.PERMISSION_DENIED -> "Izin Shizuku ditolak — ubah di aplikasi Shizuku."
                    ShizukuConnectionState.CONNECTING -> "Menghubungkan ke service privileged..."
                    ShizukuConnectionState.DISCONNECTED -> "Jalankan Shizuku via Wireless Debugging (opsional; mode Fallback tetap aktif)."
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
                stepNumber = 4,
                title = "Built-in Silent Keyboard (Null IME)",
                description = "Mencegah keyboard bawaan HP muncul otomatis — gunakan Virtual Keyboard 100% dari Control Panel.",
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
                stepNumber = 5,
                title = "Jadikan Home Launcher Default",
                description = "Menjadikan DroidDesktop sebagai desktop utama saat menekan tombol Home.",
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
                        text = if (overlayOk && accessibilityOk) "Masuk ke Desktop" else "Lanjut ke Desktop (Fallback)",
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
    onAction: () -> Unit
) {
    Row(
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
}
