package com.droiddesktop.launcher.daemon

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droiddesktop.launcher.shader.applyCrossWindowBlur
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.ui.OverlayLifecycleOwner
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlin.math.roundToInt

/**
 * Compact draggable Liquid Glass `TYPE_APPLICATION_OVERLAY` card letting users type
 * their Wireless Debugging port (or auto-filled mDNS port) and 6-digit pairing code
 * directly over Android's Settings screen.
 */
class FloatingPairingOverlay(
    private val context: Context,
    private val daemonBridge: LocalShellDaemonBridge,
    private val onVisibilityChanged: ((Boolean) -> Unit)? = null
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var hasCustomPosition = false
    private var savedX = 0
    private var savedY = 0

    @Volatile
    private var visible = false

    val isVisible: Boolean
        get() = visible

    fun show() {
        runOnMain {
            if (visible) return@runOnMain
            daemonBridge.discovery.startDiscovery()
            attachOverlay()
        }
    }

    fun hide() {
        runOnMain {
            if (!visible) return@runOnMain
            detachOverlay()
        }
    }

    fun destroy() {
        runOnMain {
            detachOverlay()
        }
    }

    private fun attachOverlay() {
        val density = context.resources.displayMetrics.density
        val (screenW, screenH) = currentScreenSize()
        val cardWidthPx = ((CARD_WIDTH_DP * density).roundToInt())
            .coerceAtMost((screenW - (SIDE_MARGIN_DP * density).roundToInt()).coerceAtLeast(240))
        val defaultX = ((screenW - cardWidthPx) / 2).coerceAtLeast(0)
        val defaultY = (TOP_OFFSET_DP * density).roundToInt().coerceAtMost((screenH / 3).coerceAtLeast(0))

        val startX = if (hasCustomPosition) {
            savedX.coerceIn(0, (screenW - cardWidthPx).coerceAtLeast(0))
        } else {
            defaultX
        }
        val startY = if (hasCustomPosition) {
            savedY.coerceIn(0, (screenH - (MIN_CARD_HEIGHT_DP * density).roundToInt()).coerceAtLeast(0))
        } else {
            defaultY
        }

        // Focusable only while visible so users can type port/6-digit code, while
        // FLAG_NOT_TOUCH_MODAL keeps Wireless Debugging buttons behind the card tappable.
        val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        val params = WindowManager.LayoutParams(
            cardWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            title = "DroidDesktopPairingOverlay"
            applyCrossWindowBlur(this, BLUR_BEHIND_RADIUS_PX)
        }

        val owner = OverlayLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                DroidDesktopTheme {
                    FloatingPairingCard(
                        daemonBridge = daemonBridge,
                        onDragDelta = { dx, dy -> moveBy(dx, dy) },
                        onClose = { hide() }
                    )
                }
            }
        }

        owner.attachTo(view)

        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)

        if (!added) {
            owner.destroy()
            return
        }

        lifecycleOwner = owner
        composeView = view
        layoutParams = params
        visible = true
        onVisibilityChanged?.invoke(true)
    }

    private fun detachOverlay() {
        val view = composeView
        val owner = lifecycleOwner
        composeView = null
        lifecycleOwner = null
        layoutParams = null

        if (view != null) {
            runCatching { windowManager.removeViewImmediate(view) }
        }
        owner?.destroy()

        val wasVisible = visible
        visible = false
        if (wasVisible) {
            onVisibilityChanged?.invoke(false)
        }
    }

    private fun moveBy(dx: Float, dy: Float) {
        val params = layoutParams ?: return
        val view = composeView ?: return
        val (screenW, screenH) = currentScreenSize()
        val viewH = view.height.takeIf { it > 0 } ?: (MIN_CARD_HEIGHT_DP * context.resources.displayMetrics.density).roundToInt()

        params.x = (params.x + dx.roundToInt()).coerceIn(0, (screenW - params.width).coerceAtLeast(0))
        params.y = (params.y + dy.roundToInt()).coerceIn(0, (screenH - viewH).coerceAtLeast(0))
        savedX = params.x
        savedY = params.y
        hasCustomPosition = true
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        val bounds = runCatching { windowManager.currentWindowMetrics.bounds }.getOrNull()
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            return bounds.width() to bounds.height()
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(320) to dm.heightPixels.coerceAtLeast(320)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val CARD_WIDTH_DP = 310f
        const val SIDE_MARGIN_DP = 24f
        const val TOP_OFFSET_DP = 44f
        const val MIN_CARD_HEIGHT_DP = 220f
        const val BLUR_BEHIND_RADIUS_PX = 24
    }
}

