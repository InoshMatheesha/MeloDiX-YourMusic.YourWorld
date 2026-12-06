package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.delay

/** Gets a song's stream link ready before it is tapped, so it starts at once. */
fun interface SongWarmUp {
    fun warmUp(track: Track)
}

/** The app shell provides it (the player keeps it within limits); elsewhere it does nothing. */
val LocalSongWarmUp = staticCompositionLocalOf { SongWarmUp { } }

/** How long a song row stays on screen before its link is made ready. */
private const val SEEN_MS = 1_000L

/**
 * Put in a song row: once the row has stayed on screen for a moment (not just
 * flown past in a fling), the song's link is made ready.
 */
@Composable
fun WarmUpWhenSeen(track: Track) {
    val warmUp = LocalSongWarmUp.current
    LaunchedEffect(track.id) {
        delay(SEEN_MS)
        warmUp.warmUp(track)
    }
}
