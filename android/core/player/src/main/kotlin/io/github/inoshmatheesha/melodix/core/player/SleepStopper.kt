package io.github.inoshmatheesha.melodix.core.player

import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Stops the music for the [timer]: at its time, after a soft fade, or at the end of the
 * song. Pressing play later goes on as usual, at the full volume.
 */
@UnstableApi
internal class SleepStopper(
    private val player: ExoPlayer,
    private val timer: SleepTimer,
    scope: CoroutineScope,
    /** Makes all of the music quieter, 0..1 (the crossfade changes the volume too). */
    private val setLoudness: (Float) -> Unit,
) {
    /** Whether the song that plays is the last one for now. */
    val atEndOfSong: Boolean get() = timer.state.value == Sleep.EndOfSong

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    Log.i(TAG, "Stopped at the end of the song")
                    timer.cancel()
                }
                // The time was up while the music was paused: playing again is not cut off.
                if (playWhenReady && timer.leftMs() == 0L) timer.cancel()
            }
        })
        scope.launch {
            timer.state.collectLatest { sleep ->
                player.pauseAtEndOfMediaItems = sleep == Sleep.EndOfSong
                setLoudness(1f)
                if (sleep is Sleep.At) stopInTime()
            }
        }
    }

    private suspend fun stopInTime() {
        while (true) {
            val left = timer.leftMs() ?: return
            if (left == 0L) break
            setLoudness(SleepRules.loudness(left))
            delay(if (left > SleepRules.FADE_MS) minOf(left - SleepRules.FADE_MS, CHECK_MS) else STEP_MS)
        }
        Log.i(TAG, "Time is up")
        player.pause()
        timer.cancel()
    }

    /** The song's music is over, though not its video ([SongOnly]). True when that ends the listening. */
    fun stopHere(): Boolean {
        if (!atEndOfSong) return false
        player.pause()
        timer.cancel()
        return true
    }

    private companion object {
        const val TAG = "MelodixSleep"
        /** Looks at the clock at least this often: a wait can take longer than it says. */
        const val CHECK_MS = 30_000L
        const val STEP_MS = 50L
    }
}
