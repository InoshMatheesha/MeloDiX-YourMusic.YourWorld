package io.github.inoshmatheesha.melodix.feature.library.navigation

import androidx.navigation.NavGraphBuilder
import io.github.inoshmatheesha.melodix.core.ui.component.page
import io.github.inoshmatheesha.melodix.feature.library.AlbumsScreen
import io.github.inoshmatheesha.melodix.feature.library.ArtistsScreen
import io.github.inoshmatheesha.melodix.feature.library.DownloadsScreen
import io.github.inoshmatheesha.melodix.feature.library.HistoryScreen
import io.github.inoshmatheesha.melodix.feature.library.LikedScreen
import io.github.inoshmatheesha.melodix.feature.library.LocalFilesScreen
import io.github.inoshmatheesha.melodix.feature.library.PlaylistScreen
import io.github.inoshmatheesha.melodix.feature.library.PlaylistsScreen
import kotlinx.serialization.Serializable

/** Routes of the library pages. Each can be a tab or live in the More sheet. */
@Serializable data object LikedRoute
@Serializable data object PlaylistsRoute
@Serializable data object LocalFilesRoute
@Serializable data object DownloadsRoute
@Serializable data object AlbumsRoute
@Serializable data object HistoryRoute
@Serializable data object ArtistsRoute

/** One playlist, opened from the Playlists page. */
@Serializable data class PlaylistRoute(val id: Long)

/**
 * The library pages.
 *
 * @param onOpenPlaylist opens [PlaylistRoute] for a playlist id.
 * @param onBack leaves a playlist's page.
 */
fun NavGraphBuilder.libraryPages(onOpenPlaylist: (Long) -> Unit, onBack: () -> Unit) {
    page<LikedRoute> { LikedScreen() }
    page<PlaylistsRoute> { PlaylistsScreen(onOpen = onOpenPlaylist) }
    page<PlaylistRoute> { PlaylistScreen(onBack = onBack) }
    page<LocalFilesRoute> { LocalFilesScreen() }
    page<DownloadsRoute> { DownloadsScreen() }
    page<AlbumsRoute> { AlbumsScreen() }
    page<HistoryRoute> { HistoryScreen() }
    page<ArtistsRoute> { ArtistsScreen() }
}
