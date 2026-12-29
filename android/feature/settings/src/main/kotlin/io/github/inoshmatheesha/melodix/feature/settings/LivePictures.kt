package io.github.inoshmatheesha.melodix.feature.settings

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.CoverShape
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSlide
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSlider
import io.github.inoshmatheesha.melodix.core.ui.component.SlideEnds
import io.github.inoshmatheesha.melodix.core.ui.component.rememberSlideState
import io.github.inoshmatheesha.melodix.core.ui.theme.AccentColors
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Crossfade as a picture: this song going down while the next one comes up. The handle
 * pulls the next song's full volume further away, so the overlap is as long as it looks.
 */
@Composable
internal fun CrossfadePicture(seconds: Int, onChange: (Int) -> Unit) {
    val range = 0f..AppSettings.MAX_CROSSFADE_SECONDS.toFloat()
    // Moves freely while dragging; saved when the finger lifts.
    var chosen by remember(seconds) { mutableFloatStateOf(seconds.toFloat()) }
    val slide = rememberSlideState(chosen, range)
    val whole = chosen.roundToInt()
    val valueText = if (whole == 0) stringResource(R.string.settings_crossfade_off) else stringResource(R.string.settings_seconds, whole)

    val accent = MaterialTheme.colorScheme.primary
    val thisSong = AccentColors.hueOf(accent)?.let { Color.hsl(it, 0.9f, 0.56f) } ?: MaterialTheme.colorScheme.primaryContainer
    val nextSong = accent.copy(alpha = 0.66f)

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.26f)),
    ) {
        PictureLabels(valueText = valueText, fraction = { slide.fraction })
        GlassSlide(
            slide = slide,
            value = chosen,
            onValueChange = { chosen = it },
            onValueChangeFinished = { onChange(chosen.roundToInt()) },
            label = stringResource(R.string.settings_crossfade),
            valueText = valueText,
            valueRange = range,
            stops = AppSettings.MAX_CROSSFADE_SECONDS,
            snap = true,
            ends = PictureEnds,
            knob = DpSize(26.dp, 26.dp),
            lifted = 1.7f,
            zoom = 1.35f,
            grip = true,
            modifier = Modifier.fillMaxWidth().height(76.dp).testTag("settings_crossfade"),
        ) {
            Box(
                Modifier.fillMaxSize().drawWithCache {
                    val going = Path()
                    val coming = Path()
                    val top = 6.dp.toPx()
                    val floor = size.height - 12.dp.toPx()
                    onDrawBehind {
                        val start = size.width * PICTURE_SIDE
                        val end = start + (size.width - start * 2f) * slide.fraction
                        val middle = (start + end) / 2f
                        going.rewind()
                        going.moveTo(0f, top)
                        going.lineTo(start, top)
                        going.cubicTo(middle, top, middle, floor, end, floor)
                        going.lineTo(0f, floor)
                        going.close()
                        coming.rewind()
                        coming.moveTo(size.width, top)
                        coming.lineTo(end, top)
                        coming.cubicTo(middle, top, middle, floor, start, floor)
                        coming.lineTo(size.width, floor)
                        coming.close()
                        drawPath(going, thisSong)
                        drawPath(coming, nextSong)
                        val line = 3.dp.toPx()
                        val past = 3.dp.toPx()
                        drawRoundRect(
                            Color.White,
                            Offset(end - line / 2f, top - past),
                            Size(line, floor - top + past * 2f),
                            CornerRadius(line / 2f),
                        )
                    }
                },
            )
        }
    }
}

/** "This song" and "Next song" in the corners, and the overlap's length above the overlap. */
@Composable
private fun PictureLabels(valueText: String, fraction: () -> Float) {
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Layout(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 9.dp),
        content = {
            Text(stringResource(R.string.settings_crossfade_this), style = MaterialTheme.typography.labelMedium, color = soft, maxLines = 1)
            Text(stringResource(R.string.settings_crossfade_next), style = MaterialTheme.typography.labelMedium, color = soft, maxLines = 1)
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (first, next, value) = measurables.map { it.measure(loose) }
        val width = constraints.maxWidth
        val height = maxOf(first.height, next.height, value.height)
        layout(width, height) {
            first.place(0, (height - first.height) / 2)
            next.place(width - next.width, (height - next.height) / 2)
            val edge = 12.dp.toPx()
            val picture = width + edge * 2f
            val middle = picture * (PICTURE_SIDE + (1f - PICTURE_SIDE * 2f) * fraction() / 2f) - edge
            // Over the overlap's middle, but never on top of the two names.
            val from = first.width + edge
            val to = (width - next.width - edge - value.width).coerceAtLeast(from)
            value.place((middle - value.width / 2f).coerceIn(from, to).roundToInt(), (height - value.height) / 2)
        }
    }
}

