package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
 * More last). The selected tab's icon rests on a round bubble of coloured glass. Touching
 * the bar lifts that bubble into a clear round lens (see [LiquidLens]): it slides under the
 * finger, enlarges and bends the icons below it, and they take the accent colour exactly
 * where the glass covers them. Letting go selects the tab under it. A tab's label makes
 * room while the glass is over it.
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
    val scope = rememberCoroutineScope()
    val lens = rememberLiquidLens(selectedIndex.coerceAtLeast(0))
    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestPill by rememberUpdatedState(pill)
    // The choice on its way to the page: a newer one replaces it.
    val choosing = remember { arrayOfNulls<Job>(1) }
    val select = { index: Int ->
        lens.settle(index)
        choosing[0]?.cancel()
        choosing[0] = scope.launch {
            lens.arrive(index)
            latestOnSelect(index)
            lens.returnIfUnselected { latestSelected }
        }
    }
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
        // The lens and the tabs sit on top of the glass, not inside it, so the lens can
        // stand out past the bar as it lifts. While folding they are cut to the glass.
        Box(
            modifier = Modifier
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .requiredWidth(fullWidth)
                .fillMaxHeight()
                .graphicsLayer {
                    // Slide Home to the centre of the circle as it folds.
                    val p = pill().coerceIn(0f, 1f)
                    val inset = LiquidLens.INSET.dp.toPx()
                    val firstTabCentre = inset + (size.width - inset * 2f) / items.size / 2f
                    val shift = (size.height / 2f - firstTabCentre) * p
                    translationX = shift
                    clip = p > 0f
                    if (clip) {
                        val glassWidth = size.width + (size.height - size.width) * p
                        shape = GlassCut(left = -shift, width = glassWidth)
                    }
                }
                .pointerInput(items.size) {
                    val inset = LiquidLens.INSET.dp.toPx()
                    val last = items.size - 1
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // Folded, only Home is left: a plain button.
                        if (latestPill() > 0.5f) return@awaitEachGesture
                        val tab = (size.width - inset * 2f) / items.size
                        val start = ((down.position.x - inset) / tab).toInt().coerceIn(0, last)
                        var over = start
                        var dragging = false
                        var chosen = false
                        down.consume()
                        lens.press(start)
                        if (start != latestSelected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        try {
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes
                                    .firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    // Already consumed here means the system took the touch away.
                                    chosen = !change.isConsumed
                                    change.consume()
                                    break
                                }
                                change.consume()
                                val moved = change.position.x - down.position.x
                                if (!dragging && abs(moved) > viewConfiguration.touchSlop) dragging = true
                                if (dragging) {
                                    // Its middle goes under the finger, wherever on the tab that came down.
                                    val at = ((change.position.x - inset) / tab - 0.5f).coerceIn(0f, last.toFloat())
                                    lens.follow(at)
                                    if (at.roundToInt() != over) {
                                        over = at.roundToInt()
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    }
                                }
                            }
                        } finally {
                            if (chosen) select(over) else lens.settle(latestSelected.coerceAtLeast(0))
                        }
                    }
                },
        ) {
            // Everything below is remembered: choosing a tab happens in the same frame as
            // building its page, so the bar must have next to nothing to redo then.
            val density = LocalDensity.current
            // Read only while drawing, so the whole animation never recomposes the bar.
            val frame = remember(density, fullWidth, items.size, compact, pill) {
                {
                    with(density) {
                        val inset = LiquidLens.INSET.dp.toPx()
                        LiquidLens.frame(
                            position = lens.position.value,
                            lift = lens.lift.value,
                            speed = lens.position.velocity,
                            pop = lens.pop.value,
                            tab = (fullWidth.toPx() - inset * 2f) / items.size,
                            inset = inset,
                            barHeight = (MelodixChrome.TabBarHeight - TabBarShrink * compact()).toPx(),
                            dp = this.density,
                            fold = pill().coerceIn(0f, 1f),
                        )
                    }
                }
            }
            val lensAlpha = remember(pill) {
                Modifier.graphicsLayer { alpha = if (latestSelected == 0) 1f else fadeWithPill(pill) }
            }
            val colors = LensColors.of(MaterialTheme.colorScheme.primary)
            val latestSelect by rememberUpdatedState(select)
            val tabs = remember(items) { items }

            Box(Modifier.matchParentSize().then(remember(frame, lensAlpha, colors) { lensAlpha.lensRest(frame, colors) }))
            // The tabs, with a hole where the lens is...
            Row(remember(frame) { Modifier.fillMaxSize().lensHole(frame).padding(horizontal = LiquidLens.INSET.dp) }) {
                tabs.forEachIndexed { index, item ->
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .weight(1f)
                            // Only Home is left in the circle: the other tabs fade out.
                            .then(if (index == 0) Modifier else Modifier.graphicsLayer { alpha = fadeWithPill(pill) })
                            // Touches are the bar's (above); this serves TalkBack, keyboards
                            // and the folded circle.
                            .clickable(interactionSource = interaction, indication = null, role = Role.Tab) { latestSelect(index) }
                            .semantics { this.selected = index == selectedIndex }
                            .testTag(item.testTag),
                    ) {
                        BottomBarTab(item, item.icon, MaterialTheme.colorScheme.onSurface, compact, lens, index)
                    }
                }
            }
            // ...and the same tabs in the glass's own colour, seen only through the lens.
            val ink = remember(frame, colors) { Modifier.lensInk(frame, colors) }
            LensTabs(tabs, compact, lens, Modifier.matchParentSize().then(lensAlpha).throughLens(frame).then(ink))
            Box(Modifier.matchParentSize().then(remember(frame, lensAlpha) { lensAlpha.lensShine(frame) { lens.sweep }.lensRim(frame) }))
        }
    }
}

