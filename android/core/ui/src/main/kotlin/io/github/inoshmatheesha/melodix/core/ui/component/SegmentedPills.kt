package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Equal-width switch tabs (Wrapped: Today / Month / Year / All time; Search's filters).
 * The selected one sits under the same glass "water drop" as the tab bar: it lifts,
 * stretches over to the new tab, and settles with a small wobble. The label under the
 * lifted drop is magnified a little, as if seen through the glass.
 */
@Composable
fun SegmentedPills(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val drop = rememberLiquidDrop(selectedIndex.coerceAtLeast(0))
    // The accent shows through the glass, so the choice still reads at a glance.
    val tint = colors.primary.copy(alpha = DropTint)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            // Not clipped: the lifted drop may swell a little past the track.
            .background(MelodixTheme.colors.card, CircleShape)
            .padding(4.dp),
    ) {
        val itemWidth = maxWidth / options.size
        Box(
            modifier = Modifier
                // Placed and sized while laying out, so the animation never recomposes the row.
                .layout { measurable, constraints ->
                    val height = constraints.maxHeight
                    val track = constraints.maxWidth.toFloat()
                    val shape = LiquidDrop.shape(drop.left.value, drop.right.value, itemWidth.toPx())
                    // The wobble must not poke out of the track: at an end the drop squashes
                    // against the edge instead.
                    val start = shape.x.coerceIn(0f, track)
                    val end = (shape.x + shape.width).coerceIn(start + 1f, track)
                    val lift = drop.lift.value
                    val width = ((end - start) * (1f + LiftWide * lift)).roundToInt().coerceAtLeast(1)
                    val dropHeight = (height * shape.heightScale * (1f + LiftTall * lift)).roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(width, dropHeight))
                    layout(constraints.maxWidth, height) {
                        val x = start + (end - start - width) / 2f
                        placeable.place(x.roundToInt(), (height - dropHeight) / 2)
                    }
                }
                .glassDrop(drop, tint),
        )
        Row {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val textColor by animateColorAsState(
                    targetValue = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    animationSpec = MelodixTheme.motion.effects(),
                    label = "segmentText",
                )
                Box(
                    modifier = Modifier
                        .width(itemWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .clickable(role = Role.Tab) {
                            if (!selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onSelect(index)
                        }
                        .semantics { this.selected = selected },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            // How much this label sits under the lifted drop.
                            val centre = (drop.left.value + drop.right.value) / 2f
                            val lens = (1f - abs(index - centre)).coerceIn(0f, 1f) * drop.lift.value.coerceAtLeast(0f)
                            scaleX = 1f + LensZoom * lens
                            scaleY = 1f + LensZoom * lens
                        },
                    )
                }
            }
        }
    }
}

/** How strongly the accent colours the glass drop. */
private const val DropTint = 0.5f

/** Lifted, the drop is this much wider... */
private const val LiftWide = 0.06f

/** ...and this much taller, swelling a little past the track. */
private const val LiftTall = 0.28f

/** How much a label is magnified right under the lifted drop. */
private const val LensZoom = 0.12f
