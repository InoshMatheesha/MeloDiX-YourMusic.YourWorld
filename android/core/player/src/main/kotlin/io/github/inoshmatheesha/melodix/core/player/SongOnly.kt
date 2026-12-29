package io.github.inoshmatheesha.melodix.core.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import io.github.inoshmatheesha.melodix.core.sources.skip.NonMusicPart
import io.github.inoshmatheesha.melodix.core.sources.skip.NonMusicParts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * "Song only": music videos often have a story intro, a skit or talking at the end.
 * Those parts are skipped, so only the song is heard (the same as the desktop app).
 *
 * - A non-music part at the start or in the middle is jumped over.
 * - A non-music part at the end ends the song where the music ends. The crossfade
 *   reads [endOf], so it fades out the last seconds of music, not the talking.
 * - The next song starts where its music starts ([startOf]), also in a crossfade.
 *
 * The parts are looked up once a song plays (and for the song after it), never before
 * the user starts playback. Songs without such parts (most) cost nothing more: the
 * position is only watched while a song that has them plays.
 */
@UnstableApi
internal class SongOnly(
    private val player: ExoPlayer,
    private val prefs: PlaybackPrefs,
    private val scope: CoroutineScope,
    private val parts: NonMusicParts,
    /** Asked when the music is over: true when it stops there (see [SleepStopper]). */
    private val stopHere: () -> Boolean = { false },
) {
    private val asking = HashSet<String>()
    /** When a lookup last got no answer (offline), so it is not asked at every player event. */
    private val failedAt = HashMap<String, Long>()
    private var watch: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                    )
                ) {
                    update()
                }
            }
        })
    }

    /** Where [mediaId]'s music starts (0 for most songs). */
    fun startOf(mediaId: String): Long =
        if (prefs.songOnly()) SongOnlyRules.startMs(partsOf(mediaId), durationOf(mediaId)) else 0L

    /** Where the current song's music ends, for a song of [durationMs] ([durationMs] for most songs). */
    fun endOf(mediaId: String, durationMs: Long): Long =
        if (prefs.songOnly()) SongOnlyRules.endMs(partsOf(mediaId), durationMs) else durationMs

    fun release() {
        watch?.cancel()
    }

    private fun partsOf(mediaId: String): List<NonMusicPart> = parts.cached(mediaId).orEmpty()

    /** The length of [mediaId] when it is the current song, else the length its metadata gives. */
    private fun durationOf(mediaId: String): Long {
        if (player.currentMediaItem?.mediaId == mediaId && player.duration != C.TIME_UNSET) return player.duration
        val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId }
        return index?.let { player.getMediaItemAt(it).mediaMetadata.durationMs } ?: 0L
    }

    /** Looks up the parts of the current and the next song, and watches the position if needed. */
    private fun update() {
        if (!prefs.songOnly() || !player.playWhenReady) {
            watch?.cancel()
            return
        }
        val current = player.currentMediaItem?.mediaId ?: return
        lookUp(current)
        player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { lookUp(player.getMediaItemAt(it).mediaId) }
        if (partsOf(current).isEmpty()) {
            watch?.cancel()
            return
        }
        // Also while the song is still loading: an intro is then skipped before it is heard.
        check()
        if (!player.isPlaying) {
            watch?.cancel()
            return
        }
        if (watch?.isActive == true) return
        watch = scope.launch {
            while (isActive) {
                delay(CHECK_MS)
                check()
            }
        }
    }

    private fun lookUp(mediaId: String) {
        if (!parts.covers(mediaId) || parts.cached(mediaId) != null) return
        val now = SystemClock.elapsedRealtime()
        if (failedAt[mediaId]?.let { now - it < RETRY_MS } == true || !asking.add(mediaId)) return
        scope.launch {
            try {
                val found = parts.lookUp(mediaId)
                if (parts.cached(mediaId) == null) failedAt[mediaId] = SystemClock.elapsedRealtime() else failedAt.remove(mediaId)
                if (found.isNotEmpty()) Log.i(TAG, "$mediaId has non-music parts: $found")
            } finally {
                asking.remove(mediaId)
            }
            if (player.currentMediaItem?.mediaId == mediaId) update()
        }
    }

    /** Jumps over a non-music part, or moves on when the music is over. */
    private fun check() {
        if (!prefs.songOnly()) return
        val id = player.currentMediaItem?.mediaId ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: return
        val found = partsOf(id).takeIf { it.isNotEmpty() } ?: return
        val position = player.currentPosition
        SongOnlyRules.jumpFrom(position, found, duration)?.let { to ->
            Log.i(TAG, "Skipping talking in $id: ${position}ms -> ${to}ms")
            player.seekTo(to)
            return
        }
        val end = SongOnlyRules.endMs(found, duration)
        if (end < duration && position >= end) {
            Log.i(TAG, "Music of $id ended at ${end}ms (video ${duration}ms)")
            moveOn(duration)
        }
    }

    /** What the end of the song would do, minus the talking. */
    private fun moveOn(durationMs: Long) {
        if (stopHere()) return
        val next = player.nextMediaItemIndex
        when {
            player.repeatMode == Player.REPEAT_MODE_ONE ->
                player.seekTo(startOf(player.currentMediaItem?.mediaId.orEmpty()))
            next != C.INDEX_UNSET -> player.seekTo(next, startOf(player.getMediaItemAt(next).mediaId))
            // The last song: end it as usual (autoplay then adds more).
            else -> player.seekTo(durationMs)
        }
    }

    private companion object {
        const val TAG = "MelodixSongOnly"
        const val CHECK_MS = 250L
        const val RETRY_MS = 60_000L
    }
}

