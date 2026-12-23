package io.github.inoshmatheesha.melodix.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.player.SoundChoice
import io.github.inoshmatheesha.melodix.core.player.SoundGroup
import io.github.inoshmatheesha.melodix.core.player.SoundMix
import io.github.inoshmatheesha.melodix.core.player.SoundPreset
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSheet
import io.github.inoshmatheesha.melodix.core.ui.component.SegmentedPills
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the Sound sheet can do. */
internal class SoundActions(
    val pick: (SoundPreset) -> Unit = {},
    val strength: (Float) -> Unit = {},
    val tune: ((SoundMix) -> SoundMix) -> Unit = {},
    val reset: () -> Unit = {},
    val compare: (Boolean) -> Unit = {},
)

/**
 * The Sound sheet over Now Playing: the wave of what is heard, the presets as cards with
 * a wave of their own, and a page of sliders for the user's own mix. Holding the wave
 * plays the original for as long as it is held. Tapping the chosen card again, or the
 * round arrow, goes back to the original.
 */
@Composable
internal fun BoxScope.SoundSheet(
    visible: Boolean,
    choice: SoundChoice,
    comparing: Boolean,
    playing: Boolean,
    level: () -> Float,
    waveFrom: Color,
    waveTo: Color,
    actions: SoundActions,
    onDismiss: () -> Unit,
) {
    val motion = MelodixTheme.motion
    // Sideways the sheet is low and wide: the wave on the left, the cards on the right.
    val screen = LocalWindowInfo.current.containerDpSize
    val wide = screen.width > screen.height && screen.height < 480.dp
    BackHandler(enabled = visible, onBack = onDismiss)

    AnimatedVisibility(visible, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = stringResource(R.string.sound_close),
                    onClick = onDismiss,
                ),
        )
    }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomCenter).statusBarsPadding().navigationBarsPadding().padding(8.dp),
        enter = slideInVertically(motion.gentle()) { it + it / 8 },
        exit = slideOutVertically(motion.gentle()) { it + it / 8 },
    ) {
        val scope = rememberCoroutineScope()
        val pulled = remember { Animatable(0f) }
        val dismissAt = with(LocalDensity.current) { 90.dp.toPx() }
        DisposableEffect(Unit) { onDispose { actions.compare(false) } }
        GlassSheet(
            modifier = Modifier
                .widthIn(max = if (wide) 780.dp else 460.dp)
                .graphicsLayer { translationY = pulled.value }
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { scope.launch { pulled.snapTo((pulled.value + it).coerceAtLeast(0f)) } },
                    onDragStopped = { speed ->
                        if (pulled.value > dismissAt || speed > 1_500f) onDismiss() else pulled.animateTo(0f, motion.spatial())
                    },
                )
                // Taps between the controls must not reach the page behind.
                .pointerInput(Unit) { detectTapGestures {} }
                .testTag("sound_sheet")
                // Nothing of the player shows through behind the waves.
                .clip(RoundedCornerShape(MelodixCorners.ExtraLarge))
                .background(MaterialTheme.colorScheme.background),
            blurBackdrop = false,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                var page by rememberSaveable {
                    mutableIntStateOf(choice.preset?.group?.ordinal ?: if (choice.active) SoundGroup.entries.size else 0)
                }
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Column(Modifier.weight(0.8f)) {
                            HeardSound(choice, comparing, playing, level, waveFrom, waveTo, actions, waveHeight = 190.dp)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SoundPages(choice, page, { page = it }, actions)
                        }
                    }
                } else {
                    HeardSound(choice, comparing, playing, level, waveFrom, waveTo, actions, waveHeight = 96.dp)
                    SoundPages(choice, page, { page = it }, actions)
                }
            }
        }
    }
}

/** The name of what is heard, the way back to the original, and the wave. */
@Composable
private fun HeardSound(
    choice: SoundChoice,
    comparing: Boolean,
    playing: Boolean,
    level: () -> Float,
    waveFrom: Color,
    waveTo: Color,
    actions: SoundActions,
    waveHeight: Dp,
) {
    val motion = MelodixTheme.motion
    val haptics = LocalHapticFeedback.current
    val heard = if (comparing) SoundMix.Original else choice.mix
    Row(Modifier.fillMaxWidth().height(44.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val name = when {
            heard == SoundMix.Original -> R.string.sound_original
            else -> choice.preset?.let(::nameOf) ?: R.string.sound_own
        }
        AnimatedContent(
            targetState = name,
            modifier = Modifier.weight(1f),
            transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
            label = "soundName",
        ) {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("sound_name"),
            )
        }
        AnimatedVisibility(choice.active, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
            RoundButton(
                icon = Icons.Rounded.RestartAlt,
                contentDescription = stringResource(R.string.sound_reset),
                onClick = actions.reset,
                size = 40.dp,
                modifier = Modifier.testTag("sound_reset"),
            )
        }
    }

    val hold = stringResource(R.string.sound_compare)
    Box(
        Modifier
            .fillMaxWidth()
            .height(waveHeight)
            .pointerInput(Unit) {
                detectTapGestures(
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        actions.compare(true)
                    },
                    onPress = {
                        tryAwaitRelease()
                        actions.compare(false)
                    },
                )
            }
            .semantics { contentDescription = hold }
            .testTag("sound_wave")
            .liveWave(heard, playing, level, waveFrom, waveTo),
    )
}

