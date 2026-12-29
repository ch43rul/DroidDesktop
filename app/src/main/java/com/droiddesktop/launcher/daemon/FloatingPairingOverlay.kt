package com.droiddesktop.launcher.daemon

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.DisplayInsetsReader
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.ui.OverlayLifecycleOwner
import com.droiddesktop.launcher.ui.theme.DroidDesktopTheme
import com.droiddesktop.launcher.ui.theme.GlassPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * Pure JVM-testable input validation and focus policy for the top standby Wireless Debugging bar.
 */
object PairingInputPolicy {
    const val PAIRING_CODE_LENGTH = 6
    const val MIN_PORT = 1
    const val MAX_PORT = 65535

    fun sanitizeDigits(raw: String, maxLen: Int): String =
        raw.filter { it.isDigit() }.take(maxLen.coerceAtLeast(0))

    fun shouldBeFocusable(hasDiscoveredEndpoint: Boolean, manualExpanded: Boolean): Boolean =
        hasDiscoveredEndpoint || manualExpanded

    fun shouldAutoSubmit(
        portText: String,
        codeText: String,
        isBusy: Boolean,
        lastSubmittedKey: String
    ): Boolean {
        if (isBusy) return false
        val port = portText.trim().toIntOrNull() ?: return false
        if (port !in MIN_PORT..MAX_PORT) return false
        if (codeText.length != PAIRING_CODE_LENGTH || !codeText.all { it.isDigit() }) return false
        return "${portText.trim()}:$codeText" != lastSubmittedKey
    }
}

/**
 * Slim top-docked Liquid Glass `TYPE_APPLICATION_OVERLAY` standby bar for Wireless Debugging
 * pairing. Starts non-focusable while waiting so Developer Options can be scrolled freely, then
 * automatically becomes focusable and opens the numeric keyboard the instant mDNS detects the
 * pairing port (or the user taps "Manual") while keeping Android's 6-digit code dialog visible
 * directly underneath (`SOFT_INPUT_ADJUST_NOTHING`, zero `FLAG_BLUR_BEHIND`).
 */
