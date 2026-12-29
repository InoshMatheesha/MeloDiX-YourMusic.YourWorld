package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.inoshmatheesha.melodix.core.player.SoundChoice
import io.github.inoshmatheesha.melodix.core.player.SoundMix
import io.github.inoshmatheesha.melodix.core.player.SoundPreset
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSlider
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.rememberSlideState
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.roundToInt

/** What the Sound sheet can do. */
internal class SoundActions(
    val pick: (SoundPreset) -> Unit = {},
    val pickOwn: () -> Unit = {},
    val strength: (Float) -> Unit = {},
    val tune: ((SoundMix) -> SoundMix) -> Unit = {},
    val reset: () -> Unit = {},
    val compare: (Boolean) -> Unit = {},
)

/**
 * The Sound sheet over Now Playing: every sound is a record, and the one in the middle of
 * the row plays. The first record is the original, the last one the user's own mix (once
 * there is one). "Your mix" turns the page to the sliders that make it. Holding the
 * middle record plays the original for as long as it is held.
 */
@Composable
internal fun BoxScope.SoundSheet(
    visible: Boolean,
    choice: SoundChoice,
    comparing: Boolean,
    actions: SoundActions,
    onDismiss: () -> Unit,
) {
    val motion = MelodixTheme.motion
    PlayerSheet(visible, stringResource(R.string.sound_close), "sound_sheet", onDismiss) { wide ->
        DisposableEffect(Unit) { onDispose { actions.compare(false) } }
        var mixing by rememberSaveable { mutableStateOf(false) }

        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sound_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            AnimatedVisibility(mixing && choice.active, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
                RoundButton(
                    icon = Icons.Rounded.RestartAlt,
                    contentDescription = stringResource(R.string.sound_reset),
                    onClick = actions.reset,
                    size = 40.dp,
                    modifier = Modifier.padding(end = 10.dp).testTag("sound_reset"),
                )
            }
            PillButton(
                text = stringResource(R.string.sound_own),
                onClick = { mixing = !mixing },
                selected = mixing,
                modifier = Modifier.testTag("sound_mix"),
            )
        }
        AnimatedContent(
            targetState = mixing,
            transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
            label = "soundPage",
        ) { sliders ->
            // Both pages are as tall, so the sheet stays where it is.
            val page = Modifier.fillMaxWidth().heightIn(min = if (wide) 180.dp else PageHeight)
            if (sliders) OwnMix(choice.mix, actions.tune, page) else Records(choice, comparing, actions, wide, page)
        }
    }
}

/** The records, the name of the one in the middle, and how strong it is. */
@Composable
private fun Records(choice: SoundChoice, comparing: Boolean, actions: SoundActions, wide: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val hasOwn = choice.own != SoundMix.Original
    val records = remember(hasOwn, colors.primary, colors.primaryContainer) {
        listOf(OriginalRecord) + PresetRecords + if (hasOwn) listOf(ownRecord(colors.primary, colors.primaryContainer)) else emptyList()
    }
    val chosen = when {
        choice.preset != null -> 1 + choice.preset!!.ordinal
        choice.active -> records.lastIndex
        else -> 0
    }
    val pager = rememberPagerState(initialPage = chosen) { records.size }
    // The sound was changed from elsewhere: its record comes to the middle.
    LaunchedEffect(chosen) { if (!pager.isScrollInProgress && pager.currentPage != chosen) pager.scrollToPage(chosen) }

    val row = @Composable { place: Modifier ->
        RecordRow(
            records = records,
            pager = pager,
            chosen = chosen,
            comparing = comparing,
            onRest = { at ->
                val record = records.getOrNull(at)
                val preset = record?.preset
                when {
                    preset != null -> actions.pick(preset)
                    at == 0 -> actions.reset()
                    record != null -> actions.pickOwn()
                }
            },
            onCompare = actions.compare,
            modifier = place,
        )
    }
    val about = @Composable {
        val middle = records.getOrElse(pager.currentPage) { OriginalRecord }
        val shown = if (comparing) OriginalRecord else middle
        Text(
            stringResource(shown.title),
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().testTag("sound_name"),
        )
        Text(
            stringResource(shown.line),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp),
        )
        val strong = middle.preset != null
        val on by animateFloatAsState(if (strong) 1f else 0.35f, MelodixTheme.motion.effects(), label = "strength")
        Row(Modifier.graphicsLayer { alpha = on }) {
            SoundSlider(
                label = stringResource(R.string.sound_strength),
                value = if (choice.preset != null) choice.strength else 1f,
                range = 0f..1f,
                show = ::percent,
                tag = "sound_strength",
                enabled = strong,
                onChange = actions.strength,
            )
        }
    }
    if (wide) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            row(Modifier.weight(1f))
            Column(Modifier.weight(1f).padding(horizontal = 18.dp)) { about() }
        }
    } else {
        Column(modifier) {
            row(Modifier.padding(top = 2.dp, bottom = 4.dp))
            Column(Modifier.padding(horizontal = 18.dp)) { about() }
        }
    }
}