/** The groups of presets and the user's own mix, a page each. */
@Composable
private fun SoundPages(choice: SoundChoice, page: Int, onPage: (Int) -> Unit, actions: SoundActions) {
    val motion = MelodixTheme.motion
    val haptics = LocalHapticFeedback.current

    SegmentedPills(
        options = listOf(R.string.sound_vibe, R.string.sound_space, R.string.sound_tone, R.string.sound_tempo, R.string.sound_yours)
            .map { stringResource(it) },
        selectedIndex = page,
        onSelect = onPage,
    )

    AnimatedContent(
        targetState = page,
        transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
        label = "soundPage",
    ) { shown ->
        // Every page is as tall, so the sheet stays where it is.
        Column(Modifier.fillMaxWidth().height(PageHeight), verticalArrangement = Arrangement.SpaceBetween) {
            val group = SoundGroup.entries.getOrNull(shown)
            if (group != null) {
                SoundPreset.entries.filter { it.group == group }.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { preset ->
                            PresetCard(preset, chosen = preset == choice.preset) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                if (preset == choice.preset) actions.reset() else actions.pick(preset)
                            }
                        }
                    }
                }
                val on by animateFloatAsState(if (choice.preset != null) 1f else 0.35f, motion.effects(), label = "strength")
                Row(Modifier.graphicsLayer { alpha = on }) {
                    SoundSlider(
                        label = stringResource(R.string.sound_strength),
                        value = if (choice.preset != null) choice.strength else 1f,
                        range = 0f..1f,
                        rest = 0f,
                        show = ::percent,
                        enabled = choice.preset != null,
                        tag = "sound_strength",
                        onChange = actions.strength,
                    )
                }
            } else {
                OwnMix(choice.mix, actions.tune)
            }
        }
    }
}

/** The sliders of the user's own mix. They start from what is heard. */
@Composable
private fun OwnMix(mix: SoundMix, tune: ((SoundMix) -> SoundMix) -> Unit) {
    val gap = Arrangement.spacedBy(18.dp)
    Row(horizontalArrangement = gap) {
        SoundSlider(stringResource(R.string.sound_speed), mix.speed, SoundMix.SPEEDS, 1f, ::times, "sound_speed") { v -> tune { it.copy(speed = v) } }
        SoundSlider(stringResource(R.string.sound_tempo), mix.tempo, SoundMix.SPEEDS, 1f, ::times, "sound_tempo") { v -> tune { it.copy(tempo = v) } }
    }
    Row(horizontalArrangement = gap) {
        SoundSlider(stringResource(R.string.sound_pitch), mix.pitch, SoundMix.PITCHES, 0f, ::signed, "sound_pitch", step = 1f) { v -> tune { it.copy(pitch = v) } }
        SoundSlider(stringResource(R.string.sound_bass), mix.bass, SoundMix.DECIBELS, 0f, ::signed, "sound_bass") { v -> tune { it.copy(bass = v) } }
    }
    Row(horizontalArrangement = gap) {
        SoundSlider(stringResource(R.string.sound_treble), mix.treble, SoundMix.DECIBELS, 0f, ::signed, "sound_treble") { v -> tune { it.copy(treble = v) } }
        SoundSlider(stringResource(R.string.sound_reverb), mix.reverb, 0f..1f, 0f, ::percent, "sound_reverb") { v -> tune { it.copy(reverb = v) } }
    }
    Row(horizontalArrangement = gap) {
        SoundSlider(stringResource(R.string.sound_echo), mix.echo, 0f..1f, 0f, ::percent, "sound_echo") { v -> tune { it.copy(echo = v) } }
        SoundSlider(stringResource(R.string.sound_orbit), mix.orbit, 0f..1f, 0f, ::percent, "sound_orbit") { v -> tune { it.copy(orbit = v) } }
    }
}

