package io.github.inoshmatheesha.melodix.core.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Crossfade: the end of a song overlaps the start of the next one.
 *
 * A few seconds before the fade, a second "tail" player opens the same song a little
 * ahead of the main player. It plays along muted, its sound is compared with the main
 * player's ([SongMatch]), and it is moved until both sound exactly the same moment of the
 * song. Then the tail takes over the old song's ending and fades it out, while the main
 * player moves on to the next song and fades it in. The old song still plays to its very
 * end: nothing is cut, it only gets quieter.
 *
 * The two must be at the same moment when the tail takes over: a tail that is behind
 * plays the last syllable again, one that is ahead skips a piece. If it is not there in
 * time (slow network), the fade starts later and is shorter, or there is none this time.
 */
@UnstableApi
internal class Crossfader(
    private val main: ExoPlayer,
    private val prefs: PlaybackPrefs,
    private val scope: CoroutineScope,
    /** What [main] is sounding. */
    private val mainPlace: SongPlace,
    /** Makes a player for the tail: same sources, no audio focus of its own. */
    private val makeTail: (SongPlace) -> ExoPlayer,
    /** Whether effects change the sound ([SoundMix]): two players then sound alike, not the same. */
    private val soundChanged: () -> Boolean = { false },
    /** Where a song's music starts (after a talking intro, see [SongOnly]). */
    private val startOf: (mediaId: String) -> Long = { 0L },
    /** Where the current song's music ends (before talking at the end, see [SongOnly]). */
    private val endOf: (mediaId: String, durationMs: Long) -> Long = { _, durationMs -> durationMs },
    /** Whether the music stops after this song (see [SleepStopper]): then nothing fades in. */
    private val endsHere: () -> Boolean = { false },
) {
    /** How loud both players are together, 0..1: the sleep timer turns it down. */
    var loudness = 1f
        set(value) {
            if (field == value) return
            field = value
            main.volume = mainShare * value
            tail?.volume = tailShare * value
        }
    private var mainShare = 1f
    private var tailShare = 0f

    private var tail: ExoPlayer? = null
    /** The song the tail was opened for. */
    private var tailFor: String? = null
    private var tailPlace = SongPlace()
    /** The tail plays along, muted. */
    private var tailRuns = false
    /** The same moment of the song in both players' counts, once it is found. */
    private var match: Match? = null
    private var matching: Job? = null
    /** How far the tail was ahead of the main player at the last checks, in samples. */
    private val leads = ArrayDeque<Long>()
    /** Steps done of the change from the main player to the tail, which sound the same now. */
    private var handOverStep = 0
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
                if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) {
                    // A new speed: a tail that is not heard yet starts again with it.
                    if (fading) tail?.playbackParameters = player.playbackParameters else dropTail()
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
            // A tail that plays along would run on without the main player.
            if (fading) finish() else if (tailRuns) dropTail()
            watch?.cancel()
            return
        }
        if (watch?.isActive == true) return
        watch = scope.launch {
            while (isActive) {
                tick()
                delay(
                    when {
                        handOverStep > 0 -> HAND_OVER_STEP_MS
                        // Also while the tail waits for the main player to get to it.
                        fading || tail != null -> FADE_STEP_MS
                        else -> CHECK_MS
                    },
                )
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
        share(main = 1f)
    }

    private fun tick() {
        if (fading) return stepFade()
        val id = main.currentMediaItem?.mediaId ?: return dropTail()
        // The song's end is where its music ends: talking after it is not faded, it is left out.
        val duration = main.duration.takeIf { it != C.TIME_UNSET }?.let { endOf(id, it) } ?: return
        val fade = CrossfadeRules.fadeMsFor(prefs.crossfadeMs(), duration)
        val canFade = fade > 0 &&
            main.repeatMode != Player.REPEAT_MODE_ONE &&
            main.hasNextMediaItem() &&
            !endsHere()
        if (!canFade) return dropTail()
        // In time to listen: a slowed song takes longer to get to its end.
        val speed = main.playbackParameters.speed
        val left = ((duration - main.currentPosition) / speed).toLong()
        when (CrossfadeRules.phase(leftMs = left, fadeMs = fade)) {
            CrossfadeRules.Phase.Wait, CrossfadeRules.Phase.TooLate -> dropTail()
            CrossfadeRules.Phase.Prepare -> {
                if (tailFor != id) openTail(id, duration - ((fade + CrossfadeRules.ALIGN_LEAD_MS) * speed).toLong())
                alignTail()
            }
            CrossfadeRules.Phase.Fade -> {
                val t = tail?.takeIf { tailFor == id } ?: return
                // Not at the same moment yet: a moment later, with a shorter fade.
                if (handOverStep > 0 || alignTail()) handOver(t, minOf(fade, left))
            }
        }
    }

    private fun openTail(id: String, fromMs: Long) {
        dropTail()
        val item = main.currentMediaItem ?: return
        tailPlace = SongPlace()
        tailShare = 0f
        tail = makeTail(tailPlace).apply {
            volume = 0f
            playbackParameters = main.playbackParameters
            setMediaItem(item, maxOf(fromMs, main.currentPosition + REOPEN_AHEAD_MS))
            playWhenReady = false
            prepare()
        }
        tailFor = id
        mainPlace.listening = true
        tailPlace.listening = true
    }

    /**
     * Brings the muted tail to the moment of the song the main player is at.
     * True when both sound the same, so the tail can take over unnoticed.
     */
    private fun alignTail(): Boolean {
        val t = tail ?: return false
        if (t.playbackState != Player.STATE_READY || !main.isPlaying) return false
        if (!tailRuns) {
            val ahead = t.currentPosition - main.currentPosition
            when {
                // The main player went past while the tail was loading: wait further on.
                ahead < 0 -> t.seekTo(main.currentPosition + REOPEN_AHEAD_MS)
                ahead <= START_WITHIN_MS -> {
                    t.play()
                    tailRuns = true
                }
            }
            return false
        }
        val same = match?.takeIf { it.mainRun === mainPlace.run && it.tailRun === tailPlace.run }
        if (same == null) {
            leads.clear()
            if (abs(t.currentPosition - main.currentPosition) > MAX_APART_MS) {
                // The user jumped, or a player had to load: start again further on.
                t.pause()
                t.seekTo(main.currentPosition + REOPEN_AHEAD_MS)
                tailRuns = false
            } else {
                findMatch()
            }
            return false
        }
        if (!tailPlace.settled) return false
        leads.addLast(lead(same) ?: return false)
        if (leads.size < CrossfadeRules.LEADS_NEEDED) return false
        val lead = CrossfadeRules.steadyLead(leads)
        if (lead == null) {
            // One of the two is still starting.
            leads.removeFirst()
            return false
        }
        leads.clear()
        if (abs(lead) <= CrossfadeRules.SAME_MOMENT) return true
        tailPlace.shiftBy(-lead)
        return false
    }

    /** Looks for the tail's sound in the main player's, away from the main thread. */
    private fun findMatch() {
        if (matching?.isActive == true) return
        val ofMain = mainPlace.heard() ?: return
        val ofTail = tailPlace.heard() ?: return
        if (ofMain.rate != ofTail.rate) return
        // Not the very start: a decoder needs a moment before it sounds right after a jump.
        val skip = ofTail.rate / 5
        val length = ofTail.rate * 2 / 5
        if (ofTail.sound.size < skip + length) return
        val nowMain = mainPlace.now() ?: return
        val nowTail = tailPlace.now() ?: return
        val changed = soundChanged()
        // Another tempo at the same pitch: the sound is cut and joined, by each player elsewhere.
        val stretched = main.playbackParameters.let { it.speed != it.pitch }
        // Where the tail's sound is if both are at the same moment now.
        val expected = (ofTail.from + skip - nowTail + nowMain - ofMain.from).toInt()
        val near = ofMain.rate * MAX_APART_MS.toInt() / 1000
        matching = scope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            val at = withContext(Dispatchers.Default) {
                val piece = ofTail.sound.copyOfRange(skip, skip + length)
                if (stretched) {
                    SongMatch.findStretched(piece, ofMain.sound, expected, ofMain.rate)
                } else {
                    SongMatch.find(piece, ofMain.sound, expected, within = if (changed) near else null)
                }
            }
            Log.i(TAG, "Compared the sound in ${SystemClock.elapsedRealtime() - startedAt}ms: ${if (at != null) "found" else "not found yet"}")
            if (at != null) {
                match = Match(ofMain.run, ofTail.run, mainAhead = ofMain.from + at - (ofTail.from + skip))
            } else {
                // The main player may still have to get there, or it is too quiet to tell.
                delay(MATCH_AGAIN_MS)
            }
        }
    }

    /** The main player's count is [mainAhead] higher than the tail's at the same moment of the song. */
    private class Match(val mainRun: Any, val tailRun: Any, val mainAhead: Long)

    /** How many samples the tail is ahead of the main player, or null when it cannot be told right now. */
    private fun lead(same: Match): Long? {
        repeat(3) {
            val before = mainPlace.now() ?: return null
            val tailNow = tailPlace.now() ?: return null
            // The mixer moved on in between: look again.
            if (mainPlace.now() == before) return tailNow + same.mainAhead - before
        }
        return null
    }

    /**
     * From the main player to the tail in a few short steps. Both sound the same, so
     * together they stay as loud as one, and there is no click.
     */
    private fun handOver(t: ExoPlayer, fade: Long) {
        handOverStep++
        val share = (handOverStep / HAND_OVER_STEPS.toFloat()).coerceAtMost(1f)
        share(main = 1f - share, tail = share)
        // One step more, so the last change of volume is heard before the main player moves on.
        if (handOverStep <= HAND_OVER_STEPS) return
        handOverStep = 0
        // The main player is silent now and moves on (after the next song's intro, if it talks).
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
        share(main = CrossfadeRules.fadeIn(progress), tail = CrossfadeRules.fadeOut(progress))
    }

    private fun finish() {
        fading = false
        share(main = 1f)
        dropTail()
    }

    private fun dropTail() {
        tail?.release()
        tail = null
        tailFor = null
        tailRuns = false
        matching?.cancel()
        match = null
        leads.clear()
        mainPlace.listening = false
        if (handOverStep > 0) {
            handOverStep = 0
            share(main = 1f)
        }
    }

    private fun share(main: Float, tail: Float = 0f) {
        mainShare = main
        tailShare = tail
        this.main.volume = main * loudness
        this.tail?.volume = tail * loudness
    }

    private companion object {
        const val TAG = "MelodixCrossfade"
        const val CHECK_MS = 200L
        /**
         * The tail starts when the main player is this close to it. Wider than the steps a
         * player's position moves in (a quarter of a second on some devices), or the position
         * can jump over it again and again. The two are lined up exactly after that.
         */
        const val START_WITHIN_MS = 350L
        const val FADE_STEP_MS = 30L
        /** How far ahead of the main player the tail waits when it could not be there in time. */
        const val REOPEN_AHEAD_MS = 1_000L
        /** Further apart than this, the tail starts again instead of being moved. */
        const val MAX_APART_MS = 2_000L
        const val MATCH_AGAIN_MS = 250L
        const val HAND_OVER_STEPS = 5
        const val HAND_OVER_STEP_MS = 15L
    }
}

