package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Values and places on a slider, kept apart so they can be tested. */
internal object SlideMath {
    fun fraction(value: Float, range: ClosedFloatingPointRange<Float>): Float =
        ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)

    /** The value at [fraction]; with [snap] only the [stops] + 1 even values can be chosen. */
    fun value(fraction: Float, range: ClosedFloatingPointRange<Float>, stops: Int, snap: Boolean): Float {
        val f = fraction.coerceIn(0f, 1f)
        val at = if (snap) stop(f, stops).toFloat() / stops else f
        return range.start + (range.endInclusive - range.start) * at
    }

    /** The stop nearest to [fraction], 0..[stops]. */
    fun stop(fraction: Float, stops: Int): Int = (fraction.coerceIn(0f, 1f) * stops).roundToInt()
}

/** Where a slider's knob can go: from [margin] + [share] of the width, to as far from the other end. */
data class SlideEnds(val margin: Dp = 0.dp, val share: Float = 0f) {
    internal fun x(fraction: Float, width: Float, density: Density): Float {
        val start = start(width, density)
        return start + (width - start * 2f) * fraction
    }

    internal fun fraction(x: Float, width: Float, density: Density): Float {
        val start = start(width, density)
        return ((x - start) / (width - start * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    private fun start(width: Float, density: Density) = with(density) { margin.toPx() } + width * share
}

/** Where a slider's knob is and how it moves; read [fraction] only while placing or drawing. */
@Stable
class SlideState internal constructor(start: Float, private val scope: CoroutineScope) {
    internal val place = Glide(start, scope)
    internal val lift = Glide(0f, scope)

    /** The knob now, 0..1. While dragged it is right under the finger, also between two stops. */
    val fraction: Float get() = place.value.coerceIn(0f, 1f)

    internal var held = false
        private set
    internal var reduced = false
    private var lifting: Job? = null

    /** A finger came down. It may only be scrolling the page, so the glass waits a moment. */
    internal fun touch() {
        lifting?.cancel()
        lifting = scope.launch {
            delay(TOUCH_MS)
            raise()
        }
    }

    /** The knob goes with the finger. */
    internal fun follow(to: Float) {
        if (!held) {
            held = true
            lifting?.cancel()
            raise()
        }
        move(to, Follow)
    }

    /** Let go, or tapped: slide to [to], then the glass turns back into a knob. */
    internal fun settle(to: Float) {
        held = false
        lifting?.cancel()
        raise()
        move(to, Travel)
        lifting = scope.launch {
            snapshotFlow { abs(place.value - to) < 0.01f && lift.value > lift.target - 0.05f }.first { it }
            sink()
        }
    }

    /** The touch was not for the slider after all. */
    internal fun drop() {
        held = false
        lifting?.cancel()
        sink()
    }

    /** The value changed somewhere else. */
    internal fun show(to: Float) {
        if (!held && abs(place.target - to) > 0.0005f) move(to, Travel)
    }

    private fun raise() {
        if (!reduced) lift.to(1f, Raise)
    }

    private fun sink() {
        if (reduced) lift.jumpTo(0f) else lift.to(0f, Sink)
    }

    private fun move(to: Float, spring: FloatSpringSpec) {
        if (reduced) place.jumpTo(to) else place.to(to, spring)
    }

    private companion object {
        const val TOUCH_MS = 70L
        val Travel = FloatSpringSpec(dampingRatio = 0.9f, stiffness = 420f)
        val Follow = FloatSpringSpec(dampingRatio = 0.95f, stiffness = 2600f)
        val Raise = FloatSpringSpec(dampingRatio = 0.75f, stiffness = 1100f)
        val Sink = FloatSpringSpec(dampingRatio = 1f, stiffness = 700f)
    }
}

@Composable
fun rememberSlideState(value: Float, valueRange: ClosedFloatingPointRange<Float> = 0f..1f): SlideState {
    val fraction = SlideMath.fraction(value, valueRange)
    val scope = rememberCoroutineScope()
    val slide = remember { SlideState(fraction, scope) }
    val reduced = MelodixTheme.motion.reduced
    SideEffect { slide.reduced = reduced }
    LaunchedEffect(fraction) { slide.show(fraction) }
    return slide
}

/**
 * Something to slide over: [content] with a white knob on it that lifts into clear glass
 * under the finger (the tab bar's lens), enlarging and bending what is below it.
 * Up and down still scrolls the page.
 *
 * @param stops how many steps there are from end to end; each one ticks under the finger.
 * @param snap whether only those steps can be chosen.
 * @param lifted how much bigger the knob is as glass. @param zoom how much the glass enlarges.
 * @param enabled false: it only shows its value.
 * @param grip two small lines on the knob, for one that has no track to explain it.
 * @param content drawn twice (plain, and through the glass), so it must only draw.
 */
@Composable
fun GlassSlide(
    slide: SlideState,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    label: String,
    valueText: String,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    stops: Int = 10,
    snap: Boolean = false,
    ends: SlideEnds = SlideEnds(),
    knob: DpSize = DpSize(44.dp, 28.dp),
    lifted: Float = 1.38f,
    zoom: Float = 1.6f,
    grip: Boolean = false,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val latestValue by rememberUpdatedState(value)
    val latestChange by rememberUpdatedState(onValueChange)
    val latestFinished by rememberUpdatedState(onValueChangeFinished)

    // Chosen without dragging: by a tap, a key or TalkBack.
    val choose = { fraction: Float ->
        val new = SlideMath.value(fraction, valueRange, stops, snap)
        slide.settle(SlideMath.fraction(new, valueRange))
        latestChange(new)
        latestFinished()
    }

    val frame = remember(density, slide, ends, knob, lifted, zoom) {
        {
            with(density) {
                val up = slide.lift.value.coerceAtLeast(0f)
                val grown = 1f + (lifted - 1f) * up
                val stretch = STRETCH * (abs(slide.place.velocity) / FULL_SPEED).coerceIn(0f, 1f) * up
                LiquidLens.Frame(
                    centerX = ends.x(slide.fraction, size.width.toFloat(), density),
                    centerY = size.height / 2f,
                    halfWidth = knob.width.toPx() / 2f * grown * (1f + stretch),
                    halfHeight = knob.height.toPx() / 2f * grown * (1f - stretch / 2f),
                    lift = up.coerceAtMost(1f),
                    magnify = zoom,
                )
            }
        }
    }

    Box(
        modifier = modifier
            .onSizeChanged { size = it }
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, if (snap) stops - 1 else 0)
                if (enabled) {
                    setProgress { target ->
                        choose(SlideMath.fraction(target, valueRange))
                        true
                    }
                } else {
                    disabled()
                }
            }
            .onKeyEvent { event ->
                if (!enabled) return@onKeyEvent false
                val step = when (event.key) {
                    Key.DirectionRight -> 1
                    Key.DirectionLeft -> -1
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) {
                    choose((SlideMath.fraction(latestValue, valueRange) + step.toFloat() / stops).coerceIn(0f, 1f))
                }
                true
            }
            .focusable(enabled)
            .pointerInput(slide, ends, valueRange, stops, snap, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val width = this.size.width.toFloat()
                    val knobX = ends.x(slide.fraction, width, this)
                    // Taken by the knob, it keeps its place under the finger instead of jumping to it.
                    val grab = if (abs(down.position.x - knobX) <= knob.width.toPx() * 0.75f) knobX - down.position.x else 0f
                    var stop = SlideMath.stop(slide.fraction, stops)
                    var last = slide.fraction
                    var used = false
                    fun follow(x: Float) {
                        used = true
                        last = ends.fraction(x + grab, width, this)
                        slide.follow(last)
                        val now = SlideMath.stop(last, stops)
                        if (now != stop) {
                            stop = now
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                        val new = SlideMath.value(last, valueRange, stops, snap)
                        if (new != latestValue) latestChange(new)
                    }
                    slide.touch()
                    try {
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        if (drag != null) {
                            follow(drag.position.x)
                            horizontalDrag(drag.id) {
                                follow(it.position.x)
                                it.consume()
                            }
                        } else {
                            // Lifted in place is a tap; anything else was the page scrolling.
                            val up = currentEvent.changes.firstOrNull { it.id == down.id }
                            if (up != null && !up.pressed && !up.isConsumed) {
                                up.consume()
                                follow(up.position.x)
                            }
                        }
                    } finally {
                        if (used) {
                            val new = SlideMath.value(last, valueRange, stops, snap)
                            slide.settle(SlideMath.fraction(new, valueRange))
                            latestFinished()
                        } else {
                            slide.drop()
                        }
                    }
                }
            },
    ) {
        Box(Modifier.matchParentSize().lensHole(frame)) { content() }
        Box(Modifier.matchParentSize().then(remember(frame) { Modifier.glassBody(frame) }))
        Box(Modifier.matchParentSize().throughLens(frame).clearAndSetSemantics {}) { content() }
        Box(Modifier.matchParentSize().then(remember(frame) { Modifier.lensRim(frame) }))
        Knob(knob, grip, frame)
    }
}

/** The white knob: solid at rest, it clears away as the glass lifts. */
@Composable
private fun Knob(knob: DpSize, grip: Boolean, frame: () -> LiquidLens.Frame) {
    val mark = MaterialTheme.colorScheme.onPrimary
    Box(
        Modifier
            .size(knob)
            .graphicsLayer {
                val f = frame()
                translationX = f.centerX - size.width / 2f
                translationY = f.centerY - size.height / 2f
                scaleX = f.halfWidth * 2f / size.width
                scaleY = f.halfHeight * 2f / size.height
                alpha = 1f - f.lift
                shape = CircleShape
                clip = true
                shadowElevation = 3.dp.toPx() * (1f - f.lift)
            }
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(Color.White, KnobShade)))
                if (grip) {
                    val half = size.height * 0.15f
                    for (side in listOf(-1, 1)) {
                        val x = center.x + side * 2.5.dp.toPx()
                        drawLine(mark, Offset(x, center.y - half), Offset(x, center.y + half), 1.8.dp.toPx(), StrokeCap.Round)
                    }
                }
            },
    )
}