class FloatingPairingOverlay(
    private val context: Context,
    private val daemonBridge: LocalShellDaemonBridge,
    private val onUserClosed: (() -> Unit)? = null,
    private val onVisibilityChanged: ((Boolean) -> Unit)? = null
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val inputMethodManager = context.getSystemService(InputMethodManager::class.java)

    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val manualExpandedFlow = MutableStateFlow(false)

    private var hasCustomPosition = false
    private var savedX = 0
    private var savedY = 0
    private var isOverlayFocusable = false

    @Volatile
    private var visible = false

    @Volatile
    private var manualMode = false

    val isVisible: Boolean
        get() = visible

    val isManualMode: Boolean
        get() = manualMode

    fun show(startExpanded: Boolean = false, manualMode: Boolean = false) {
        runOnMain {
            this.manualMode = manualMode
            manualExpandedFlow.value = startExpanded
            if (visible) {
                val shouldFocus = PairingInputPolicy.shouldBeFocusable(
                    hasDiscoveredEndpoint = daemonBridge.discovery.pairingEndpoint.value != null,
                    manualExpanded = startExpanded
                )
                setOverlayFocusable(shouldFocus)
                return@runOnMain
            }
            daemonBridge.discovery.startDiscovery()
            attachOverlay(startExpanded)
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

    private fun attachOverlay(startExpanded: Boolean) {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val (screenW, screenH) = currentScreenSize()
        val insets = DisplayInsetsReader.read(context, windowManager)
        val sidePadPx = (SIDE_MARGIN_DP * density).roundToInt()
        val usableW = (screenW - insets.left - insets.right - sidePadPx * 2).coerceAtLeast(260)
        val barWidthPx = usableW.coerceAtMost((MAX_BAR_WIDTH_DP * density).roundToInt())

        val defaultX = insets.left + ((screenW - insets.left - insets.right - barWidthPx) / 2).coerceAtLeast(0)
        val defaultY = insets.top + (TOP_OFFSET_DP * density).roundToInt()

        val startX = if (hasCustomPosition) {
            savedX.coerceIn(insets.left, (screenW - insets.right - barWidthPx).coerceAtLeast(insets.left))
        } else {
            defaultX
        }
        val startY = if (hasCustomPosition) {
            savedY.coerceIn(insets.top, (screenH - insets.bottom - (MIN_BAR_HEIGHT_DP * density).roundToInt()).coerceAtLeast(insets.top))
        } else {
            defaultY
        }

        val initialFocusable = PairingInputPolicy.shouldBeFocusable(
            hasDiscoveredEndpoint = daemonBridge.discovery.pairingEndpoint.value != null,
            manualExpanded = startExpanded
        )
        isOverlayFocusable = initialFocusable

        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        val flags = if (initialFocusable) {
            baseFlags
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }

        val params = WindowManager.LayoutParams(
            barWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = startX
            y = startY
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            softInputMode = softInputModeFor(initialFocusable)
            title = "DroidDesktopPairingOverlay"
        }

        val owner = OverlayLifecycleOwner()
        val view = ComposeView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                DroidDesktopTheme {
                    FloatingPairingTopBar(
                        daemonBridge = daemonBridge,
                        manualExpandedFlow = manualExpandedFlow,
                        onExpandManual = {
                            manualExpandedFlow.value = true
                            setOverlayFocusable(true)
                        },
                        onFocusableChanged = { focusable ->
                            setOverlayFocusable(focusable)
                        },
                        onRequestSoftKeyboard = {
                            requestSoftKeyboard()
                        },
                        onDragDelta = { dx, dy -> moveBy(dx, dy) },
                        onClose = {
                            hide()
                            onUserClosed?.invoke()
                        }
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
            isOverlayFocusable = false
            return
        }

        lifecycleOwner = owner
        composeView = view
        layoutParams = params
        visible = true
        onVisibilityChanged?.invoke(true)
        if (initialFocusable) {
            requestSoftKeyboard()
        }
    }

    private fun setOverlayFocusable(focusable: Boolean) {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val targetFlags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        val targetSoftInput = softInputModeFor(focusable)
        val changed = isOverlayFocusable != focusable ||
            params.flags != targetFlags ||
            params.softInputMode != targetSoftInput
        isOverlayFocusable = focusable
        if (changed) {
            params.flags = targetFlags
            params.softInputMode = targetSoftInput
            runCatching { windowManager.updateViewLayout(view, params) }
        }
        if (focusable) {
            requestSoftKeyboard()
        } else {
            hideSoftKeyboard(view)
        }
    }

    private fun requestSoftKeyboard() {
        val delays = longArrayOf(40L, 140L)
        for (delayMs in delays) {
            mainHandler.postDelayed({
                val v = composeView ?: return@postDelayed
                if (!visible || !isOverlayFocusable) return@postDelayed
                v.requestFocus()
                val target = v.findFocus() ?: v
                runCatching {
                    inputMethodManager?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
                }
            }, delayMs)
        }
    }

    private fun hideSoftKeyboard(view: ComposeView) {
        runCatching {
            inputMethodManager?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }

    private fun detachOverlay() {
        val view = composeView
        val owner = lifecycleOwner
        composeView = null
        lifecycleOwner = null
        layoutParams = null
        manualMode = false
        manualExpandedFlow.value = false
        isOverlayFocusable = false
        hasCustomPosition = false

        if (view != null) {
            hideSoftKeyboard(view)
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
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val (screenW, screenH) = currentScreenSize()
        val insets = DisplayInsetsReader.read(context, windowManager)
        val viewH = view.height.takeIf { it > 0 } ?: (MIN_BAR_HEIGHT_DP * density).roundToInt()

        params.x = (params.x + dx.roundToInt())
            .coerceIn(insets.left, (screenW - insets.right - params.width).coerceAtLeast(insets.left))
        params.y = (params.y + dy.roundToInt())
            .coerceIn(insets.top, (screenH - insets.bottom - viewH).coerceAtLeast(insets.top))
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

    private fun softInputModeFor(focusable: Boolean): Int =
        if (focusable) {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val MAX_BAR_WIDTH_DP = 440f
        const val SIDE_MARGIN_DP = 8f
        const val TOP_OFFSET_DP = 4f
        const val MIN_BAR_HEIGHT_DP = 48f
    }
}

@Composable
private fun FloatingPairingTopBar(
    daemonBridge: LocalShellDaemonBridge,
    manualExpandedFlow: MutableStateFlow<Boolean>,
    onExpandManual: () -> Unit,
    onFocusableChanged: (Boolean) -> Unit,
    onRequestSoftKeyboard: () -> Unit,
    onDragDelta: (Float, Float) -> Unit,
    onClose: () -> Unit
) {
    val pairingEndpoint by daemonBridge.discovery.pairingEndpoint.collectAsState()
    val connectionState by daemonBridge.connectionState.collectAsState()
    val statusMessage by daemonBridge.statusMessage.collectAsState()
    val manualExpanded by manualExpandedFlow.collectAsState()

    var portText by remember { mutableStateOf(pairingEndpoint?.port?.toString().orEmpty()) }
    var portEditedManually by remember { mutableStateOf(false) }
    var codeText by remember { mutableStateOf("") }
    var lastSubmittedKey by remember { mutableStateOf("") }

    val portFocusRequester = remember { FocusRequester() }
    val codeFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val shouldBeFocusable = PairingInputPolicy.shouldBeFocusable(
        hasDiscoveredEndpoint = pairingEndpoint != null,
        manualExpanded = manualExpanded
    )
    val isBusy = connectionState == DaemonConnectionState.PAIRING ||
        connectionState == DaemonConnectionState.CONNECTING
    val parsedPort = portText.trim().toIntOrNull()
    val canPair = !isBusy &&
        parsedPort in PairingInputPolicy.MIN_PORT..PairingInputPolicy.MAX_PORT &&
        codeText.length == PairingInputPolicy.PAIRING_CODE_LENGTH

    LaunchedEffect(pairingEndpoint?.port) {
        val discoveredPort = pairingEndpoint?.port ?: return@LaunchedEffect
        if (!portEditedManually || portText != discoveredPort.toString()) {
            portText = discoveredPort.toString()
            portEditedManually = false
            codeText = ""
            lastSubmittedKey = ""
        }
    }

    LaunchedEffect(shouldBeFocusable, pairingEndpoint?.port) {
        onFocusableChanged(shouldBeFocusable)
        if (shouldBeFocusable) {
            delay(60L)
            runCatching {
                if (portText.isBlank()) {
                    portFocusRequester.requestFocus()
                } else {
                    codeFocusRequester.requestFocus()
                }
            }
            keyboardController?.show()
            onRequestSoftKeyboard()
        }
    }

    val submitPair: () -> Unit = {
        val targetPort = parsedPort
        if (!isBusy && targetPort != null && targetPort in PairingInputPolicy.MIN_PORT..PairingInputPolicy.MAX_PORT &&
            codeText.length == PairingInputPolicy.PAIRING_CODE_LENGTH
        ) {
            val host = pairingEndpoint?.host ?: "127.0.0.1"
            lastSubmittedKey = "${portText.trim()}:$codeText"
            daemonBridge.pairWithCode(
                host = host,
                port = targetPort,
                pairingCode = codeText
            )
        }
    }

    LaunchedEffect(portText, codeText, isBusy) {
        if (PairingInputPolicy.shouldAutoSubmit(portText, codeText, isBusy, lastSubmittedKey)) {
            submitPair()
        }
    }

    val dotColor = when {
        connectionState == DaemonConnectionState.CONNECTED -> GlassPalette.PrismEmerald
        connectionState == DaemonConnectionState.ERROR -> GlassPalette.PrismRose
        isBusy -> GlassPalette.PrismCyan
        pairingEndpoint != null -> GlassPalette.PrismEmerald
        else -> GlassPalette.PrismAmber
    }

    val dragModifier = Modifier.pointerInput(Unit) {
        detectDragGestures { change, dragAmount ->
            change.consume()
            onDragDelta(dragAmount.x, dragAmount.y)
        }
    }

    if (!shouldBeFocusable) {
        // Ultra-slim non-focusable standby bar while user opens Wireless Debugging dialog.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .liquidGlass(
                    cornerRadius = 14.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 0.85.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(14.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.88f))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.DragIndicator,
                contentDescription = "Geser bar pairing",
                tint = GlassPalette.TextSecondary,
                modifier = Modifier
                    .size(16.dp)
                    .then(dragModifier)
            )
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = "Wireless Debugging → Pair code",
                color = GlassPalette.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .then(dragModifier)
            )
            Box(
                modifier = Modifier
                    .height(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(GlassPalette.PrismCyan.copy(alpha = 0.22f))
                    .border(0.7.dp, GlassPalette.PrismCyan.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                    .clickable(onClick = onExpandManual)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Manual",
                    color = GlassPalette.PrismCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup",
                    tint = GlassPalette.TextPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    } else {
        // Active compact 2-row top bar pinned above Android's pairing code dialog.
        val statusText = when {
            connectionState == DaemonConnectionState.ERROR -> statusMessage.ifBlank { "Gagal — cek kode & port" }
            isBusy -> "Memasangkan..."
            pairingEndpoint != null -> "Port ${pairingEndpoint?.port} terdeteksi — ketik 6 digit"
            portText.isBlank() -> "Isi Port & 6 digit kode di bawah"
            else -> "Ketik 6 digit kode (otomatis kirim)"
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    cornerRadius = 14.dp,
                    tintColor = GlassPalette.GlassSurfaceElevated,
                    borderWidth = 0.9.dp,
                    elevationShadow = true
                )
                .clip(RoundedCornerShape(14.dp))
                .background(GlassPalette.DeepObsidian.copy(alpha = 0.92f))
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = "Geser bar pairing",
                    tint = GlassPalette.TextSecondary,
                    modifier = Modifier
                        .size(16.dp)
                        .then(dragModifier)
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                CompactPairingInputBox(
                    value = portText,
                    placeholder = "Port",
                    textStyle = TextStyle(
                        color = GlassPalette.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    focusRequester = portFocusRequester,
                    imeAction = ImeAction.Next,
                    onImeAction = {
                        runCatching { codeFocusRequester.requestFocus() }
                    },
                    onValueChange = { next ->
                        portEditedManually = true
                        portText = PairingInputPolicy.sanitizeDigits(next, 5)
                        lastSubmittedKey = ""
                    },
                    modifier = Modifier.width(66.dp)
                )
                CompactPairingInputBox(
                    value = codeText,
                    placeholder = "Kode 6 digit",
                    textStyle = TextStyle(
                        color = GlassPalette.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    ),
                    focusRequester = codeFocusRequester,
                    imeAction = ImeAction.Done,
                    onImeAction = { submitPair() },
                    onValueChange = { next ->
                        codeText = PairingInputPolicy.sanitizeDigits(
                            next,
                            PairingInputPolicy.PAIRING_CODE_LENGTH
                        )
                        lastSubmittedKey = ""
                    },
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (canPair || isBusy) GlassPalette.PrismCyan
                            else GlassPalette.GlassSurfaceElevated.copy(alpha = 0.5f)
                        )
                        .clickable(enabled = canPair, onClick = submitPair)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = Color(0xFF04131E),
                            modifier = Modifier.size(14.dp)
                        )
                    } else {
                        Text(
                            text = "Pair",
                            color = if (canPair) Color(0xFF04131E) else GlassPalette.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Tutup",
                        tint = GlassPalette.TextPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            Text(
                text = statusText,
                color = if (connectionState == DaemonConnectionState.ERROR) {
                    GlassPalette.PrismRose
                } else {
                    GlassPalette.TextSecondary
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, end = 4.dp)
                    .then(dragModifier)
            )
        }
    }
}

@Composable
private fun CompactPairingInputBox(
    value: String,
    placeholder: String,
    textStyle: TextStyle,
    focusRequester: FocusRequester,
    imeAction: ImeAction,
    onImeAction: () -> Unit,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(Color(0x52070C17))
            .border(0.8.dp, GlassPalette.PrismCyan.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = GlassPalette.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = textStyle,
            cursorBrush = SolidColor(GlassPalette.PrismCyan),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = imeAction
            ),
            keyboardActions = KeyboardActions(
                onNext = { onImeAction() },
                onDone = { onImeAction() }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
        )
    }
}
