package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixLoader
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.semantics.selected
import io.github.inoshmatheesha.melodix.core.player.RepeatMode
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.roundToInt

/** Soft white fill of the round player buttons. */
internal val ButtonFill = Color.White.copy(alpha = 0.10f)
internal val ButtonEdge = Color.White.copy(alpha = 0.10f)

/**
 * Previous, play/pause and next. Play is the big rounded pill in the accent colour,
 * with a soft glow, as in the old app.
 */
@Composable
internal fun PlaybackButtons(
    isPlaying: Boolean,
    isLoading: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RoundButton(Icons.Rounded.SkipPrevious, stringResource(R.string.now_playing_previous), onPrevious, size = 56.dp)

        val interaction = remember { MutableInteractionSource() }
        val shape = RoundedCornerShape(26.dp)
        Box(
            modifier = Modifier
                .pressScale(interaction)
                .size(width = 96.dp, height = 70.dp)
                .dropShadow(shape, Shadow(radius = 22.dp, color = colors.primary.copy(alpha = 0.45f)))
                .clip(shape)
                .background(colors.primary.copy(alpha = 0.85f))
                .border(1.dp, Color.White.copy(alpha = 0.35f), shape)
                .clickable(interaction, ripple(color = colors.onPrimary), role = Role.Button, onClick = onPlayPause)
                .testTag("now_playing_play"),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading && !isPlaying) {
                // The Melodix loader (bars bounce like an equaliser), not a generic spinner.
                MelodixLoader(color = colors.onPrimary, modifier = Modifier.width(50.dp))
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(if (isPlaying) R.string.now_playing_pause else R.string.now_playing_play),
                    tint = colors.onPrimary,
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        RoundButton(Icons.Rounded.SkipNext, stringResource(R.string.now_playing_next), onNext, size = 56.dp)
    }
}

/**
 * A round, softly filled icon button. With [selected] (a switch that is on, like the
 * lyrics button) it fills white with a dark icon, with a small pop.
 */
@Composable
internal fun RoundButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    selected: Boolean? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val motion = MelodixTheme.motion
    val fill by animateFloatAsState(if (selected == true) 1f else 0f, motion.bouncy(), label = "selected")
    Box(
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.88f)
            .size(size)
            .clip(CircleShape)
            .background(ButtonFill)
            .drawBehind { if (fill > 0f) drawCircle(Color.White.copy(alpha = fill.coerceIn(0f, 1f))) }
            .border(1.dp, ButtonEdge, CircleShape)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription,
            tint = androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.onSurface, Color.Black, fill.coerceIn(0f, 1f)),
            modifier = Modifier
                .size(size * 0.48f)
                .graphicsLayer {
                    val pop = 0.9f + 0.1f * fill.coerceIn(0f, 1.2f)
                    scaleX = pop
                    scaleY = pop
                },
        )
    }
}

/**
 * The progress bar: one rounded line, bright for the part already played and dim for
 * the rest. It grows a little thicker while a finger is on it, so it is easy to see
 * where you are seeking.
 * Tap or drag along it to seek; while dragging, a chip shows the time under the finger.
 * Under it: time played on the left, song length (or time left, tap to switch) on the right.
 *
 * @param progress 0..1, read only while drawing.
 */
