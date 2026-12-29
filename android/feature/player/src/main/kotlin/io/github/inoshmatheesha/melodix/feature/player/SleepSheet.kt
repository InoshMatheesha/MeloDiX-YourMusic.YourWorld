package io.github.inoshmatheesha.melodix.feature.player

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.player.Sleep
import io.github.inoshmatheesha.melodix.core.player.SleepRules
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** What the Sleep timer sheet can do. */
internal class SleepActions(
    val start: (minutes: Int) -> Unit = {},
    val startEndOfSong: () -> Unit = {},
    val cancel: () -> Unit = {},
)

/**
 * The sleep timer: a ring to turn, with a moon in it that grows from a thin crescent to
 * full. While it runs, the ring winds down with the time left, and turning it sets a new
 * time at once.
 */
@Composable
internal fun BoxScope.SleepSheet(
    visible: Boolean,
    sleep: Sleep,
    leftMs: () -> Long?,
    actions: SleepActions,
    onDismiss: () -> Unit,
) {
    PlayerSheet(visible, stringResource(R.string.sleep_close), "sleep_sheet", onDismiss) { wide ->
        val running = sleep != Sleep.Off
        var minutes by rememberSaveable { mutableIntStateOf(START_MINUTES) }
        var song by rememberSaveable { mutableStateOf(sleep == Sleep.EndOfSong) }

        val dial = @Composable { modifier: Modifier ->
            MoonDial(
                minutes = minutes,
                song = song,
                sleep = sleep,
                leftMs = leftMs,
                onTurn = {
                    minutes = it
                    song = false
                },
                onTurned = { if (running) actions.start(it) },
                modifier = modifier,
            )
        }
        val buttons = @Composable {
            PillButton(
                text = stringResource(R.string.sleep_this_song),
                onClick = {
                    song = !song
                    if (running) if (song) actions.startEndOfSong() else actions.start(minutes)
                },
                selected = song,
                modifier = Modifier.fillMaxWidth().height(46.dp).testTag("sleep_song"),
            )
            PillButton(
                text = stringResource(if (running) R.string.sleep_cancel else R.string.sleep_start),
                onClick = {
                    when {
                        running -> {
                            actions.cancel()
                            song = false
                        }
                        song -> actions.startEndOfSong()
                        else -> actions.start(minutes)
                    }
                },
                style = if (running) PillStyle.Tonal else PillStyle.Filled,
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("sleep_start"),
            )
        }
        if (wide) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                dial(Modifier.weight(1f))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                dial(Modifier.fillMaxWidth())
                Spacer(Modifier.height(2.dp))
                buttons()
            }
        }
    }
}

