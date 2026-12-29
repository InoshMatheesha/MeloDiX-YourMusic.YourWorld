package io.github.inoshmatheesha.melodix.core.player

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** When the music stops by itself. */
sealed interface Sleep {
    /** It does not. */
    data object Off : Sleep

    /** At a moment ([SystemClock.elapsedRealtime]). */
    data class At(val endsAtMs: Long) : Sleep

    /** When the song that plays is over. */
    data object EndOfSong : Sleep
}

/**
 * The sleep timer (the moon in Now Playing). Shared by the app and the playback service
 * (same process), where [SleepStopper] stops the music. Not kept across restarts.
 */
@Singleton
class SleepTimer internal constructor(private val now: () -> Long) {

    @Inject
    constructor() : this(SystemClock::elapsedRealtime)

    private val _state = MutableStateFlow<Sleep>(Sleep.Off)
    val state: StateFlow<Sleep> = _state.asStateFlow()

    fun start(minutes: Int) = startMs(minutes * 60_000L)

    internal fun startMs(ms: Long) {
        _state.value = Sleep.At(now() + ms)
    }

    fun startEndOfSong() {
        _state.value = Sleep.EndOfSong
    }

    fun cancel() {
        _state.value = Sleep.Off
    }

    /** Time until the music stops, or null when no time is set. */
    fun leftMs(): Long? = (_state.value as? Sleep.At)?.let { (it.endsAtMs - now()).coerceAtLeast(0) }
}

/** The sleep timer's numbers, kept apart so they can be tested without a player. */
object SleepRules {
    /** The music gets quieter for this long before it stops. */
    internal const val FADE_MS = 12_000L

    /** How loud the music is with [leftMs] to go: 1, then softly down to 0. */
    internal fun loudness(leftMs: Long): Float {
        val left = (leftMs.toFloat() / FADE_MS).coerceIn(0f, 1f)
        // The ear hears loudness by ratio: squared sounds like an even way down.
        return left * left
    }

    /** Whole minutes to show: the last one is "1", never "0". */
    fun minutesLeft(leftMs: Long): Int = ((leftMs + 59_999) / 60_000).toInt().coerceAtLeast(1)
}