/** The sliders of the user's own mix. They start from what is heard. */
@Composable
private fun OwnMix(mix: SoundMix, tune: ((SoundMix) -> SoundMix) -> Unit, modifier: Modifier) {
    Column(modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        val gap = Arrangement.spacedBy(20.dp)
        Row(horizontalArrangement = gap) {
            SoundSlider(stringResource(R.string.sound_speed), mix.speed, SoundMix.SPEEDS, ::times, "sound_speed", rest = 1f, steps = 20) { v -> tune { it.copy(speed = v) } }
            SoundSlider(stringResource(R.string.sound_tempo), mix.tempo, SoundMix.SPEEDS, ::times, "sound_tempo", rest = 1f, steps = 20) { v -> tune { it.copy(tempo = v) } }
        }
        Row(horizontalArrangement = gap) {
            SoundSlider(stringResource(R.string.sound_pitch), mix.pitch, SoundMix.PITCHES, ::signed, "sound_pitch", rest = 0f, steps = 12) { v -> tune { it.copy(pitch = v) } }
            SoundSlider(stringResource(R.string.sound_bass), mix.bass, SoundMix.DECIBELS, ::signed, "sound_bass", rest = 0f, steps = 24) { v -> tune { it.copy(bass = v) } }
        }
        Row(horizontalArrangement = gap) {
            SoundSlider(stringResource(R.string.sound_treble), mix.treble, SoundMix.DECIBELS, ::signed, "sound_treble", rest = 0f, steps = 24) { v -> tune { it.copy(treble = v) } }
            SoundSlider(stringResource(R.string.sound_reverb), mix.reverb, 0f..1f, ::percent, "sound_reverb", steps = 20) { v -> tune { it.copy(reverb = v) } }
        }
        Row(horizontalArrangement = gap) {
            SoundSlider(stringResource(R.string.sound_echo), mix.echo, 0f..1f, ::percent, "sound_echo", steps = 20) { v -> tune { it.copy(echo = v) } }
            SoundSlider(stringResource(R.string.sound_orbit), mix.orbit, 0f..1f, ::percent, "sound_orbit", steps = 20) { v -> tune { it.copy(orbit = v) } }
        }
    }
}

/**
 * The glass slider with its name and value above. With [steps] it only stops at those,
 * so [rest] (where it does nothing) is easy to find again.
 */
@Composable
private fun RowScope.SoundSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    show: (Float) -> String,
    tag: String,
    rest: Float = range.start,
    steps: Int? = null,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.weight(1f)) {
        Row {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(
                show(value),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = if (value == rest) colors.onSurfaceVariant else colors.primary,
            )
        }
        GlassSlider(
            slide = rememberSlideState(value, range),
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = {},
            label = label,
            valueText = show(value),
            valueRange = range,
            stops = steps ?: 10,
            snap = steps != null,
            rest = rest,
            enabled = enabled,
            modifier = Modifier.testTag(tag),
        )
    }
}

private fun percent(v: Float) = "${(v * 100).roundToInt()}%"
private fun times(v: Float) = "%.2f×".format(v)
private fun signed(v: Float) = v.roundToInt().let { if (it > 0) "+$it" else "$it" }

private val PageHeight = 312.dp