/** Every tab once more, for the lens to show; [lensInk] gives them their colour. */
@Composable
private fun LensTabs(items: List<BottomBarItem>, compact: () -> Float, lens: LiquidLensState, modifier: Modifier) {
    Row(modifier.padding(horizontal = LiquidLens.INSET.dp).clearAndSetSemantics {}) {
        items.forEachIndexed { index, item ->
            BottomBarTab(item, item.selectedIcon, Color.White, compact, lens, index, Modifier.weight(1f))
        }
    }
}

/** From the bar's edge to the middle of its first or last tab, for a bar [barWidth] wide. */
fun tabCentreFromEdge(barWidth: Dp, tabs: Int): Dp = LiquidLens.INSET.dp + (barWidth - LiquidLens.INSET.dp * 2) / tabs / 2

/** How much bigger the icon on the resting bubble is. */
private const val RestingIconGrowth = 0.1f

/** The glass's outline while it folds into the circle, in the tab layer's own space. */
private class GlassCut(private val left: Float, private val width: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(left, 0f, left + width, size.height, CornerRadius(size.height / 2f)))
}

/** Fully there at 0, gone a little after half way to the circle. */
private fun fadeWithPill(pill: () -> Float): Float = (1f - pill() * 1.7f).coerceIn(0f, 1f)

@Composable
private fun BottomBarTab(
    item: BottomBarItem,
    icon: ImageVector,
    tint: Color,
    compact: () -> Float,
    lens: LiquidLensState,
    index: Int,
    modifier: Modifier = Modifier,
) {
    // How tall the label is now, for centring the icon without it.
    val labelHeight = remember { mutableIntStateOf(0) }
    Column(
        modifier = modifier
            .fillMaxSize()
            // Under the glass the label fades and the icon moves to the middle, a little bigger
            // while it rests. Only drawn that way: nothing is measured again as the lens slides.
            .graphicsLayer {
                val over = LiquidLens.over(lens.position.value, index)
                val grown = 1f + RestingIconGrowth * over * (1f - lens.lift.value.coerceIn(0f, 1f))
                scaleX = grown
                scaleY = grown
                translationY = labelHeight.intValue / 2f * over * grown
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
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
                    labelHeight.intValue = (placeable.height * shown).roundToInt()
                    layout(placeable.width, labelHeight.intValue) { placeable.place(0, 0) }
                }
                .graphicsLayer {
                    val over = LiquidLens.over(lens.position.value, index)
                    alpha = (1f - compact() * 1.6f).coerceIn(0f, 1f) * (1f - over * 1.8f).coerceIn(0f, 1f)
                }
                .padding(top = 2.dp),
        )
    }
}