@Composable
private fun MoonDial(
    minutes: Int,
    song: Boolean,
    sleep: Sleep,
    leftMs: () -> Long?,
    onTurn: (Int) -> Unit,
    onTurned: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MelodixTheme.motion
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val timed = sleep is Sleep.At

    // Where the ring is, in minutes. Read only while drawing.
    val place = remember { Animatable(leftMs()?.let { it / 60_000f } ?: minutes.toFloat()) }
    var turning by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(minutes, timed, turning) {
        if (!timed && !turning) place.animateTo(minutes.toFloat(), motion.spatial())
    }
    LaunchedEffect(sleep, turning) {
        while (true) {
            now = System.currentTimeMillis()
            val left = leftMs()
            if (left != null && !turning) place.animateTo(left / 60_000f, motion.spatial())
            delay(1_000)
        }
    }

    val latestTurn by rememberUpdatedState(onTurn)
    val latestTurned by rememberUpdatedState(onTurned)
    val songNow by rememberUpdatedState(song)
    val ring by animateFloatAsState(if (song) 0f else 1f, motion.effects(), label = "ring")
    val moon = remember { derivedStateOf { (place.value / FULL_MOON).coerceIn(0f, 1f) } }
    val phase by animateFloatAsState(if (song) 1f else 0f, motion.gentle(), label = "phase")

    val left = if (timed && !turning) leftMs() else null
    val shown = if (left != null) SleepRules.minutesLeft(left) else minutes
    val clock = remember(context) { DateFormat.getTimeFormat(context) }.format(Date(now + (left ?: (minutes * 60_000L))))
    val big = if (song) stringResource(R.string.sleep_end_of_song) else sleepTime(shown)
    val small = when {
        song -> stringResource(R.string.sleep_then_stops)
        timed -> stringResource(R.string.sleep_stops_at, clock)
        else -> stringResource(R.string.sleep_until, clock)
    }

    // It has to fit in the ring, whatever the phone's text size is.
    val bigSize = with(LocalDensity.current) {
        (if (song) 22.dp else if (shown > 60 && shown % 60 != 0) 25.dp else 32.dp).toSp()
    }

    val accent = MaterialTheme.colorScheme.primary
    val night = lerp(accent, Night, 0.55f)
    val label = stringResource(R.string.sleep_title)

    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .widthIn(max = 270.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .semantics(mergeDescendants = true) {
                    contentDescription = label
                    stateDescription = "$big, $small"
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        shown.toFloat().coerceIn(DialMath.MIN.toFloat(), DialMath.MAX.toFloat()),
                        DialMath.MIN.toFloat()..DialMath.MAX.toFloat(),
                        (DialMath.MAX - DialMath.MIN) / DialMath.STEP - 1,
                    )
                    setProgress {
                        val new = DialMath.stepped(it)
                        latestTurn(new)
                        latestTurned(new)
                        true
                    }
                }
                .testTag("sleep_dial")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val middle = Offset(size.width / 2f, size.height / 2f)
                        val from = down.position - middle
                        // Only the ring turns; the middle still pulls the sheet down.
                        if (hypot(from.x, from.y) < size.width * RING * 0.68f) return@awaitEachGesture
                        down.consume()
                        turning = true
                        var at = DialMath.minutesAt(from.x, from.y)
                        // Not held at the ends: the finger comes back to where it let the ring go.
                        var total = DialMath.landed(at, if (songNow) 0f else place.value)
                        var step = if (songNow) 0 else DialMath.stepped(place.value)
                        fun turn() {
                            val to = total.coerceIn(DialMath.MIN.toFloat(), DialMath.MAX.toFloat())
                            scope.launch { if (motion.reduced) place.snapTo(to) else place.animateTo(to, Follow) }
                            val new = DialMath.stepped(to)
                            if (new != step) {
                                step = new
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                latestTurn(new)
                            }
                        }
                        try {
                            turn()
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (change.positionChanged()) {
                                    val p = change.position - middle
                                    val new = DialMath.minutesAt(p.x, p.y)
                                    total += DialMath.turned(at, new)
                                    at = new
                                    turn()
                                }
                                change.consume()
                                if (!change.pressed) break
                            }
                        } finally {
                            latestTurned(DialMath.stepped(total))
                            turning = false
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = size.minDimension * RING
                val thick = 12.dp.toPx()
                val turn = place.value.coerceIn(0f, DialMath.MAX.toFloat()) / DialMath.MAX
                drawCircle(Track, radius, style = Stroke(thick))

                val outer = radius - 20.dp.toPx()
                for (i in 0 until TICKS) {
                    val a = 2 * PI.toFloat() * i / TICKS
                    val direction = Offset(sin(a), -cos(a))
                    val inner = outer - (if (i % 6 == 0) 9 else 5).dp.toPx()
                    val lit = if (i <= turn * TICKS + 0.01f) ring else 0f
                    drawLine(
                        Color.White.copy(alpha = 0.2f + 0.55f * lit),
                        center + direction * inner, center + direction * outer, 2.dp.toPx(), StrokeCap.Round,
                    )
                }
                if (ring > 0f) {
                    drawArc(
                        Brush.linearGradient(listOf(night, accent), Offset(center.x - radius, center.y + radius), Offset(center.x + radius, center.y - radius)),
                        startAngle = -90f, sweepAngle = 360f * turn, useCenter = false,
                        topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                        alpha = ring, style = Stroke(thick, cap = StrokeCap.Round),
                    )
                    val a = 2 * PI.toFloat() * turn
                    val knob = center + Offset(sin(a), -cos(a)) * radius
                    drawCircle(Color.Black.copy(alpha = 0.22f * ring), 17.dp.toPx(), knob + Offset(0f, 1.5.dp.toPx()))
                    drawCircle(Color.White, 15.dp.toPx(), knob, alpha = ring)
                    drawCircle(KnobDot, 5.dp.toPx(), knob, alpha = ring)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val path = remember { Path() }
                Canvas(Modifier.size(50.dp)) {
                    drawCircle(Color.White.copy(alpha = 0.07f))
                    // The end of the song has the full moon.
                    drawMoon(path, moon.value + (1f - moon.value) * phase.coerceIn(0f, 1f), size.minDimension / 2 - 1.dp.toPx(), center)
                    drawPath(path, Moonlight)
                }
                Text(
                    big,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = bigSize,
                        lineHeight = bigSize * 1.2f,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    modifier = Modifier.padding(top = 10.dp).testTag("sleep_time"),
                )
                Text(small, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** The lit part of a moon: [full] 0 is a thin crescent, 1 the whole disc. */
private fun drawMoon(path: Path, full: Float, radius: Float, center: Offset) {
    path.rewind()
    // The edge of the shadow is half an ellipse: right of the middle first, then left of it.
    val edge = 0.75f - 1.75f * full
    path.arcTo(Rect(center, radius), -90f, 180f, forceMoveTo = true)
    val half = (abs(edge) * radius).coerceAtLeast(0.01f)
    path.arcTo(
        Rect(center.x - half, center.y - radius, center.x + half, center.y + radius),
        90f, if (edge > 0f) -180f else 180f, forceMoveTo = false,
    )
    path.close()
}

/** "45 min", "2 h", "1 h 5 min". */
@Composable
internal fun sleepTime(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.queue_minutes, minutes)
    minutes % 60 == 0 -> stringResource(R.string.sleep_hours, minutes / 60)
    else -> stringResource(R.string.sleep_hours_minutes, minutes / 60, minutes % 60)
}

/** What the moon button says while the timer runs, else null. */
@Composable
internal fun sleepLabel(sleep: Sleep, leftMs: () -> Long?): String? {
    val minutes by produceState(leftMs()?.let(SleepRules::minutesLeft) ?: 0, sleep) {
        while (sleep is Sleep.At) {
            leftMs()?.let { value = SleepRules.minutesLeft(it) }
            delay(1_000)
        }
    }
    return when (sleep) {
        Sleep.Off -> null
        Sleep.EndOfSong -> stringResource(R.string.sleep_end_of_song)
        is Sleep.At -> if (minutes > 0) sleepTime(minutes) else ""
    }
}

/** The moon at the top of the player. While the timer runs it is an accent pill with [label]. */
@Composable
internal fun SleepButton(label: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val motion = MelodixTheme.motion
    val interaction = remember { MutableInteractionSource() }
    val fill by animateFloatAsState(if (label != null) 1f else 0f, motion.effects(), label = "running")
    // Still there while the pill closes again.
    var last by remember { mutableStateOf(label.orEmpty()) }
    if (label != null) last = label
    val ink = lerp(colors.onSurface, colors.onPrimary, fill.coerceIn(0f, 1f))
    val title = stringResource(R.string.sleep_title)
    Row(
        modifier
            .pressScale(interaction, pressedScale = 0.92f)
            .height(40.dp)
            .clip(CircleShape)
            .background(ButtonFill)
            .drawBehind { if (fill > 0f) drawRect(colors.primary, alpha = fill.coerceIn(0f, 1f)) }
            .border(1.dp, ButtonEdge, CircleShape)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = title
                if (label != null) stateDescription = label
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        AnimatedVisibility(
            visible = label != null,
            enter = expandHorizontally(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkHorizontally(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            Text(
                last,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = ink,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 7.dp, end = 4.dp),
            )
        }
    }
}

/** The ring's radius, as a share of the dial's width. */
private const val RING = 112f / 270f
private const val TICKS = 24
private const val START_MINUTES = 45

/** The moon is full from here on. */
private const val FULL_MOON = 90f
private val Follow = spring<Float>(dampingRatio = 0.95f, stiffness = 2_600f)
private val Night = Color(0xFF2A3CFF)
private val Track = Color(0xFF3B3C42)
private val KnobDot = Color(0xFF0F2236)
private val Moonlight = Color(0xFFFDF3D7)
