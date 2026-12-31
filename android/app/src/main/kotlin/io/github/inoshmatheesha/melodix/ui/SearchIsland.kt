package io.github.inoshmatheesha.melodix.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSurface
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import kotlin.math.roundToInt

/**
 * Home's search pill. Scrolling down does not hide it: it shrinks into a small glass
 * "island" just under the status bar (the long hint turns into "Search"), and grows
 * back into the full pill on the way up. It follows the finger ([fraction] 0 = full
 * pill, 1 = island) and, when the scroll stops half way, the shell springs it to the
 * nearer end. Everything moves while placing and drawing, so it never recomposes.
 *
 * @param fullTop where the full pill sits (below the status bar).
 * @param islandTop where the island sits.
 * @param account the round button right of the full pill; it fades away as the pill shrinks.
 */
@Composable
internal fun SearchIsland(
    fraction: () -> Float,
    fullTop: Dp,
    islandTop: Dp,
    hint: String,
    shortHint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    account: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    // The island hugs its icon and word, so it looks centred in any language.
    val shortStyle = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val shortWidth = remember(shortHint, shortStyle) { measurer.measure(shortHint, shortStyle).size.width }
    // The morph eases in and out, so the ends feel soft even while the finger drives it.
    fun morph() = FastOutSlowInEasing.transform(fraction().coerceIn(0f, 1f))

    if (account != null) {
        Box(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val side = MelodixChrome.SearchBarHeight.roundToPx()
                    val group = minOf(constraints.maxWidth - 2 * MelodixChrome.SideInset.roundToPx(), MelodixChrome.SearchBarMaxWidth.roundToPx())
                    val placeable = measurable.measure(Constraints.fixed(side, side))
                    val gone = fraction() > 0.5f
                    layout(constraints.maxWidth, fullTop.roundToPx() + side) {
                        // Out of reach once it has faded, so it never catches a tap.
                        if (!gone) placeable.place((constraints.maxWidth + group) / 2 - side, fullTop.roundToPx())
                    }
                }
                .graphicsLayer {
                    val p = morph()
                    alpha = (1f - p * 2f).coerceIn(0f, 1f)
                    scaleX = 1f - 0.3f * p
                    scaleY = scaleX
                },
        ) { account() }
    }
    val accountRoom = if (account != null) MelodixChrome.SearchBarHeight + AccountGap else 0.dp

    GlassSurface(
        modifier = modifier
            .layout { measurable, constraints ->
                val p = morph()
                val group = minOf(
                    constraints.maxWidth - 2 * MelodixChrome.SideInset.roundToPx(),
                    MelodixChrome.SearchBarMaxWidth.roundToPx(),
                )
                val fullWidth = group - accountRoom.roundToPx()
                val islandWidth = (ContentInset * 2 + IconSize + IconGap).toPx() + shortWidth
                val width = lerp(fullWidth.toFloat(), islandWidth.coerceAtMost(fullWidth.toFloat()), p).roundToInt()
                val height = lerp(MelodixChrome.SearchBarHeight.toPx(), IslandHeight.toPx(), p).roundToInt()
                val top = lerp(fullTop.toPx(), islandTop.toPx(), p).roundToInt()
                val placeable = measurable.measure(Constraints.fixed(width, height))
                layout(constraints.maxWidth, top + height) {
                    val fullStart = (constraints.maxWidth - group) / 2f
                    placeable.place(lerp(fullStart, (constraints.maxWidth - width) / 2f, p).roundToInt(), top)
                }
            }
            .pressScale(interaction, pressedScale = 0.96f)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = ContentInset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(IconGap),
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier
                    .size(IconSize)
                    .graphicsLayer {
                        // A touch smaller in the island.
                        val s = 1f - 0.12f * morph()
                        scaleX = s
                        scaleY = s
                    },
            )
            Box(modifier = Modifier.weight(1f)) {
                // The long hint fades out in the first half of the shrink, "Search" in after.
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer { alpha = (1f - morph() * 2f).coerceIn(0f, 1f) },
                )
                Text(
                    text = shortHint,
                    style = shortStyle,
                    color = colors.onSurface,
                    maxLines = 1,
                    modifier = Modifier.graphicsLayer {
                        val p = morph()
                        alpha = (p * 2f - 1f).coerceIn(0f, 1f)
                        translationY = (1f - p) * 6.dp.toPx()
                    },
                )
            }
        }
    }
}

private fun lerp(start: Float, stop: Float, fraction: Float) = start + (stop - start) * fraction

/** The island's height: a calm capsule, like a phone's camera island. Its width fits its content. */
private val IslandHeight = 40.dp
private val ContentInset = 16.dp
private val IconSize = 24.dp
private val IconGap = 12.dp

/** Between the full pill and the account circle. */
private val AccountGap = 8.dp
