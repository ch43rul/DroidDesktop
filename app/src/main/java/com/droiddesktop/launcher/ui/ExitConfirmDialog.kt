package com.droiddesktop.launcher.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.R
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
import com.droiddesktop.launcher.ui.theme.GlassPalette
import com.droiddesktop.launcher.ui.theme.Win11Palette

/**
 * Confirmation dialog shown when the user taps the dedicated "Keluar Launcher" button.
 * Reassures the user that all DroidDesktop system overrides (DPI, multi-window/freeform flags,
 * animations, nav bar, keyboard IME, overlays) are cleanly reset before switching back to the
 * stock OEM launcher (e.g. XOS Launcher).
 */
@Composable
fun ExitConfirmDialog(
    container: AppContainer,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val isExiting by container.isCleanExitInProgress.collectAsState()
    val isWin11 = settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11

    val oemLauncherName = remember { container.resolveOemHomeLauncherLabel() }
    val isCurrentlyDefaultHome = remember { container.isDefaultHome() }
    var alsoOpenHomePicker by remember { mutableStateOf(false) }

    val cardRadius = if (isWin11) 10.dp else 18.dp
    val accent = if (isWin11) Win11Palette.AccentBlue else GlassPalette.PrismCyan
    val cardBg = if (isWin11) Win11Palette.FlyoutBg else GlassPalette.DeepObsidian.copy(alpha = 0.88f)
    val cardBorder = if (isWin11) Win11Palette.FlyoutBorder else GlassPalette.GlassBorderHighlight.copy(alpha = 0.45f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(enabled = !isExiting) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(min = 260.dp, max = 360.dp)
                .then(
                    if (isWin11) {
                        Modifier
                            .clip(RoundedCornerShape(cardRadius))
                            .background(cardBg)
                            .border(1.dp, cardBorder, RoundedCornerShape(cardRadius))
                    } else {
                        Modifier
                            .liquidGlass(
                                shaderEngine = container.shaderEngine,
                                cornerRadius = cardRadius,
                                tintColor = GlassPalette.GlassSurfaceElevated,
                                borderWidth = 0.9.dp,
                                elevationShadow = true
                            )
                            .clip(RoundedCornerShape(cardRadius))
                            .background(cardBg)
                    }
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Branded Header with DroidDesktop Logo
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(if (isWin11) 8.dp else 10.dp))
                        .background(Color(0xFF0C1019))
                        .border(0.8.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(if (isWin11) 8.dp else 10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(
                            id = if (isWin11) R.drawable.ic_droiddesktop_win11 else R.drawable.ic_droiddesktop_glass
                        ),
                        contentDescription = "DroidDesktop",
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Keluar dari DroidDesktop?",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Pindah bersih ke $oemLauncherName",
                        color = if (isWin11) Win11Palette.TextSecondary else GlassPalette.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Reset summary box
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                ExitChecklistRow("Reset DPI & skala tampilan ke bawaan", accent)
                ExitChecklistRow("Matikan freeform & popup multi-window", accent)
                ExitChecklistRow("Pulihkan keyboard, animasi & navigasi", accent)
                ExitChecklistRow("Tutup semua overlay & taskbar desktop", accent)
            }

            if (isCurrentlyDefaultHome) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isExiting) { alsoOpenHomePicker = !alsoOpenHomePicker }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Checkbox(
                        checked = alsoOpenHomePicker,
                        onCheckedChange = { if (!isExiting) alsoOpenHomePicker = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = accent,
                            uncheckedColor = Color.White.copy(alpha = 0.45f),
                            checkmarkColor = Color(0xFF04131E)
                        ),
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Buka pengaturan Default Launcher",
                        color = if (isWin11) Win11Palette.TextSecondary else GlassPalette.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(if (isWin11) 6.dp else 10.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(if (isWin11) 6.dp else 10.dp))
                        .clickable(enabled = !isExiting) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Batal",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1.35f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(if (isWin11) 6.dp else 10.dp))
                        .background(if (isWin11) Win11Palette.CloseRed else GlassPalette.PrismRose)
                        .clickable(enabled = !isExiting) {
                            container.confirmCleanExitToSystemLauncher(
                                context = context,
                                openHomeSettingsAfter = alsoOpenHomePicker
                            )
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                ) {
                    if (isExiting) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Mereset...",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Keluar",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExitChecklistRow(text: String, accent: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(12.dp)
        )
        Text(
            text = text,
            color = Color(0xFFE6EDF5),
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
