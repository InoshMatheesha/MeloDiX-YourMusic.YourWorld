package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.runtime.getValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.roundToInt

/** One tab of the bottom bar. */
@Immutable
data class BottomBarItem(
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
    /** Used by UI tests and the Baseline Profile generator to find the tab. */
    val testTag: String,
)

/** How much the tab bar shrinks while a page is scrolled down. */
val TabBarShrink = 12.dp

/**
 * The Melodix tab bar: one floating glass pill holding every tab (Home first,
 * More last). The selected tab sits under a glass "water drop" (see [LiquidDrop]):
 * changing tab, the drop lifts and swells a little past the bar like a lens, stretches
 * toward the new tab, then settles into it with a small wobble, and the new icon pops.
 *
 * @param compact 0 = full bar, 1 = scrolled away: [TabBarShrink] lower and the labels
 *   gone. Read only while measuring and drawing, so scrolling never recomposes the bar.
 * @param pill 0 = full width, 1 = folded into a circle around the first tab (Home),
 *   for the slim row the shell makes with the mini player.
 * @param width the glass's full width (default: the window's, less the side insets).
 *   The bar must be measured that wide plus the side insets.
 */
@Composable
fun MelodixBottomBar(
    items: List<BottomBarItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    compact: () -> Float = { 0f },
    pill: () -> Float = { 0f },
    width: Dp? = null,
) {
    val haptics = LocalHapticFeedback.current
    val drop = rememberLiquidDrop(selectedIndex.coerceAtLeast(0))
    // The tabs keep their full-width layout and the glass folds around them, so Home
    // stays where it is and ends up alone in the circle.
    val fullWidth = width ?: (LocalWindowInfo.current.containerDpSize.width - MelodixChrome.SideInset * 2)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MelodixChrome.SideInset)
            .layout { measurable, constraints ->
                val height = (MelodixChrome.TabBarHeight - TabBarShrink * compact()).roundToPx()
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
                layout(constraints.maxWidth, height) { placeable.place(0, 0) }
            },
    ) {
        // The glass itself. Folding into the circle, its width goes from the full bar to
        // its height; it keeps its left side, so the circle stays on the left.
        GlassSurface(
            modifier = Modifier.layout { measurable, constraints ->
                val full = constraints.maxWidth
                val height = constraints.maxHeight
                val width = (full + (height - full) * pill().coerceIn(0f, 1f)).roundToInt().coerceIn(height, full)
                val placeable = measurable.measure(Constraints.fixed(width, height))
                layout(full, height) { placeable.place(0, 0) }
            },
        ) {}
        // The drop and the tabs sit on top of the glass, not inside it, so the drop can
        // swell a little past the bar as it lifts. While folding they are cut to the glass.
        BoxWithConstraints(
            modifier = Modifier
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .requiredWidth(fullWidth)
                .fillMaxHeight()
                .graphicsLayer {
                    // Slide Home to the centre of the circle as it folds.
                    val p = pill().coerceIn(0f, 1f)
                    val firstTabCentre = 6.dp.toPx() + (fullWidth.toPx() - 12.dp.toPx()) / items.size / 2f
                    val shift = (size.height / 2f - firstTabCentre) * p
                    translationX = shift
                    clip = p > 0f
                    if (clip) {
                        val glassWidth = size.width + (size.height - size.width) * p
                        shape = GlassCut(left = -shift, width = glassWidth)
                    }
                }
                .padding(6.dp),
        ) {
            val itemWidth = maxWidth / items.size
            Box(
                modifier = Modifier
                    .graphicsLayer { alpha = if (selectedIndex == 0) 1f else fadeWithPill(pill) }
                    // The drop's place and size are read here, while laying out, so its
                    // whole animation never recomposes the bar.
                    .layout { measurable, constraints ->
                        val tab = itemWidth.toPx()
                        val height = constraints.maxHeight
                        val shape = LiquidDrop.shape(drop.left.value, drop.right.value, tab)
                        val lift = drop.lift.value
                        // Lifting, the drop swells (more up and down than sideways).
                        val dropWidth = shape.width * (1f + LiftWide * lift)
                        val dropHeightF = height * shape.heightScale * (1f + LiftTall * lift)
                        // Folding into the circle: it narrows into a round dot centred on
                        // Home, so it never shows as a flat band.
                        val p = pill().coerceIn(0f, 1f)
                        val width = (dropWidth + (minOf(height.toFloat(), tab) - dropWidth) * p).roundToInt()
                        val dropHeight = (dropHeightF + (height - dropHeightF) * p).roundToInt()
                        val placeable = measurable.measure(Constraints.fixed(width, dropHeight))
                        layout(width, height) {
                            val x = shape.x + (shape.width - width) / 2f
                            placeable.place(x.roundToInt(), (height - dropHeight) / 2)
                        }
                    }
                    .glassDrop(drop),
            )
            Row(modifier = Modifier.fillMaxSize()) {
                items.forEachIndexed { index, item ->
                    BottomBarTab(
                        item = item,
                        selected = index == selectedIndex,
                        onClick = {
                            if (index != selectedIndex) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                            onSelect(index)
                        },
                        compact = compact,
                        // How much this icon sits under the lifted drop: it is magnified a
                        // little, as if seen through the glass.
                        lens = {
                            val centre = (drop.left.value + drop.right.value) / 2f
                            (1f - abs(index - centre)).coerceIn(0f, 1f) * drop.lift.value.coerceAtLeast(0f)
                        },
                        modifier = Modifier
                            .weight(1f)
                            // Only Home is left in the circle: the other tabs fade out.
                            .then(if (index == 0) Modifier else Modifier.graphicsLayer { alpha = fadeWithPill(pill) }),
                    )
                }
            }
        }
    }
}