/** Song only's decisions, kept apart so they can be tested without a player. */
internal object SongOnlyRules {

    /** A part that ends this close to the end of the video is talking at the end. */
    const val END_SLACK_MS = 2_000L

    /**
     * Talking at the end is only trusted if it starts this late: the song itself must
     * be at least this long (a part covering most of the video is a bad mark).
     */
    const val MIN_MUSIC_MS = 30_000L

    /** A part is not jumped over when less than this of it is left. */
    const val JUMP_SLACK_MS = 400L

    /** Parts marked on a video of another length (it was edited since) are not trusted. */
    const val LENGTH_SLACK_MS = 3_000L

    /** The parts that fit a video of [durationMs] (all, when its length is not known). */
    fun trusted(parts: List<NonMusicPart>, durationMs: Long): List<NonMusicPart> =
        if (durationMs <= 0) {
            parts
        } else {
            parts.filter { it.videoMs <= 0 || abs(it.videoMs - durationMs) <= LENGTH_SLACK_MS }
        }

    /** Where the music ends: the start of talking at the end, or [durationMs]. */
    fun endMs(parts: List<NonMusicPart>, durationMs: Long): Long {
        if (durationMs <= 0) return durationMs
        val last = trusted(parts, durationMs).lastOrNull() ?: return durationMs
        val atEnd = last.endMs >= durationMs - END_SLACK_MS
        return if (atEnd && last.startMs >= MIN_MUSIC_MS) last.startMs else durationMs
    }

    /**
     * Where to jump to from [positionMs]: the end of the non-music part it is in, or
     * null. Talking at the end is never jumped over ([endMs] ends the song there instead).
     */
    fun jumpFrom(positionMs: Long, parts: List<NonMusicPart>, durationMs: Long): Long? {
        if (durationMs <= 0) return null
        val part = trusted(parts, durationMs).firstOrNull { positionMs >= it.startMs && positionMs < it.endMs - JUMP_SLACK_MS }
            ?: return null
        if (part.endMs >= durationMs - END_SLACK_MS) return null
        return part.endMs
    }

    /** Where the music starts: after a non-music intro, else 0. */
    fun startMs(parts: List<NonMusicPart>, durationMs: Long): Long {
        val first = parts.firstOrNull() ?: return 0L
        if (first.startMs > JUMP_SLACK_MS) return 0L
        // The next song's length may not be known yet: trust the length the part was marked on.
        val length = durationMs.takeIf { it > 0 } ?: first.videoMs
        return jumpFrom(first.startMs, parts, length) ?: 0L
    }
}