/** The crossfade's decisions, kept apart so they can be tested without a player. */
internal object CrossfadeRules {

    /** Songs shorter than this never fade (jingles, intros, sound effects). */
    const val MIN_SONG_MS = 30_000L

    /** How long before the fade the tail starts to play along, muted (time to get to the same moment). */
    const val ALIGN_LEAD_MS = 5_000L

    /** How long before the fade the tail opens the song (time to buffer, then to align). */
    const val PREPARE_LEAD_MS = 10_000L

    /** With less than this left, a fade that could not start yet is left out. */
    const val MIN_FADE_MS = 1_000L

    /** Two players this many samples apart (0.2 ms) sound the same: the change is not heard. */
    const val SAME_MOMENT = 8L

    /** Checks in a row that must agree before the tail's lead is trusted. */
    const val LEADS_NEEDED = 4

    enum class Phase { Wait, Prepare, Fade, TooLate }

    /** The fade for a song of [durationMs]: the setting, at most a third of the song, 0 = none. */
    fun fadeMsFor(settingMs: Long, durationMs: Long): Long = when {
        settingMs <= 0 || durationMs < MIN_SONG_MS -> 0
        else -> minOf(settingMs, durationMs / 3)
    }

    /** What to do with [leftMs] of the song left. */
    fun phase(leftMs: Long, fadeMs: Long): Phase = when {
        leftMs < minOf(MIN_FADE_MS, fadeMs) -> Phase.TooLate
        leftMs <= fadeMs -> Phase.Fade
        leftMs <= fadeMs + PREPARE_LEAD_MS -> Phase.Prepare
        else -> Phase.Wait
    }

    /** The lead the checks agree on, or null when they do not agree (yet). */
    fun steadyLead(leads: List<Long>): Long? {
        if (leads.isEmpty() || leads.max() - leads.min() > SAME_MOMENT) return null
        return leads.sorted()[leads.size / 2]
    }

    /** Equal-power curves: the loudness stays even through the fade. [p] is 0..1. */
    fun fadeIn(p: Float): Float = sin(p.coerceIn(0f, 1f) * PI / 2).toFloat()

    fun fadeOut(p: Float): Float = cos(p.coerceIn(0f, 1f) * PI / 2).toFloat()
}