/** Lifted, the drop is this much wider... */
private const val LiftWide = 0.08f

/** ...and this much taller, so it swells a little past the bar. */
private const val LiftTall = 0.34f

/** The glass's outline while it folds into the circle, in the tab layer's own space. */
private class GlassCut(private val left: Float, private val width: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(left, 0f, left + width, size.height, CornerRadius(size.height / 2f)))
}

/** How much an icon is magnified when right under the lifted drop. */
private const val LensZoom = 0.16f

/** Fully there at 0, gone a little after half way to the circle. */
private fun fadeWithPill(pill: () -> Float): Float = (1f - pill() * 1.7f).coerceIn(0f, 1f)

@Composable
private fun BottomBarTab(
    item: BottomBarItem,
    selected: Boolean,
    onClick: () -> Unit,
    compact: () -> Float,
    lens: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tint by animateColorAsState(
        targetValue = if (selected) colors.onSurface else colors.onSurface.copy(alpha = 0.82f),
        animationSpec = MelodixTheme.motion.effects(),
        label = "tabTint",
    )
    val interaction = remember { MutableInteractionSource() }
    // When a tab becomes the selected one its icon gives a small squash and pop, as the
    // drop lands on it. Not on first show, and not with reduce motion.
    val pop = remember { Animatable(1f) }
    val wasSelected = remember { booleanArrayOf(selected) }
    val reduced = MelodixTheme.motion.reduced
    LaunchedEffect(selected) {
        val becameSelected = selected && !wasSelected[0]
        wasSelected[0] = selected
        if (becameSelected && !reduced) {
            pop.snapTo(0.82f)
            pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 420f))
        }
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .pressScale(interaction)
            .clip(RoundedCornerShape(28.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .testTag(item.testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (selected) item.selectedIcon else item.icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .size(26.dp)
                .graphicsLayer {
                    val scale = pop.value * (1f + LensZoom * lens())
                    scaleX = scale
                    scaleY = scale
                },
        )
        Text(
            text = item.label,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                // The label fades and folds away as the bar shrinks, so the icon re-centres.
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val shown = 1f - compact().coerceIn(0f, 1f)
                    layout(placeable.width, (placeable.height * shown).roundToInt()) { placeable.place(0, 0) }
                }
                .graphicsLayer { alpha = (1f - compact() * 1.6f).coerceIn(0f, 1f) }
                .padding(top = 2.dp),
        )
    }
}
