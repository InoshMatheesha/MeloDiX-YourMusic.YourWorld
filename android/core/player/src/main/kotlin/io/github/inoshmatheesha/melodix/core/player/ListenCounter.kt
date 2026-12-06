package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.model.Track

/**
 * Counts how long the current song is really heard (paused time does not count), and
 * says when it has been heard long enough to go into the play history: 30 seconds,
 * or half of a song shorter than a minute. Each song counts once per time it plays.
 *
 * It also hands out the time heard bit by bit ([takeHeard]) for Wrapped's live time.
 *
 * @param clock a monotonic clock in ms (SystemClock.elapsedRealtime in the app).
 */
class ListenCounter(private val clock: () -> Long) {

    private var track: Track? = null
    private var startedAtWall = 0L
    private var heardMs = 0L
    private var playingSince = -1L
    private var counted = false
    private var reportedMs = 0L

    /** A new song starts ([wallNowMs]: wall clock, for the history). */
    fun start(track: Track, wallNowMs: Long, isPlaying: Boolean) {
        this.track = track
        startedAtWall = wallNowMs
        heardMs = 0
        reportedMs = 0
        counted = false
        playingSince = if (isPlaying) clock() else -1
    }

    fun setPlaying(isPlaying: Boolean) {
        val now = clock()
        if (isPlaying && playingSince < 0) {
            playingSince = now
        } else if (!isPlaying && playingSince >= 0) {
            heardMs += now - playingSince
            playingSince = -1
        }
    }

    fun heardMs(): Long = heardMs + if (playingSince >= 0) clock() - playingSince else 0

    /** How much more must be heard before the song counts (0 when it already does). */
    fun msUntilCounts(durationMs: Long): Long = (threshold(durationMs) - heardMs()).coerceAtLeast(0)

    /** The listen to write down, once, as soon as the song counts; otherwise null. */
    fun takeListen(durationMs: Long): Listen? {
        val current = track ?: return null
        if (counted || heardMs() < threshold(durationMs)) return null
        counted = true
        return Listen(current, heardMs(), startedAtWall)
    }

    /**
     * The time heard since the last call (at least half a second of it, else null).
     * Call it before [start] so the last bit of the old song is not lost.
     */
    fun takeHeard(): Heard? {
        val current = track ?: return null
        val heard = heardMs()
        val more = heard - reportedMs
        if (more < MIN_REPORT_MS) return null
        reportedMs = heard
        return Heard(current, more)
    }

    data class Heard(val track: Track, val ms: Long)

    data class Listen(val track: Track, val heardMs: Long, val startedAtMs: Long)

    companion object {
        const val COUNTS_AFTER_MS = 30_000L
        private const val MIN_REPORT_MS = 500L

        fun threshold(durationMs: Long): Long =
            if (durationMs in 1 until 2 * COUNTS_AFTER_MS) durationMs / 2 else COUNTS_AFTER_MS
    }
}
