package io.github.inoshmatheesha.melodix.feature.home.radio

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.VolunteerActivism
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.inoshmatheesha.melodix.core.data.radio.RadioDial
import io.github.inoshmatheesha.melodix.core.data.radio.Station
import io.github.inoshmatheesha.melodix.core.data.radio.StationKind
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.home.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** The red of "On air", as on Windows. */
internal val OnAirRed = Color(0xFFFF453A)

/** A station's colour: its place on the band walks round the colour wheel. */
internal fun stationColor(frequency: Float, saturation: Float = 0.62f, value: Float = 0.92f): Color =
    Color.hsv(RadioDial.hue(frequency) * 360f, saturation, value)

internal fun Station.icon(): ImageVector = when (kind) {
    StationKind.You -> Icons.Rounded.AutoAwesome
    StationKind.Discovery -> Icons.Rounded.Explore
    StationKind.Liked -> Icons.Rounded.Favorite
    StationKind.Artist -> Icons.Rounded.Mic
    StationKind.Mood -> when (id) {
        "mood:chill" -> Icons.Rounded.NightsStay
        "mood:focus" -> Icons.Rounded.Headphones
        "mood:workout" -> Icons.Rounded.LocalFireDepartment
        "mood:throwback" -> Icons.Rounded.History
        "mood:love" -> Icons.Rounded.VolunteerActivism
        "mood:sinhala" -> Icons.Rounded.Public
        else -> Icons.Rounded.Radio
    }
}

/**
 * The radio button next to Home's greeting. While a station plays, rings ripple out
 * of it in the station's colour and a red dot glows, like a studio's "On air" light.
 */
@Composable
internal fun OnAirButton(onAir: Station?, live: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val tint = onAir?.let { stationColor(it.frequency) }
    val label = if (onAir != null) stringResource(R.string.radio_open_on_air, onAir.name) else stringResource(R.string.radio_open)
    Box(
        modifier = modifier
            .size(52.dp)
            .pressScale(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag("home_radio"),
        contentAlignment = Alignment.Center,
    ) {
        // Rings only while a station is heard: paused, the button rests (no frame is drawn).
        if (tint != null && live) Ripples(tint)
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(tint?.copy(alpha = 0.22f) ?: MelodixTheme.colors.card)
                .border(1.dp, tint?.copy(alpha = 0.55f) ?: MelodixTheme.colors.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Radio,
                contentDescription = null,
                tint = tint ?: MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
        if (onAir != null) {
            OnAirDot(
                live = live,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp),
            )
        }
    }
}

/** Two rings that grow out of the button and fade, one after the other. */
@Composable
private fun Ripples(color: Color) {
    val clock = onAirClock(live = true)
    Canvas(Modifier.size(52.dp)) {
        val t = (clock.longValue % RIPPLE_MS) / RIPPLE_MS.toFloat()
        val base = 22.dp.toPx()
        repeat(2) { i ->
            val p = (t + i * 0.5f) % 1f
            drawCircle(
                color = color.copy(alpha = (1f - p) * 0.45f),
                radius = base + p * 4.dp.toPx(),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}

/** A small red light that breathes while a station is heard, and stays lit while paused. */
@Composable
internal fun OnAirDot(live: Boolean, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    val clock = onAirClock(live)
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                alpha = if (live) 0.725f + 0.275f * cos(2 * PI * (clock.longValue % GLOW_MS) / GLOW_MS).toFloat() else 1f
            }
            .clip(CircleShape)
            .background(OnAirRed)
            .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape),
    )
}

/** "● ON AIR" in red while a station plays, "OFF AIR" in grey otherwise. */
@Composable
internal fun OnAirPill(on: Boolean, live: Boolean, modifier: Modifier = Modifier) {
    val color = if (on) OnAirRed else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (on) OnAirDot(live, size = 7.dp) else Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(
            text = stringResource(if (on) R.string.radio_on_air else R.string.radio_off_air).uppercase(),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
            color = color,
        )
    }
}

/**
 * The FM band, 87.5 to 108 MHz, with a dot for each station. Dragging moves the red
 * needle (a tick is felt at each station passed); letting go, or tapping, tunes to
 * the station nearest the needle.
 */
