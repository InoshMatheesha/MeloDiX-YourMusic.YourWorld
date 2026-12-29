package io.github.inoshmatheesha.melodix.feature.player

import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.player.SoundPreset
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * A sound as a record.
 *
 * @property rings the grooves that shine: the faster the sound, the more there are.
 */
internal class SoundRecord(
    val tag: String,
    @StringRes val title: Int,
    @StringRes val line: Int,
    val light: Color,
    val dark: Color,
    val rings: Int,
    val preset: SoundPreset? = null,
)

internal val OriginalRecord =
    SoundRecord("Original", R.string.sound_original, R.string.sound_original_line, Color(0xFF8D929C), Color(0xFF4A4E57), 4)

/** The mix the user made with the sliders, in the app's accent colour. */
internal fun ownRecord(accent: Color, dark: Color) = SoundRecord("Own", R.string.sound_own, R.string.sound_own_line, accent, dark, 5)

internal val PresetRecords = SoundPreset.entries.map { preset ->
    fun record(title: Int, line: Int, light: Long, dark: Long, rings: Int) =
        SoundRecord(preset.name, title, line, Color(light), Color(dark), rings, preset)
    when (preset) {
        SoundPreset.Slowed -> record(R.string.sound_slowed, R.string.sound_slowed_line, 0xFF6D7BFF, 0xFF2B2F86, 3)
        SoundPreset.SlowedReverb -> record(R.string.sound_slowed_reverb, R.string.sound_slowed_reverb_line, 0xFF9A7BFF, 0xFF3A2A7A, 3)
        SoundPreset.SpedUp -> record(R.string.sound_sped_up, R.string.sound_sped_up_line, 0xFFFFB45E, 0xFFB4532A, 7)
        SoundPreset.Nightcore -> record(R.string.sound_nightcore, R.string.sound_nightcore_line, 0xFFFF7AB6, 0xFF8A2A6C, 8)
        SoundPreset.Orbit -> record(R.string.sound_orbit, R.string.sound_orbit_line, 0xFF54D6D0, 0xFF1C5F7A, 5)
        SoundPreset.ConcertHall -> record(R.string.sound_concert_hall, R.string.sound_concert_hall_line, 0xFFF0C674, 0xFF6E4A24, 4)
        SoundPreset.Dreamy -> record(R.string.sound_dreamy, R.string.sound_dreamy_line, 0xFFB7A4FF, 0xFF5C4A9E, 3)
        SoundPreset.NextRoom -> record(R.string.sound_next_room, R.string.sound_next_room_line, 0xFF7F93A8, 0xFF33404F, 4)
        SoundPreset.DeepBass -> record(R.string.sound_deep_bass, R.string.sound_deep_bass_line, 0xFFFF6A5E, 0xFF6B1F2B, 4)
        SoundPreset.ClearVoice -> record(R.string.sound_clear_voice, R.string.sound_clear_voice_line, 0xFF8FE0FF, 0xFF2D6B94, 6)
        SoundPreset.LoFi -> record(R.string.sound_lofi, R.string.sound_lofi_line, 0xFFD9A27C, 0xFF5E4034, 4)
        SoundPreset.Karaoke -> record(R.string.sound_karaoke, R.string.sound_karaoke_line, 0xFFFF8FD0, 0xFF6A3A9A, 5)
        SoundPreset.Practice -> record(R.string.sound_practice, R.string.sound_practice_line, 0xFF8FD694, 0xFF2E6647, 5)
        SoundPreset.Chill -> record(R.string.sound_chill, R.string.sound_chill_line, 0xFF7FC7FF, 0xFF2F4F8F, 4)
        SoundPreset.Upbeat -> record(R.string.sound_upbeat, R.string.sound_upbeat_line, 0xFFFFD35E, 0xFFB5722A, 6)
        SoundPreset.Workout -> record(R.string.sound_workout, R.string.sound_workout_line, 0xFFFF8A4C, 0xFF93271F, 7)
    }
}