/** A breath of white, so the glass also shows where there is nothing under it. */
private fun Modifier.glassBody(frame: () -> LiquidLens.Frame): Modifier = drawBehind {
    val f = frame()
    drawRoundRect(Color.White.copy(alpha = 0.09f * f.lift), f.topLeft, f.size, f.corner)
}

/**
 * The Melodix slider: a slim track in the accent colour with the liquid glass knob of
 * [GlassSlide]. The track is as wide as the slider is measured.
 *
 * @param rest the value that does nothing: the track is lit from there.
 */
@Composable
fun GlassSlider(
    slide: SlideState,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    label: String,
    valueText: String,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    stops: Int = 10,
    snap: Boolean = false,
    enabled: Boolean = true,
    rest: Float = valueRange.start,
) {
    val accent = MaterialTheme.colorScheme.primary
    val deep = lerp(accent, MaterialTheme.colorScheme.primaryContainer, 0.35f)
    val track = MelodixTheme.colors.pressed
    GlassSlide(
        slide = slide,
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        label = label,
        valueText = valueText,
        valueRange = valueRange,
        stops = stops,
        snap = snap,
        enabled = enabled,
        ends = SliderEnds,
        modifier = modifier
            .fillMaxWidth()
            // The glass is bigger than the knob: room for it past both ends of the track.
            .layout { measurable, constraints ->
                val room = SliderRoom.roundToPx()
                val placeable = measurable.measure(
                    constraints.copy(minWidth = constraints.maxWidth + room * 2, maxWidth = constraints.maxWidth + room * 2),
                )
                layout(constraints.maxWidth, placeable.height) { placeable.place(-room, 0) }
            }
            .height(48.dp),
    ) {
        Box(
            Modifier.fillMaxSize().drawBehind {
                val thick = 6.dp.toPx()
                val round = CornerRadius(thick / 2f)
                val left = SliderRoom.toPx()
                val top = (size.height - thick) / 2f
                val width = size.width - left * 2f
                val knob = SliderEnds.x(slide.fraction, size.width, this)
                val start = if (rest == valueRange.start) left else SliderEnds.x(SlideMath.fraction(rest, valueRange), size.width, this)
                val filled = abs(knob - start)
                drawRoundRect(track, Offset(left, top), Size(width, thick), round)
                if (filled >= 1f) {
                    drawRoundRect(
                        Brush.horizontalGradient(listOf(deep, accent), startX = start, endX = knob),
                        Offset(minOf(start, knob), top), Size(filled, thick), round,
                    )
                }
            },
        )
    }
}

private val SliderRoom = 10.dp

/** At either end the knob's side is flush with the track's end. */
private val SliderEnds = SlideEnds(margin = SliderRoom + 22.dp)

private val KnobShade = Color(0xFFDFE8F3)

/** The most the glass stretches sideways, at [FULL_SPEED] track lengths a second. */
private const val STRETCH = 0.08f
private const val FULL_SPEED = 4f