@Composable
internal fun FmDial(
    stations: List<Station>,
    frequency: Float,
    onAirId: String?,
    onPreview: (Float) -> Unit,
    onPick: (Station) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val tickColor = MaterialTheme.colorScheme.onSurface
    val currentStations by rememberUpdatedState(stations)
    val preview by rememberUpdatedState(onPreview)
    val pick by rememberUpdatedState(onPick)
    // The band numbers are laid out once, not on every frame the needle moves.
    val labels = remember(labelStyle) { (88..108 step 4).associateWith { measurer.measure(it.toString(), labelStyle) } }
    val near = RadioDial.nearest(stations, frequency)
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(RadioDial.fraction(frequency)) }
    // The needle glides to a new station; while a finger holds it, it follows the finger.
    val glide = animateFloatAsState(RadioDial.fraction(frequency), label = "needle")
    val description = stringResource(R.string.radio_dial, RadioDial.label(frequency), near?.name.orEmpty())

    fun fractionAt(x: Float, width: Float, pad: Float) = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(86.dp)
            .semantics { contentDescription = description }
            .testTag("radio_dial")
            .pointerInput(Unit) {
                val pad = 14.dp.toPx()
                detectTapGestures { pos ->
                    val f = RadioDial.frequencyAt(fractionAt(pos.x, size.width.toFloat(), pad))
                    RadioDial.nearest(currentStations, f)?.let {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        pick(it)
                    }
                }
            }
            .pointerInput(Unit) {
                val pad = 14.dp.toPx()
                var lastNear: String? = null
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        dragging = true
                        dragFraction = fractionAt(pos.x, size.width.toFloat(), pad)
                    },
                    onDragEnd = {
                        dragging = false
                        RadioDial.nearest(currentStations, RadioDial.frequencyAt(dragFraction))?.let(pick)
                        lastNear = null
                    },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    dragFraction = fractionAt(change.position.x, size.width.toFloat(), pad)
                    val f = RadioDial.frequencyAt(dragFraction)
                    val n = RadioDial.nearest(currentStations, f)
                    // The tuner above only changes when the needle passes a station: tell it then, not on every move.
                    if (n?.id != lastNear) {
                        lastNear = n?.id
                        n?.let { preview(it.frequency) }
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    }
                }
            },
    ) {
        val pad = 14.dp.toPx()
        val w = size.width - 2 * pad
        val xOf = { f: Float -> pad + RadioDial.fraction(f) * w }
        val bottom = size.height - 18.dp.toPx()

        // Ticks every 0.2 MHz on the even tenths (88.0, 88.2 …; stations sit between, on the odd
        // tenths, as on a real FM band), taller every whole MHz, numbered every 4.
        for (tenths in 876..1080 step 2) {
            val f = tenths / 10f
            val whole = tenths % 10 == 0
            val len = if (whole) 18.dp.toPx() else 9.dp.toPx()
            val x = xOf(f)
            drawLine(
                color = tickColor.copy(alpha = if (whole) 0.55f else 0.22f),
                start = Offset(x, bottom - len),
                end = Offset(x, bottom),
                strokeWidth = if (whole) 1.5.dp.toPx() else 1.dp.toPx(),
            )
            if (whole && (tenths / 10) % 4 == 0) {
                val text = labels.getValue(tenths / 10)
                drawText(text, topLeft = Offset(x - text.size.width / 2f, bottom + 3.dp.toPx()))
            }
        }
        // A dot for each station, a ring round the one on air.
        for (s in stations) {
            val x = xOf(s.frequency)
            val c = stationColor(s.frequency)
            val y = bottom - 30.dp.toPx()
            drawCircle(c, radius = 4.dp.toPx(), center = Offset(x, y))
            if (s.id == onAirId) drawCircle(c, radius = 7.dp.toPx(), center = Offset(x, y), style = Stroke(1.5.dp.toPx()))
        }
        // The needle.
        // Read here, while drawing: a moving needle redraws the dial without recomposing it.
        val nx = pad + (if (dragging) dragFraction else glide.value) * w
        drawLine(OnAirRed.copy(alpha = 0.25f), Offset(nx, 2.dp.toPx()), Offset(nx, bottom), strokeWidth = 7.dp.toPx(), cap = StrokeCap.Round)
        drawLine(OnAirRed, Offset(nx, 2.dp.toPx()), Offset(nx, bottom), strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(OnAirRed, radius = 4.dp.toPx(), center = Offset(nx, 3.dp.toPx()))
    }
}

/**
 * A station: a square in its own colour with its icon, its frequency set big like a
 * radio display, and its name and line under it.
 */
@Composable
internal fun StationTile(
    station: Station,
    onAir: Boolean,
    live: Boolean,
    tuning: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val f = station.frequency
    val shape = RoundedCornerShape(MelodixCorners.Large)
    Column(
        modifier = modifier
            .width(TileSize)
            .pressScale(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .testTag("radio_station_${station.id}"),
    ) {
        Box(
            modifier = Modifier
                .size(TileSize)
                .clip(shape)
                .background(Brush.linearGradient(listOf(stationColor(f, 0.55f, 0.72f), stationColor(f, 0.75f, 0.30f))))
                .then(if (onAir) Modifier.border(2.dp, OnAirRed, shape) else Modifier)
                .drawBehind {
                    // Faint dial lines across the tile, like the face of a radio.
                    for (i in 1..6) {
                        val y = size.height * (0.30f + i * 0.07f)
                        drawLine(Color.White.copy(alpha = 0.05f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                }
                .padding(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(station.icon(), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            when {
                tuning -> CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.align(Alignment.TopEnd).size(18.dp),
                )
                onAir -> OnAirDot(live, Modifier.align(Alignment.TopEnd), size = 12.dp)
            }
            Row(modifier = Modifier.align(Alignment.BottomStart), verticalAlignment = Alignment.Bottom) {
                Text(
                    text = RadioDial.label(f),
                    style = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White, letterSpacing = (-0.5).sp),
                )
                Text(
                    text = stringResource(R.string.radio_fm),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
            }
        }
        Text(
            text = station.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = MelodixTheme.spacing.s),
        )
        if (station.about.isNotEmpty()) {
            Text(
                text = station.about,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}

internal val TileSize = 148.dp

/** A filled circle in the station's colour, for the tuner's play button. */
@Composable
internal fun RoundStationButton(color: Color, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(60.dp)
            .pressScale(interaction)
            .clip(CircleShape)
            .background(color)
            .clickable(interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private const val RIPPLE_MS = 2_400L
private const val GLOW_MS = 1_800L
private const val LIGHT_STEP_MS = 33L

/**
 * The time the on-air lights show, stepped 30 times a second and only ticking while
 * [live] (and motion is not reduced): read it while drawing, so only the light redraws.
 */
@Composable
private fun onAirClock(live: Boolean): LongState {
    val ms = remember { mutableLongStateOf(0L) }
    val animate = live && !MelodixTheme.motion.reduced
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (true) {
            // An endless animation: UI tests pause it (so the screen can settle), the app never does.
            val now = withInfiniteAnimationFrameMillis { it }
            val step = now / LIGHT_STEP_MS * LIGHT_STEP_MS
            if (step != ms.longValue) ms.longValue = step
        }
    }
    return ms
}
