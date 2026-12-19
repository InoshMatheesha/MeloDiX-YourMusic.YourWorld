package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.R

/**
 * The floating mini player above the tab bar: round cover with a progress ring,
 * title + subtitle, then like, previous, play/pause and next. Stateless: the app feeds it.
 * In the slim row (while a page scrolls) only play/pause stays.
 *
 * @param progress 0..1, read only while drawing so playback ticks never recompose.
 */
@Composable
fun MiniPlayer(
    title: String,
    subtitle: String,
    artwork: Any?,
    isPlaying: Boolean,
    isLiked: Boolean,
    progress: () -> Float,
    onLike: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    compact: () -> Float = { 0f },
) {
    val colors = MaterialTheme.colorScheme
    val ringTrack = Color.White.copy(alpha = 0.14f)
    val ringColor = colors.primary
    val interaction = remember { MutableInteractionSource() }

    // Thick glass: song titles must stay readable over busy lists.
    GlassSurface(
        thick = true,
        // The caller sizes it (the shell shrinks it into the slim row while scrolling).
        modifier = modifier
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 5.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Cover inside a thin progress ring.
            Box(
                modifier = Modifier
                    .size(50.dp)
                    // A bit smaller in the slim row.
                    .graphicsLayer {
                        val s = 1f - 0.1f * compact()
                        scaleX = s
                        scaleY = s
                    }
                    .drawBehind {
                        val stroke = 2.5.dp.toPx()
                        val inset = stroke / 2
                        val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                        val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                        drawArc(ringTrack, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                        drawArc(
                            color = ringColor,
                            startAngle = -90f,
                            sweepAngle = 360f * progress().coerceIn(0f, 1f),
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                CoverImage(
                    model = artwork,
                    contentDescription = null,
                    shape = CoverShape.Round,
                    modifier = Modifier.size(42.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                // A long title scrolls by itself.
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    modifier = Modifier.fadingMarquee(edge = 8.dp, moving = isPlaying),
                )
                // In the slim row only the title is left: the artist line fades and folds away.
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .foldAway(vertical = true, fraction = compact),
                )
            }
            // The buttons sit close together, so the title keeps its room.
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Like and previous: not in the slim row, they fade and fold away.
                MelodixIconButton(
                    icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = stringResource(if (isLiked) R.string.core_ui_unlike else R.string.core_ui_like),
                    onClick = onLike,
                    size = ButtonSize,
                    modifier = Modifier
                        .foldAway(vertical = false, fraction = compact)
                        .semantics { selected = isLiked }
                        .testTag("mini_like"),
                )
                MelodixIconButton(
                    icon = Icons.Rounded.SkipPrevious,
                    contentDescription = stringResource(R.string.core_ui_previous),
                    onClick = onPrevious,
                    size = ButtonSize,
                    modifier = Modifier
                        .foldAway(vertical = false, fraction = compact)
                        .testTag("mini_previous"),
                )
                MelodixIconButton(
                    icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(if (isPlaying) R.string.core_ui_pause else R.string.core_ui_play),
                    onClick = onPlayPause,
                    size = ButtonSize,
                    modifier = Modifier.testTag("mini_play"),
                )
                MelodixIconButton(
                    icon = Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.core_ui_next),
                    onClick = onNext,
                    size = ButtonSize,
                    modifier = Modifier
                        .foldAway(vertical = false, fraction = compact)
                        .testTag("mini_next"),
                )
            }
        }
    }
}

/** The mini player's buttons: a little smaller than elsewhere, as four share the row. */
private val ButtonSize = 42.dp

/**
 * Fades this out and folds its height (or width) to nothing as [fraction] goes 0 → 1,
 * in the layout and draw phases only (no recomposition).
 */
internal fun Modifier.foldAway(vertical: Boolean, fraction: () -> Float): Modifier = this
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val keep = 1f - fraction().coerceIn(0f, 1f)
        val w = if (vertical) placeable.width else (placeable.width * keep).roundToInt()
        val h = if (vertical) (placeable.height * keep).roundToInt() else placeable.height
        layout(w, h) { placeable.place(0, 0) }
    }
    .graphicsLayer { alpha = (1f - fraction() * 2f).coerceIn(0f, 1f) }