/** How strongly the cover pulses: a small cover that beats that strongly, and the slider. */
@Composable
internal fun PulseStrengthRow(strength: Float, artwork: String?, onChange: (Float) -> Unit) {
    // Moves freely while dragging; saved when the finger lifts.
    var chosen by remember(strength) { mutableFloatStateOf(strength) }
    val slide = rememberSlideState(chosen, StrengthRange)
    val title = stringResource(R.string.settings_pulse_strength)
    val valueText = stringResource(R.string.settings_percent, (chosen * 100).roundToInt())
    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 18.dp, top = 6.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(TEXT_START), contentAlignment = Alignment.Center) {
            BeatingCover(artwork) { StrengthRange.start + (StrengthRange.endInclusive - StrengthRange.start) * slide.fraction }
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            GlassSlider(
                slide = slide,
                value = chosen,
                onValueChange = { chosen = it },
                onValueChangeFinished = { onChange(chosen) },
                label = title,
                valueText = valueText,
                valueRange = StrengthRange,
                stops = 9,
                modifier = Modifier.testTag("settings_pulse_strength"),
            )
        }
    }
}

/**
 * The cover of the song playing (or a record in the accent colour), beating as strongly
 * as [strength]. Bigger than the real pulse, which is made for a cover five times the
 * size. Still with reduce motion.
 */
@Composable
private fun BeatingCover(artwork: String?, strength: () -> Float) {
    val accent = MaterialTheme.colorScheme.primary
    val deep = MaterialTheme.colorScheme.primaryContainer
    val beat = if (MelodixTheme.motion.reduced) Still else rememberBeat()
    Box(Modifier.size(COVER), contentAlignment = Alignment.Center) {
        // A ring that leaves the cover on each beat.
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val t = beat()
                    val s = strength()
                    val scale = 1f + 0.42f * s * t
                    scaleX = scale
                    scaleY = scale
                    alpha = s * (1f - t) * 0.8f
                }
                .border(1.5.dp, accent, CircleShape),
        )
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = 1f + 0.2f * strength() * push(beat())
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            if (artwork != null) {
                CoverImage(artwork, contentDescription = null, shape = CoverShape.Round, modifier = Modifier.fillMaxSize())
            } else {
                Spacer(
                    Modifier.fillMaxSize().drawBehind {
                        val r = size.minDimension / 2f
                        drawCircle(deep, r)
                        for (ring in listOf(0.86f, 0.70f)) drawCircle(accent.copy(alpha = 0.22f), r * ring, style = Stroke(1.dp.toPx()))
                        drawCircle(accent, r * 0.46f)
                        drawCircle(deep, r * 0.12f)
                    },
                )
            }
        }
    }
}

/** Where in the beat it is now, 0..1, over and over. */
@Composable
private fun rememberBeat(): () -> Float {
    val time = rememberInfiniteTransition(label = "beat")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(BEAT_MS, easing = LinearEasing)), label = "beat")
    return remember(time) { { time.value } }
}

/** The end of a beat: the cover at rest, the ring gone. */
private val Still: () -> Float = { 1f }

/** One beat: out in a tenth of it, then ringing out. */
private fun push(t: Float): Float = if (t < 0.1f) t / 0.1f else exp(-(t - 0.1f) * 6f)

private val StrengthRange = 0.1f..1f

/** The part of the picture at each side where only one song plays. */
private const val PICTURE_SIDE = 0.15f
private val PictureEnds = SlideEnds(share = PICTURE_SIDE)

private val COVER = 44.dp

/** 100 beats a minute. */
private const val BEAT_MS = 600