/**
 * The records in a row, to swipe through. The one in the middle is full size and is the
 * one that plays, once the row rests; the others are small beside it, and all of them
 * roll as the row moves.
 *
 * @param chosen the record that plays now. @param onRest a record came to rest in the middle.
 * @param comparing the original plays for now. @param onCompare the middle record is held
 * (the original plays), or let go.
 */
@Composable
internal fun RecordRow(
    records: List<SoundRecord>,
    pager: PagerState,
    chosen: Int,
    comparing: Boolean,
    onRest: (Int) -> Unit,
    onCompare: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val reduced = MelodixTheme.motion.reduced
    val latestChosen by rememberUpdatedState(chosen)
    val latestRest by rememberUpdatedState(onRest)
    val compare by rememberUpdatedState(onCompare)
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { if (it != latestChosen) latestRest(it) }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.drop(1).collect { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    }
    val hold = stringResource(R.string.sound_compare)

    BoxWithConstraints(modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pager,
            pageSize = PageSize.Fixed(RecordSize),
            contentPadding = PaddingValues(horizontal = ((maxWidth - RecordSize) / 2).coerceAtLeast(0.dp)),
            beyondViewportPageCount = 1,
            flingBehavior = PagerDefaults.flingBehavior(pager, PagerSnapDistance.atMost(5)),
            modifier = Modifier.testTag("sound_records"),
        ) { page ->
            val record = records.getOrNull(page) ?: return@HorizontalPager
            val title = stringResource(record.title)
            fun go() {
                scope.launch { if (reduced) pager.scrollToPage(page) else pager.animateScrollToPage(page) }
            }
            Box(
                Modifier
                    .padding(vertical = 14.dp)
                    .size(RecordSize)
                    .graphicsLayer {
                        // How far this record is from the middle, in records.
                        val away = page - (pager.currentPage + pager.currentPageOffsetFraction)
                        val near = 1f - abs(away).coerceAtMost(1f)
                        val size = 0.62f + 0.38f * near
                        scaleX = size
                        scaleY = size
                        alpha = 0.5f + 0.5f * near
                        translationX = -away.coerceIn(-1f, 1f) * 10.dp.toPx()
                        if (!reduced) rotationZ = away * 50f
                    }
                    .pointerInput(page) {
                        detectTapGestures(
                            onTap = { go() },
                            onLongPress = {
                                if (pager.settledPage == page) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    compare(true)
                                }
                            },
                            onPress = {
                                tryAwaitRelease()
                                compare(false)
                            },
                        )
                    }
                    .semantics {
                        contentDescription = title
                        role = Role.RadioButton
                        selected = page == chosen
                        onClick { go(); true }
                        if (page == chosen) onLongClick(hold) { compare(!comparing); true }
                    }
                    .testTag("sound_${record.tag}")
                    .disc(record),
            )
        }
    }
}

/** Draws [record], kept until it changes. */
private fun Modifier.disc(record: SoundRecord): Modifier = drawWithCache {
    // Drawn on a 120 wide square.
    val unit = size.minDimension / 120f
    val middle = Offset(size.width / 2, size.height / 2)
    val vinyl = Brush.linearGradient(listOf(record.light, record.dark), Offset.Zero, Offset(size.width, size.height))
    val groove = Stroke(1.3f * unit)
    // A slice of light, from the upper left to the top.
    val shine = Path().apply {
        moveTo(middle.x, middle.y)
        arcTo(Rect(middle, 58 * unit), -128f, 38f, forceMoveTo = false)
        close()
    }
    onDrawBehind {
        drawCircle(vinyl, 58 * unit, middle)
        for (i in 1..record.rings) {
            drawCircle(Color.White, (22 + i * 32f / (record.rings + 1)) * unit, middle, alpha = 0.28f, style = groove)
        }
        drawPath(shine, Color.White, alpha = 0.14f)
        drawCircle(Label, 19 * unit, middle)
        drawCircle(record.light, 5 * unit, middle)
    }
}

private val RecordSize = 132.dp
private val Label = Color(0xFF17181C)
