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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

private val ContextMenuWidthDp = 236.dp
private val ContextMenuRowHeightDp = 40.dp
private val ContextMenuEdgeMarginDp = 12.dp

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
    val widthPx = (ContextMenuWidthDp.value * density).roundToInt().coerceAtMost((screenWidthPx - 24).coerceAtLeast(160))
    val titleHeightPx = if (!request.title.isNullOrBlank()) (34f * density).roundToInt() else 0
    val rowsHeightPx = (request.actions.size * ContextMenuRowHeightDp.value * density).roundToInt()
    val paddingPx = (16f * density).roundToInt()
    val heightPx = (titleHeightPx + rowsHeightPx + paddingPx).coerceAtLeast((48f * density).roundToInt())
    val marginPx = (ContextMenuEdgeMarginDp.value * density).roundToInt()

    val maxLeft = (screenWidthPx - widthPx - marginPx).coerceAtLeast(marginPx)
    val maxTop = (screenHeightPx - heightPx - marginPx).coerceAtLeast(marginPx)
    val left = request.x.roundToInt().coerceIn(marginPx, maxLeft)
    val top = request.y.roundToInt().coerceIn(marginPx, maxTop)
    return PixelRect(left = left, top = top, right = left + widthPx, bottom = top + heightPx)
}

/**
 * Floating Liquid Glass context menu clamped safely inside screen bounds.
 */
@Composable
fun DesktopContextMenu(
    request: ContextMenuRequest,
    screenWidthPx: Int,
    screenHeightPx: Int,
    shaderEngine: LiquidGlassShaderEngine,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val bounds = remember(request, screenWidthPx, screenHeightPx, density.density) {
        computeContextMenuBounds(request, screenWidthPx, screenHeightPx, density.density)
    }
    val shape = remember { RoundedCornerShape(16.dp) }

    Box(
        modifier = modifier
            .offset { IntOffset(bounds.left, bounds.top) }
            .width(with(density) { bounds.width.toDp() })
            .liquidGlass(
                shaderEngine = shaderEngine,
                cornerRadius = 16.dp,
                tintColor = GlassPalette.GlassSurfaceElevated,
                borderWidth = 1.dp,
                elevationShadow = true
            )
            .clip(shape)
            .background(GlassPalette.DeepObsidian.copy(alpha = 0.56f))
            .padding(vertical = 6.dp, horizontal = 6.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!request.title.isNullOrBlank()) {
                Text(
                    text = request.title,
                    color = GlassPalette.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = GlassPalette.GlassBorderSubtle
                )
                Spacer(modifier = Modifier.height(2.dp))
            }

            request.actions.forEach { action ->
                val accent = if (action.isDestructive) GlassPalette.PrismRose else GlassPalette.TextPrimary
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ContextMenuRowHeightDp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            onDismiss()
                            action.onClick()
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (action.icon != null) {
                        Icon(
                            imageVector = action.icon,
                            contentDescription = null,
                            tint = if (action.isDestructive) GlassPalette.PrismRose else GlassPalette.PrismCyan,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(3.dp))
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
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
