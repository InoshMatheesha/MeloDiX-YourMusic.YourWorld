package io.github.inoshmatheesha.melodix.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.inoshmatheesha.melodix.R
import io.github.inoshmatheesha.melodix.feature.home.navigation.HomeRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.AlbumsRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.ArtistsRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.DownloadsRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.HistoryRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.LikedRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.LocalFilesRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.PlaylistsRoute
import io.github.inoshmatheesha.melodix.feature.player.navigation.QueueRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.SettingsRoute
import io.github.inoshmatheesha.melodix.feature.wrapped.navigation.WrappedRoute
import kotlin.reflect.KClass

/**
 * Every page that can sit in the tab bar or in the More sheet, in the old
 * Melodix order. Home is always the first tab; the rest are the "tab pool".
 */
enum class MelodixPage(
    val route: Any,
    val routeClass: KClass<*>,
    @StringRes val label: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
    /** "tab_<id>" in the bar, "more_<id>" in the More sheet. */
    val id: String,
) {
    Home(HomeRoute, HomeRoute::class, R.string.page_home, Icons.Outlined.Home, Icons.Rounded.Home, "home"),
    Liked(LikedRoute, LikedRoute::class, R.string.page_liked, Icons.Outlined.FavoriteBorder, Icons.Rounded.Favorite, "liked"),
    LocalFiles(LocalFilesRoute, LocalFilesRoute::class, R.string.page_local, Icons.Outlined.Folder, Icons.Rounded.Folder, "local"),
    Playlists(PlaylistsRoute, PlaylistsRoute::class, R.string.page_playlists, Icons.AutoMirrored.Outlined.QueueMusic, Icons.AutoMirrored.Rounded.QueueMusic, "playlists"),
    Queue(QueueRoute, QueueRoute::class, R.string.page_queue, Icons.Rounded.Menu, Icons.Rounded.Menu, "queue"),
    Downloads(DownloadsRoute, DownloadsRoute::class, R.string.page_downloads, Icons.Outlined.Download, Icons.Rounded.Download, "downloads"),
    Albums(AlbumsRoute, AlbumsRoute::class, R.string.page_albums, Icons.Outlined.Album, Icons.Rounded.Album, "albums"),
    History(HistoryRoute, HistoryRoute::class, R.string.page_history, Icons.Outlined.History, Icons.Rounded.History, "history"),
    Artists(ArtistsRoute, ArtistsRoute::class, R.string.page_artists, Icons.Outlined.Person, Icons.Rounded.Person, "artists"),
    Wrapped(WrappedRoute, WrappedRoute::class, R.string.page_wrapped, Icons.Outlined.AutoAwesome, Icons.Rounded.AutoAwesome, "wrapped"),
    Settings(SettingsRoute, SettingsRoute::class, R.string.page_settings, Icons.Outlined.Settings, Icons.Rounded.Settings, "settings"),
    ;

    companion object {
        /** Pages that can be chosen as tabs (everything except Home). */
        val pool: List<MelodixPage> = entries.filter { it != Home }

        /** The old Melodix default: Home, Playlists, Queue, Wrapped, More. */
        val defaultTabs: List<MelodixPage> = listOf(Playlists, Queue, Wrapped)
    }
}
