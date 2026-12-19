package io.github.inoshmatheesha.melodix.core.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Crossfade: the end of a song overlaps the start of the next one.
 *
 * A few seconds before the fade, a second, silent "tail" player opens the same song
 * at the point where the fade will start. When the main player gets there, the tail
 * takes over the old song's ending and fades it out, while the main player moves on to
 * the next song and fades it in. The old song still plays to its very end: nothing is
 * cut, it only gets quieter.
 *
 * If the tail is not ready in time (slow network), there is simply no fade this time.
 */
@UnstableApi
internal class Crossfader(
    private val main: ExoPlayer,
    private val prefs: PlaybackPrefs,
    private val scope: CoroutineScope,
    /** Makes a player for the tail: same sources, no audio focus of its own. */
    private val makeTail: () -> ExoPlayer,
    /** Where a song's music starts (after a talking intro, see [SongOnly]). */
    private val startOf: (mediaId: String) -> Long = { 0L },
    /** Where the current song's music ends (before talking at the end, see [SongOnly]). */
    private val endOf: (mediaId: String, durationMs: Long) -> Long = { _, durationMs -> durationMs },
) {
    private var tail: ExoPlayer? = null
    /** The song the tail was opened for. */
    private var tailFor: String? = null
    private var fadeStartedAt = 0L
    private var fadeMs = 0L
    private var fading = false
    private var watch: Job? = null

    init {
        main.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                    )
                ) {
                    onPlayStateChanged()
                }
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) onSongChanged(player.currentMediaItem?.mediaId)
            }
        })
    }

    /**
     * Paused by the user, or by a call or another app (audio focus): a fade in progress
     * just finishes. Buffering does not count as paused (the next song is often still
     * loading when the fade starts).
     */
    private fun onPlayStateChanged() {
        val paused = !main.playWhenReady ||
            main.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (paused) {
            if (fading) finish()
            watch?.cancel()
            return
        }
        if (watch?.isActive == true) return
        watch = scope.launch {
            while (isActive) {
                tick()
                delay(if (fading) FADE_STEP_MS else CHECK_MS)
            }
        }
    }

    /** The main player's song changed: a tail opened for another song goes. */
    private fun onSongChanged(mediaId: String?) {
        if (!fading && tailFor != null && tailFor != mediaId) dropTail()
    }

    fun release() {
        watch?.cancel()
        dropTail()
        main.volume = 1f
    }

    private fun tick() {
        if (fading) return stepFade()
        val id = main.currentMediaItem?.mediaId ?: return dropTail()
        // The song's end is where its music ends: talking after it is not faded, it is left out.
        val duration = main.duration.takeIf { it != C.TIME_UNSET }?.let { endOf(id, it) } ?: return
        val fade = CrossfadeRules.fadeMsFor(prefs.crossfadeMs(), duration)
        val canFade = fade > 0 &&
            main.repeatMode != Player.REPEAT_MODE_ONE &&
            main.hasNextMediaItem()
        if (!canFade) return dropTail()
        when (CrossfadeRules.phase(leftMs = duration - main.currentPosition, fadeMs = fade)) {
            CrossfadeRules.Phase.Wait -> dropTail()
            CrossfadeRules.Phase.Prepare -> if (tailFor != id) openTail(id, duration - fade)
            CrossfadeRules.Phase.Fade -> {
                val t = tail
                if (t != null && tailFor == id && t.playbackState == Player.STATE_READY) {
                    startFade(t, fade)
                } else {
                    // Not ready in time: no fade this time, the song just ends.
                    dropTail()
                }
            }
        }
    }

    private fun openTail(id: String, fromMs: Long) {
        dropTail()
        val item = main.currentMediaItem ?: return
        tail = makeTail().apply {
            volume = 0f
            setMediaItem(item, fromMs)
            playWhenReady = false
            prepare()
        }
        tailFor = id
    }

    private fun startFade(t: ExoPlayer, fade: Long) {
        // The tail picks up the old song where the main player is now (it already
        // waits there, give or take one check; a seek would make it buffer again)...
        val drift = main.currentPosition - t.currentPosition
        if (drift !in -MAX_DRIFT_MS..MAX_DRIFT_MS) t.seekTo(main.currentPosition)
        t.volume = 1f
        t.play()
        // ...and the main player moves on, starting silent (after the next song's intro, if it talks).
        main.volume = 0f
        val next = main.nextMediaItemIndex
        main.seekTo(next, startOf(main.getMediaItemAt(next).mediaId))
        fading = true
        fadeMs = fade
        fadeStartedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "Crossfade of ${fade}ms into ${main.currentMediaItem?.mediaId}")
    }

    private fun stepFade() {
        val progress = (SystemClock.elapsedRealtime() - fadeStartedAt).toFloat() / fadeMs
        val t = tail
        if (progress >= 1f || t == null || t.playbackState == Player.STATE_ENDED) return finish()
        main.volume = CrossfadeRules.fadeIn(progress)
        t.volume = CrossfadeRules.fadeOut(progress)
    }

    private fun finish() {
        fading = false
        main.volume = 1f
        dropTail()
    }

    private fun dropTail() {
        tail?.release()
        tail = null
        tailFor = null
    }

    private companion object {
        const val TAG = "MelodixCrossfade"
        const val CHECK_MS = 200L
        const val FADE_STEP_MS = 30L
        /** How far apart the two players may be at the hand-over without a seek. */
        const val MAX_DRIFT_MS = 400L
    }
}

/** The crossfade's decisions, kept apart so they can be tested without a player. */
internal object CrossfadeRules {

    /** Songs shorter than this never fade (jingles, intros, sound effects). */
    const val MIN_SONG_MS = 30_000L

    /** How long before the fade the tail opens the song (time to buffer). */
    const val PREPARE_LEAD_MS = 5_000L

    enum class Phase { Wait, Prepare, Fade }

    /** The fade for a song of [durationMs]: the setting, at most a third of the song, 0 = none. */
    fun fadeMsFor(settingMs: Long, durationMs: Long): Long = when {
        settingMs <= 0 || durationMs < MIN_SONG_MS -> 0
        else -> minOf(settingMs, durationMs / 3)
    }

    /** What to do with [leftMs] of the song left. */
    fun phase(leftMs: Long, fadeMs: Long): Phase = when {
        leftMs <= fadeMs -> Phase.Fade
        leftMs <= fadeMs + PREPARE_LEAD_MS -> Phase.Prepare
        else -> Phase.Wait
    }

    /** Equal-power curves: the loudness stays even through the fade. [p] is 0..1. */
    fun fadeIn(p: Float): Float = sin(p.coerceIn(0f, 1f) * PI / 2).toFloat()

    fun fadeOut(p: Float): Float = cos(p.coerceIn(0f, 1f) * PI / 2).toFloat()
}