@Composable
private fun FloatingPairingCard(
    daemonBridge: LocalShellDaemonBridge,
    onDragDelta: (Float, Float) -> Unit,
    onClose: () -> Unit
) {
    val pairingEndpoint by daemonBridge.discovery.pairingEndpoint.collectAsState()
    val connectionState by daemonBridge.connectionState.collectAsState()
    val statusMessage by daemonBridge.statusMessage.collectAsState()

    var portText by remember { mutableStateOf(pairingEndpoint?.port?.toString().orEmpty()) }
    var portEditedManually by remember { mutableStateOf(false) }
    var codeText by remember { mutableStateOf("") }

    LaunchedEffect(pairingEndpoint?.port) {
        val discoveredPort = pairingEndpoint?.port
        if (!portEditedManually && discoveredPort != null) {
            portText = discoveredPort.toString()
        }
    }

    val isBusy = connectionState == DaemonConnectionState.PAIRING ||
        connectionState == DaemonConnectionState.CONNECTING
    val parsedPort = portText.trim().toIntOrNull()
    val canPair = !isBusy && parsedPort in 1..65535 && codeText.length == 6

    val stateColor = when (connectionState) {
        DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
        DaemonConnectionState.PAIRING,
        DaemonConnectionState.CONNECTING -> GlassPalette.PrismCyan
        DaemonConnectionState.ERROR -> GlassPalette.PrismRose
        DaemonConnectionState.DISCONNECTED -> GlassPalette.PrismAmber
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = GlassPalette.PrismCyan,
        unfocusedBorderColor = GlassPalette.GlassBorderSubtle,
        focusedTextColor = GlassPalette.TextPrimary,
        unfocusedTextColor = GlassPalette.TextPrimary,
        focusedLabelColor = GlassPalette.PrismCyan,
        unfocusedLabelColor = GlassPalette.TextSecondary,
        cursorColor = GlassPalette.PrismCyan,
        focusedContainerColor = Color(0x40070C17),
        unfocusedContainerColor = Color(0x2E070C17)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                cornerRadius = 18.dp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                elevationShadow = true
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Draggable header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragDelta(dragAmount.x, dragAmount.y)
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.DragIndicator,
                contentDescription = "Geser panel pairing",
                tint = GlassPalette.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Pairing ADB Lokal",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup",
                    tint = GlassPalette.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Live mDNS badge
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0x36070C17))
                .border(
                    width = 0.8.dp,
                    color = if (pairingEndpoint != null) {
                        GlassPalette.PrismEmerald.copy(alpha = 0.55f)
                    } else {
                        GlassPalette.PrismAmber.copy(alpha = 0.45f)
                    },
                    shape = RoundedCornerShape(10.dp)
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        if (pairingEndpoint != null) GlassPalette.PrismEmerald else GlassPalette.PrismAmber
                    )
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = pairingEndpoint?.let { "mDNS terdeteksi: ${it.host}:${it.port}" }
                    ?: "mDNS mencari — isi port manual jika perlu",
                style = MaterialTheme.typography.labelSmall,
                color = GlassPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Port & 6-digit code fields
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = portText,
                onValueChange = { next ->
                    portEditedManually = true
                    portText = next.filter { it.isDigit() }.take(5)
                },
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(0.42f)
            )

            OutlinedTextField(
                value = codeText,
                onValueChange = { next ->
                    codeText = next.filter { it.isDigit() }.take(6)
                },
                label = { Text("Kode 6 Digit") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(0.58f)
            )
        }

        // Action button
        Button(
            onClick = {
                val targetPort = parsedPort ?: return@Button
                val host = pairingEndpoint?.host ?: "127.0.0.1"
                daemonBridge.pairWithCode(
                    host = host,
                    port = targetPort,
                    pairingCode = codeText
                )
            },
            enabled = canPair,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = GlassPalette.PrismCyan,
                contentColor = Color(0xFF04131E),
                disabledContainerColor = GlassPalette.GlassSurfaceElevated.copy(alpha = 0.55f),
                disabledContentColor = GlassPalette.TextMuted
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = Color(0xFF04131E),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Memproses...")
            } else {
                Text("Pair & Aktifkan Daemon")
            }
        }

        // Live daemon state & status message
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(stateColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${connectionState.name}: $statusMessage",
                style = MaterialTheme.typography.labelMedium,
                color = stateColor.copy(alpha = 0.95f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
