package com.droiddesktop.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddesktop.launcher.core.AppContainer
import com.droiddesktop.launcher.input.HoverContext
import com.droiddesktop.launcher.input.OverlayHitTarget
import com.droiddesktop.launcher.shader.LiquidGlassShaderEngine
import com.droiddesktop.launcher.shader.liquidGlass
import com.droiddesktop.launcher.tiling.PixelRect
import com.droiddesktop.launcher.ui.theme.DesktopThemeMode
import com.droiddesktop.launcher.ui.theme.GlassPalette
import com.droiddesktop.launcher.ui.theme.Win11Palette
import kotlin.math.roundToInt

/**
 * Single action entry displayed inside [DesktopContextMenu].
 */
data class ContextMenuAction(
    val label: String,
    val icon: ImageVector? = null,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

/**
 * Screen-space request for opening a Liquid Glass floating context menu.
 */
data class ContextMenuRequest(
    val x: Float,
    val y: Float,
    val title: String? = null,
    val actions: List<ContextMenuAction>,
    val anchorAbove: Boolean = false
)

private val ContextMenuWidthDp = 122.dp
private val ContextMenuRowHeightDp = 24.dp
private val ContextMenuEdgeMarginDp = 6.dp

/**
 * Computes the clamped screen-space [PixelRect] for a [ContextMenuRequest] so both
 * visual placement and XFCE hit-test targets stay perfectly aligned inside screen bounds.
 */
fun computeContextMenuBounds(
    request: ContextMenuRequest,
    screenWidthPx: Int,
    screenHeightPx: Int,
    density: Float,
    bottomReservedPx: Int = 0,
    uiScale: Float = 1f,
    leftInsetPx: Int = 0,
    rightInsetPx: Int = 0,
    topInsetPx: Int = 0
): PixelRect {
    val effDensity = density * uiScale.coerceIn(0.50f, 3.20f)
    val marginPx = (ContextMenuEdgeMarginDp.value * effDensity).roundToInt()
    val safeLeftInset = leftInsetPx.coerceAtLeast(0)
    val safeRightInset = rightInsetPx.coerceAtLeast(0)
    val safeTopInset = topInsetPx.coerceAtLeast(0)
    val maxAvailableWidth = (screenWidthPx - safeLeftInset - safeRightInset - marginPx * 2)
        .coerceAtLeast(1)
    val widthPx = (ContextMenuWidthDp.value * effDensity).roundToInt()
        .coerceAtMost(maxAvailableWidth)
    val titleHeightPx = if (!request.title.isNullOrBlank()) (20f * effDensity).roundToInt() else 0
    val rowsHeightPx = (request.actions.size * ContextMenuRowHeightDp.value * effDensity).roundToInt()
    val paddingPx = (8f * effDensity).roundToInt()
    val rawHeightPx = (titleHeightPx + rowsHeightPx + paddingPx).coerceAtLeast((28f * effDensity).roundToInt())

    val safeLeft = safeLeftInset + marginPx
    val safeRight = (screenWidthPx - safeRightInset - marginPx).coerceAtLeast(safeLeft)
    val maxAvailableHeight = (screenHeightPx - safeTopInset - bottomReservedPx.coerceAtLeast(0) - marginPx * 2)
        .coerceAtLeast(1)
    val heightPx = rawHeightPx.coerceAtMost(maxAvailableHeight)
    val safeTop = safeTopInset + marginPx
    val safeBottom = (screenHeightPx - bottomReservedPx.coerceAtLeast(0) - marginPx)
        .coerceAtLeast(safeTop)
    val maxLeft = (safeRight - widthPx).coerceAtLeast(safeLeft)
    val maxTop = (safeBottom - heightPx).coerceAtLeast(safeTop)
    val left: Int
    val top: Int
    if (request.anchorAbove) {
        left = (request.x - widthPx * 0.5f).roundToInt().coerceIn(safeLeft, maxLeft)
        val anchorY = minOf(request.y.roundToInt(), safeBottom)
        top = (anchorY - heightPx).coerceIn(safeTop, maxTop)
    } else {
        left = request.x.roundToInt().coerceIn(safeLeft, maxLeft)
        top = request.y.roundToInt().coerceIn(safeTop, maxTop)
    }
    return PixelRect(left = left, top = top, right = left + widthPx, bottom = top + heightPx)
}

/**
 * Compact floating Liquid Glass context menu clamped safely inside screen bounds.
 * When hosted inside a positioned overlay window, pass `useOwnOffset = false`.
 */
@Composable
fun DesktopContextMenu(
    request: ContextMenuRequest,
    screenWidthPx: Int,
    screenHeightPx: Int,
    shaderEngine: LiquidGlassShaderEngine,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    useOwnOffset: Boolean = true,
    container: AppContainer? = null,
    bottomReservedPx: Int = 0,
    uiScale: Float = 1f,
    leftInsetPx: Int = 0,
    rightInsetPx: Int = 0,
    topInsetPx: Int = 0
) {
    val density = LocalDensity.current
    // Use unscaled display density here because computeContextMenuBounds applies uiScale itself.
    val rawDensity = LocalContext.current.resources.displayMetrics.density
    val bounds = remember(
        request,
        screenWidthPx,
        screenHeightPx,
        rawDensity,
        bottomReservedPx,
        uiScale,
        leftInsetPx,
        rightInsetPx,
        topInsetPx
    ) {
        computeContextMenuBounds(
            request = request,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            density = rawDensity,
            bottomReservedPx = bottomReservedPx,
            uiScale = uiScale,
            leftInsetPx = leftInsetPx,
            rightInsetPx = rightInsetPx,
            topInsetPx = topInsetPx
        )
    }
    val isWin11 = if (container != null) {
        val settings by container.settingsStore.settingsFlow.collectAsState()
        settings.desktopThemeMode == DesktopThemeMode.WINDOWS_11
    } else {
        false
    }
    val cornerDp = if (isWin11) 8.dp else 10.dp
    val shape = remember(isWin11) { RoundedCornerShape(cornerDp) }

    val hitEpoch = LocalHitRefreshEpoch.current
    var containerCoords by remember(container, request) { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerContainer(coords: LayoutCoordinates) {
        if (container == null || !coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "context:container",
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_CONTEXT_MENU,
                hoverContext = HoverContext.DEFAULT
            )
        )
    }

    if (container != null) {
        DisposableEffect(container, request) {
            onDispose {
                container.hitTestRegistry.unregisterByPrefix("context:")
            }
        }
        LaunchedEffect(hitEpoch, request, containerCoords) {
            containerCoords?.let(::registerContainer)
        }
    }

    val positionedModifier = if (useOwnOffset) {
        modifier.offset { IntOffset(bounds.left, bounds.top) }
    } else {
        modifier
    }

    val surfaceModifier = if (isWin11) {
        Modifier
            .clip(shape)
            .background(Win11Palette.FlyoutBg)
            .border(1.dp, Win11Palette.FlyoutBorder, shape)
    } else {
        Modifier
            .liquidGlass(
                shaderEngine = shaderEngine,
                cornerRadius = cornerDp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 0.75.dp,
                elevationShadow = true
            )
            .clip(shape)
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.64f))
    }

    Box(
        modifier = positionedModifier
            .width(with(density) { bounds.width.toDp() })
            .heightIn(max = with(density) { bounds.height.toDp() })
            .then(surfaceModifier)
            .onGloballyPositioned { coords ->
                containerCoords = coords
                registerContainer(coords)
            }
            .padding(vertical = 3.dp, horizontal = 3.dp)
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            if (!request.title.isNullOrBlank()) {
                Text(
                    text = request.title,
                    color = if (isWin11) Win11Palette.TextMuted else GlassPalette.TextMuted,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp)
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = if (isWin11) Win11Palette.FlyoutBorder else GlassPalette.GlassBorderSubtle
                )
                Spacer(modifier = Modifier.height(1.dp))
            }

            request.actions.forEachIndexed { index, action ->
                ContextMenuActionRow(
                    index = index,
                    action = action,
                    request = request,
                    hitEpoch = hitEpoch,
                    isWin11 = isWin11,
                    container = container,
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun ContextMenuActionRow(
    index: Int,
    action: ContextMenuAction,
    request: ContextMenuRequest,
    hitEpoch: Int,
    isWin11: Boolean,
    container: AppContainer?,
    onDismiss: () -> Unit
) {
    val destructiveColor = if (isWin11) Win11Palette.CloseRed else GlassPalette.PrismRose
    val iconColor = when {
        action.isDestructive -> destructiveColor
        isWin11 -> Win11Palette.AccentBlue
        else -> GlassPalette.PrismCyan
    }
    val textColor = when {
        action.isDestructive -> if (isWin11) androidx.compose.ui.graphics.Color(0xFFFF8A96) else GlassPalette.PrismRose
        isWin11 -> Win11Palette.TextPrimary
        else -> GlassPalette.TextPrimary
    }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentActionClick by rememberUpdatedState(action.onClick)
    val invokeAction: () -> Unit = {
        currentOnDismiss()
        currentActionClick()
    }
    var lastCoords by remember(container, request, index) { mutableStateOf<LayoutCoordinates?>(null) }

    fun registerRow(coords: LayoutCoordinates) {
        if (container == null || !coords.isAttached) return
        val pos = coords.positionOnScreen()
        container.hitTestRegistry.register(
            OverlayHitTarget(
                id = "context:action:$index",
                rect = PixelRect(
                    pos.x.roundToInt(),
                    pos.y.roundToInt(),
                    (pos.x + coords.size.width).roundToInt(),
                    (pos.y + coords.size.height).roundToInt()
                ),
                zLayer = AppContainer.Z_CONTEXT_MENU + 1,
                hoverContext = HoverContext.CLICKABLE,
                onClick = invokeAction
            )
        )
    }

    if (container != null) {
        LaunchedEffect(hitEpoch, request, lastCoords) {
            lastCoords?.let(::registerRow)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ContextMenuRowHeightDp)
            .clip(RoundedCornerShape(if (isWin11) 4.dp else 6.dp))
            .onGloballyPositioned { coords ->
                lastCoords = coords
                registerRow(coords)
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = invokeAction
            )
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (action.icon != null) {
            Icon(
                imageVector = action.icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(12.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(iconColor.copy(alpha = 0.75f))
            )
        }
        Text(
            text = action.label,
            color = textColor,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