@Composable
internal fun SeekBar(
    progress: () -> Float,
    positionMs: Long,
    durationMs: Long,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    var scrub by remember { mutableStateOf<Float?>(null) }
    var showLeft by rememberSaveable { mutableStateOf(false) }
    val seek by rememberUpdatedState(onSeek)
    val lit = Color.White
    val dim = Color.White.copy(alpha = 0.22f)
    val seekLabel = stringResource(R.string.now_playing_seek)
    var barWidth by remember { mutableIntStateOf(0) }
    var chipAt by remember { mutableFloatStateOf(0f) }
    val chipAlpha by animateFloatAsState(if (scrub != null) 1f else 0f, label = "chip")

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .onSizeChanged { barWidth = it.width }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        seek((offset.x / size.width).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            scrub = (it.x / size.width).coerceIn(0f, 1f)
                            chipAt = scrub ?: 0f
                        },
                        onDragEnd = {
                            scrub?.let(seek)
                            scrub = null
                        },
                        onDragCancel = { scrub = null },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            scrub = (change.position.x / size.width).coerceIn(0f, 1f)
                            chipAt = scrub ?: 0f
                        },
                    )
                }
                .semantics {
                    contentDescription = seekLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(progress(), 0f..1f)
                    setProgress { seek(it.coerceIn(0f, 1f)); true }
                }
                .testTag("now_playing_progress")
                .drawBehind {
                    val shown = scrub ?: progress()
                    // chipAlpha goes 0 -> 1 while a finger is down: the line thickens with it.
                    val thickness = (LINE_DP + LINE_GROW_DP * chipAlpha).dp.toPx()
                    val y = size.height / 2
                    // The round ends stick out by half the thickness, so keep them inside.
                    val start = thickness / 2
                    val end = size.width - thickness / 2
                    drawLine(dim, Offset(start, y), Offset(end, y), thickness, StrokeCap.Round)
                    if (shown > 0f) {
                        drawLine(lit, Offset(start, y), Offset(start + (end - start) * shown, y), thickness, StrokeCap.Round)
                    }
                },
        ) {
            // The time chip above the finger while scrubbing.
            if (chipAlpha > 0f) {
                Text(
                    text = formatClock((chipAt * durationMs).toLong()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .offset { IntOffset((chipAt * barWidth).roundToInt() - 28.dp.roundToPx(), -34.dp.roundToPx()) }
                        .graphicsLayer {
                            alpha = chipAlpha
                            scaleX = 0.8f + 0.2f * chipAlpha
                            scaleY = 0.8f + 0.2f * chipAlpha
                        }
                        .width(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(vertical = 4.dp),
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            val timeStyle = MaterialTheme.typography.labelMedium
            val timeColor = MaterialTheme.colorScheme.onSurfaceVariant
            Text(formatClock(positionMs), style = timeStyle, color = timeColor, modifier = Modifier.weight(1f))
            Text(
                text = if (showLeft) "-" + formatClock(durationMs - positionMs) else formatClock(durationMs),
                style = timeStyle,
                color = timeColor,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(
                        onClickLabel = stringResource(if (showLeft) R.string.now_playing_show_length else R.string.now_playing_show_remaining),
                    ) { showLeft = !showLeft }
                    .padding(horizontal = 4.dp),
            )
        }
    }
}

/** The progress line's thickness, and how much thicker it gets while seeking. */
private const val LINE_DP = 4f
private const val LINE_GROW_DP = 2f

/**
 * The row under the progress bar, like the old app's: the volume gauge, the heart,
 * the song menu (add to playlist, download, share, ...) and the Queue pill.
 */
@Composable
internal fun PlayerActions(
    onQueue: () -> Unit,
    modifier: Modifier = Modifier,
    queueActive: Boolean = false,
    liked: Boolean = false,
    onLike: () -> Unit = {},
    onMore: () -> Unit = {},
) {
    val context = LocalContext.current
    val volume by rememberMediaVolume()
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val percent = (volume * 100).roundToInt()
        ActionPill(
            onClick = { showVolumePanel(context) },
            description = stringResource(R.string.now_playing_volume, percent),
            tag = "now_playing_volume",
        ) {
            VolumeGauge(level = { volume })
            Text("$percent%", style = MaterialTheme.typography.labelLarge)
        }
        HeartButton(liked = liked, onClick = onLike, tag = "now_playing_like")
        RoundButton(
            icon = Icons.Rounded.MoreHoriz,
            contentDescription = stringResource(R.string.now_playing_more),
            onClick = onMore,
            modifier = Modifier.testTag("now_playing_more"),
        )
        ActionPill(onClick = onQueue, description = null, tag = "now_playing_queue", selected = queueActive) {
            // While the queue is open, the icon sits in a filled white circle.
            val motion = MelodixTheme.motion
            val fill by animateFloatAsState(if (queueActive) 1f else 0f, motion.bouncy(), label = "queueActive")
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .graphicsLayer {
                        // A little pop as it fills.
                        val pop = 0.85f + 0.15f * fill
                        scaleX = pop
                        scaleY = pop
                    }
                    .drawBehind { drawCircle(Color.White.copy(alpha = fill.coerceIn(0f, 1f))) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.lerp(Color.White, Color.Black, fill.coerceIn(0f, 1f)),
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(stringResource(R.string.now_playing_queue), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * The heart: outlined, or filled white when the song is liked. Liking gives it a
 * small springy pop and a tick.
 */
@Composable
internal fun HeartButton(liked: Boolean, onClick: () -> Unit, tag: String, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val haptics = LocalHapticFeedback.current
    val motion = MelodixTheme.motion
    val pop = remember { androidx.compose.animation.core.Animatable(1f) }
    var lastLiked by remember { mutableStateOf(liked) }
    androidx.compose.runtime.LaunchedEffect(liked) {
        // Only a change pops (not the first look).
        if (liked && !lastLiked && !motion.reduced) {
            pop.snapTo(0.7f)
            pop.animateTo(1f, motion.bouncy())
        }
        lastLiked = liked
    }
    val interaction = remember { MutableInteractionSource() }
    val description = stringResource(if (liked) R.string.now_playing_unlike else R.string.now_playing_like)
    Box(
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.88f)
            .size(size)
            .clip(CircleShape)
            .background(ButtonFill)
            .border(1.dp, ButtonEdge, CircleShape)
            .clickable(interaction, ripple(), role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                onClick()
            }
            .semantics {
                contentDescription = description
                selected = liked
            }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .size(size * 0.48f)
                .graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                },
        )
    }
}

@Composable
private fun ActionPill(
    onClick: () -> Unit,
    description: String?,
    tag: String,
    selected: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .pressScale(interaction)
            .height(44.dp)
            .clip(CircleShape)
            .background(ButtonFill)
            .border(1.dp, ButtonEdge, CircleShape)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier)
            .testTag(tag)
            .padding(start = 8.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** A small speaker inside a ring that fills with the volume. */
@Composable
private fun VolumeGauge(level: () -> Float) {
    val track = Color.White.copy(alpha = 0.18f)
    val fill = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .size(30.dp)
            .drawBehind {
                val stroke = 2.5.dp.toPx()
                val inset = stroke / 2
                val arc = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
                drawArc(fill, -90f, 360f * level(), false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(15.dp))
    }
}

/**
 * Shuffle, repeat and autoplay (∞), shown when the queue is open. The one that is on
 * is white; switching springs between the two looks.
 */
@Composable
internal fun QueueModePills(
    shuffle: Boolean,
    repeat: RepeatMode,
    autoplay: Boolean,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onAutoplay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ModePill(
            icon = Icons.Rounded.Shuffle,
            description = stringResource(R.string.queue_shuffle),
            on = shuffle,
            onClick = onShuffle,
            tag = "queue_shuffle",
        )
        ModePill(
            icon = if (repeat == RepeatMode.One) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            description = stringResource(if (repeat == RepeatMode.One) R.string.queue_repeat_one else R.string.queue_repeat),
            on = repeat != RepeatMode.Off,
            onClick = onRepeat,
            tag = "queue_repeat",
        )
        ModePill(
            icon = Icons.Rounded.AllInclusive,
            description = stringResource(R.string.queue_autoplay),
            on = autoplay,
            onClick = onAutoplay,
            tag = "queue_autoplay_toggle",
        )
    }
}

@Composable
private fun RowScope.ModePill(icon: ImageVector, description: String, on: Boolean, onClick: () -> Unit, tag: String) {
    val interaction = remember { MutableInteractionSource() }
    val motion = MelodixTheme.motion
    val fill by animateFloatAsState(if (on) 1f else 0f, motion.effects(), label = "modePill")
    Box(
        modifier = Modifier
            .weight(1f)
            .pressScale(interaction)
            .height(40.dp)
            .clip(CircleShape)
            .drawBehind {
                drawRect(ButtonFill)
                drawRect(Color.White.copy(alpha = fill.coerceIn(0f, 1f)))
            }
            .border(1.dp, ButtonEdge, CircleShape)
            .clickable(interaction, ripple(), role = Role.Switch, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = on
            }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = androidx.compose.ui.graphics.lerp(Color.White, Color.Black, fill.coerceIn(0f, 1f)),
            modifier = Modifier.size(22.dp),
        )
    }
}
