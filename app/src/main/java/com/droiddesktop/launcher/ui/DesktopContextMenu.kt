package com.droiddesktop.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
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
import com.droiddesktop.launcher.ui.theme.GlassPalette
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
    val actions: List<ContextMenuAction>
)

private val ContextMenuWidthDp = 168.dp
private val ContextMenuRowHeightDp = 30.dp
private val ContextMenuEdgeMarginDp = 8.dp

/**
 * Computes the clamped screen-space [PixelRect] for a [ContextMenuRequest] so both
 * visual placement and XFCE hit-test targets stay perfectly aligned inside screen bounds.
 */
fun computeContextMenuBounds(
    request: ContextMenuRequest,
    screenWidthPx: Int,
    screenHeightPx: Int,
    density: Float
): PixelRect {
    val widthPx = (ContextMenuWidthDp.value * density).roundToInt()
        .coerceAtMost((screenWidthPx - 16).coerceAtLeast(132))
    val titleHeightPx = if (!request.title.isNullOrBlank()) (26f * density).roundToInt() else 0
    val rowsHeightPx = (request.actions.size * ContextMenuRowHeightDp.value * density).roundToInt()
    val paddingPx = (10f * density).roundToInt()
    val heightPx = (titleHeightPx + rowsHeightPx + paddingPx).coerceAtLeast((36f * density).roundToInt())
    val marginPx = (ContextMenuEdgeMarginDp.value * density).roundToInt()

    val maxLeft = (screenWidthPx - widthPx - marginPx).coerceAtLeast(marginPx)
    val maxTop = (screenHeightPx - heightPx - marginPx).coerceAtLeast(marginPx)
    val left = request.x.roundToInt().coerceIn(marginPx, maxLeft)
    val top = request.y.roundToInt().coerceIn(marginPx, maxTop)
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
    container: AppContainer? = null
) {
    val density = LocalDensity.current
    val bounds = remember(request, screenWidthPx, screenHeightPx, density.density) {
        computeContextMenuBounds(request, screenWidthPx, screenHeightPx, density.density)
    }
    val shape = remember { RoundedCornerShape(12.dp) }

    if (container != null) {
        DisposableEffect(container, request) {
            onDispose {
                container.hitTestRegistry.unregisterByPrefix("context:")
            }
        }
    }

    val positionedModifier = if (useOwnOffset) {
        modifier.offset { IntOffset(bounds.left, bounds.top) }
    } else {
        modifier
    }

    Box(
        modifier = positionedModifier
            .width(with(density) { bounds.width.toDp() })
            .liquidGlass(
                shaderEngine = shaderEngine,
                cornerRadius = 12.dp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 0.85.dp,
                elevationShadow = true
            )
            .clip(shape)
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.64f))
            .onGloballyPositioned { coords ->
                if (container != null) {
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
            }
            .padding(vertical = 4.dp, horizontal = 4.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (!request.title.isNullOrBlank()) {
                Text(
                    text = request.title,
                    color = GlassPalette.TextMuted,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = GlassPalette.GlassBorderSubtle
                )
                Spacer(modifier = Modifier.height(1.dp))
            }

            request.actions.forEachIndexed { index, action ->
                val accent = if (action.isDestructive) GlassPalette.PrismRose else GlassPalette.TextPrimary
                val rowInvoke = {
                    onDismiss()
                    action.onClick()
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ContextMenuRowHeightDp)
                        .clip(RoundedCornerShape(8.dp))
                        .onGloballyPositioned { coords ->
                            if (container != null) {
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
                                        onClick = rowInvoke
                                    )
                                )
                            }
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = rowInvoke
                        )
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (action.icon != null) {
                        Icon(
                            imageVector = action.icon,
                            contentDescription = null,
                            tint = if (action.isDestructive) GlassPalette.PrismRose else GlassPalette.PrismCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(
                                    if (action.isDestructive) {
                                        GlassPalette.PrismRose.copy(alpha = 0.85f)
                                    } else {
                                        GlassPalette.PrismCyan.copy(alpha = 0.55f)
                                    }
                                )
                        )
                    }
                    Text(
                        text = action.label,
                        color = accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
