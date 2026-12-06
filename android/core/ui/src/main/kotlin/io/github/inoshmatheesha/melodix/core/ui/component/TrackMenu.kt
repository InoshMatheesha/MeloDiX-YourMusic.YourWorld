package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.inoshmatheesha.melodix.core.model.Track

/** Where a song menu was opened from: some places add their own actions. */
@Immutable
sealed interface TrackMenuFrom {
    /** Any list (Home, Search, Liked, ...). */
    data object List : TrackMenuFrom

    /** A playlist's page: adds "Remove from this playlist". */
    data class Playlist(val id: Long) : TrackMenuFrom

    /** Now Playing: the song that is playing (no "Play next"). */
    data object Player : TrackMenuFrom
}

/** Opens the song menu: play next, add to queue, like, add to a playlist, download, share. */
fun interface TrackMenuOpener {
    fun open(track: Track, from: TrackMenuFrom)
}

/**
 * The song menu, for any screen. The app shell provides it and draws the sheet over
 * everything, so the screens only say which song.
 */
val LocalTrackMenu = staticCompositionLocalOf { TrackMenuOpener { _, _ -> } }