@Composable
private fun RowScope.PresetCard(preset: SoundPreset, chosen: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val motion = MelodixTheme.motion
    val interaction = remember { MutableInteractionSource() }
    val fill by animateFloatAsState(if (chosen) 1f else 0f, motion.effects(), label = "chosen")
    val shape = RoundedCornerShape(18.dp)
    val rest = MelodixTheme.colors.card
    Column(
        modifier = Modifier
            .weight(1f)
            .pressScale(interaction)
            .height(CardHeight)
            .clip(shape)
            .drawBehind { drawRect(lerp(rest, colors.primary, fill.coerceIn(0f, 1f))) }
            .clickable(interaction, ripple(), role = Role.RadioButton, onClick = onClick)
            .semantics { selected = chosen }
            .testTag("sound_${preset.name}")
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .stillWave(preset.mix) { lerp(colors.onSurface.copy(alpha = 0.62f), colors.onPrimary, fill.coerceIn(0f, 1f)) },
        )
        Text(
            stringResource(nameOf(preset)),
            style = MaterialTheme.typography.labelLarge,
            color = lerp(colors.onSurface, colors.onPrimary, fill.coerceIn(0f, 1f)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A thin slider with its name and value above. The line is lit from [rest] (where it does
 * nothing) to the value, and the finger catches a little at [rest].
 */
@Composable
private fun RowScope.SoundSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    rest: Float,
    show: (Float) -> String,
    tag: String,
    step: Float = 0f,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val change by rememberUpdatedState(onChange)
    val now by rememberUpdatedState(value)
    val span = range.endInclusive - range.start
    fun set(fraction: Float) {
        var v = range.start + fraction.coerceIn(0f, 1f) * span
        if (step > 0f) v = (v / step).roundToInt() * step
        if (abs(v - rest) < span * 0.025f) v = rest
        if (v == now) return
        if (v == rest) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        change(v)
    }
    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(show(value), style = MaterialTheme.typography.labelMedium, color = if (value == rest) colors.onSurfaceVariant else colors.primary)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(30.dp)
                .then(
                    if (!enabled) Modifier else Modifier
                        .pointerInput(range) { detectTapGestures { set(it.x / size.width) } }
                        .pointerInput(range) {
                            detectHorizontalDragGestures { touch, _ ->
                                touch.consume()
                                set(touch.position.x / size.width)
                            }
                        },
                )
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                    if (enabled) setProgress { set((it - range.start) / span); true }
                }
                .testTag(tag)
                .drawBehind {
                    val y = size.height / 2
                    val knob = 7.dp.toPx()
                    fun x(v: Float) = knob + (size.width - 2 * knob) * ((v - range.start) / span)
                    val line = 4.dp.toPx()
                    drawLine(Color.White.copy(alpha = 0.16f), Offset(line / 2, y), Offset(size.width - line / 2, y), line, StrokeCap.Round)
                    if (value != rest) drawLine(colors.primary, Offset(x(rest), y), Offset(x(value), y), line, StrokeCap.Round)
                    drawCircle(if (value == rest) Color.White else colors.primary, knob, Offset(x(value), y))
                },
        )
    }
}

private fun nameOf(preset: SoundPreset): Int = when (preset) {
    SoundPreset.Slowed -> R.string.sound_slowed
    SoundPreset.SlowedReverb -> R.string.sound_slowed_reverb
    SoundPreset.SpedUp -> R.string.sound_sped_up
    SoundPreset.Nightcore -> R.string.sound_nightcore
    SoundPreset.Orbit -> R.string.sound_orbit
    SoundPreset.ConcertHall -> R.string.sound_concert_hall
    SoundPreset.Dreamy -> R.string.sound_dreamy
    SoundPreset.NextRoom -> R.string.sound_next_room
    SoundPreset.DeepBass -> R.string.sound_deep_bass
    SoundPreset.ClearVoice -> R.string.sound_clear_voice
    SoundPreset.LoFi -> R.string.sound_lofi
    SoundPreset.Karaoke -> R.string.sound_karaoke
    SoundPreset.Practice -> R.string.sound_practice
    SoundPreset.Chill -> R.string.sound_chill
    SoundPreset.Upbeat -> R.string.sound_upbeat
    SoundPreset.Workout -> R.string.sound_workout
}

private fun percent(v: Float) = "${(v * 100).roundToInt()}%"
private fun times(v: Float) = "%.2f×".format(v)
private fun signed(v: Float) = v.roundToInt().let { if (it > 0) "+$it" else "$it" }

private val CardHeight = 78.dp
private val PageHeight = 220.dp
