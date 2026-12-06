package io.github.inoshmatheesha.melodix.feature.library

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.download.Downloads
import io.github.inoshmatheesha.melodix.core.data.history.PlayHistory
import io.github.inoshmatheesha.melodix.core.data.library.ArtistStat
import io.github.inoshmatheesha.melodix.core.data.library.HistoryDay
import io.github.inoshmatheesha.melodix.core.data.library.LibraryRules
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.data.library.LocalMusic
import io.github.inoshmatheesha.melodix.core.data.library.Playlists
import io.github.inoshmatheesha.melodix.core.data.library.SavedAlbums
import io.github.inoshmatheesha.melodix.core.data.search.CollectionRepository
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Download
import io.github.inoshmatheesha.melodix.core.model.DownloadState
import io.github.inoshmatheesha.melodix.core.model.Playlist
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import io.github.inoshmatheesha.melodix.feature.library.navigation.PlaylistRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject

/** Stops collecting a few seconds after the page goes away (a rotation keeps it). */
private val WhileShown = SharingStarted.WhileSubscribed(5_000)

/** What every song page shares: playing its list and knowing which song is on. */
abstract class SongPageViewModel(protected val player: PlayerConnection) : ViewModel() {

    /** The song playing now (its row is highlighted). */
    val playingId: StateFlow<String?> = player.state
        .map { it.track?.id }
        .distinctUntilChanged()
        .stateIn(viewModelScope, WhileShown, player.state.value.track?.id)

    fun play(tracks: List<Track>, index: Int = 0) = player.play(tracks, index)

    fun shuffle(tracks: List<Track>) {
        if (tracks.isNotEmpty()) player.play(tracks.shuffled())
    }

    protected fun <T> Flow<T>.shown(initial: T): StateFlow<T> = stateIn(viewModelScope, WhileShown, initial)

    private var warmedUp = false

    /** When the page's songs first arrive, gets the first few ready to start at once. */
    protected fun <L : List<Track>?> Flow<L>.warmUpFirst(): Flow<L> = onEach { list ->
        if (!warmedUp && !list.isNullOrEmpty()) {
            warmedUp = true
            player.prefetchFirst(list)
        }
    }
}

@HiltViewModel
class LikedViewModel @Inject constructor(liked: LikedSongs, player: PlayerConnection) : SongPageViewModel(player) {
    /** Null until the database answers (a moment). */
    val songs: StateFlow<List<Track>?> = liked.songs.warmUpFirst().shown(null)
}

@HiltViewModel
class PlaylistsViewModel @Inject constructor(
    private val playlists: Playlists,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val all: StateFlow<List<Playlist>?> = playlists.all.shown(null)

    fun create(name: String, then: (Long) -> Unit = {}) {
        viewModelScope.launch { then(playlists.create(name)) }
    }

    fun rename(id: Long, name: String) {
        viewModelScope.launch { playlists.rename(id, name) }
    }

    fun delete(id: Long) {
        viewModelScope.launch { playlists.delete(id) }
    }

    /** Plays a playlist from its first song. */
    fun playPlaylist(id: Long, shuffled: Boolean) {
        viewModelScope.launch {
            val tracks = playlists.tracks(id).first()
            if (shuffled) shuffle(tracks) else play(tracks)
        }
    }
}

@HiltViewModel
class PlaylistViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val playlists: Playlists,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val id: Long = savedState.toRoute<PlaylistRoute>().id

    val playlist: StateFlow<Playlist?> = playlists.playlist(id).shown(null)
    val tracks: StateFlow<List<Track>?> = playlists.tracks(id).warmUpFirst().shown(null)

    fun rename(name: String) {
        viewModelScope.launch { playlists.rename(id, name) }
    }

    fun delete() {
        viewModelScope.launch { playlists.delete(id) }
    }

    /** Saves the order after a drag. */
    fun reorder(trackIds: List<String>) {
        viewModelScope.launch { playlists.reorder(id, trackIds) }
    }
}

@HiltViewModel
class AlbumsViewModel @Inject constructor(
    private val albums: SavedAlbums,
    private val collections: CollectionRepository,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val all: StateFlow<List<Collection>?> = albums.all.shown(null)

    private val _opening = MutableStateFlow<String?>(null)

    /** The album whose songs are being fetched (shows a spinner on it). */
    val opening: StateFlow<String?> = _opening.asStateFlow()

    fun playAlbum(album: Collection) {
        if (_opening.value != null) return
        _opening.value = album.id
        viewModelScope.launch {
            try {
                val tracks = collections.tracks(album)
                if (tracks.isNotEmpty()) play(tracks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MelodixLibrary", "Could not open ${album.id}", e)
            } finally {
                _opening.value = null
            }
        }
    }

    fun remove(album: Collection) {
        viewModelScope.launch { albums.remove(album.id) }
    }
}

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloads: Downloads,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val all: StateFlow<List<Download>?> = downloads.all.shown(null)

    /** Tapping a finished download plays the finished ones from there; a failed one tries again. */
    fun tap(download: Download) {
        when (download.state) {
            DownloadState.Done -> {
                val done = all.value.orEmpty().filter { it.state == DownloadState.Done }.map { it.track }
                play(done, done.indexOfFirst { it.id == download.track.id }.coerceAtLeast(0))
            }
            DownloadState.Failed -> downloads.download(download.track)
            else -> Unit
        }
    }
}

@HiltViewModel
class LocalFilesViewModel @Inject constructor(
    private val local: LocalMusic,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val permission: String get() = local.permission

    private val _hasPermission = MutableStateFlow(local.hasPermission())
    val hasPermission: StateFlow<Boolean> = _hasPermission.asStateFlow()

    private val _songs = MutableStateFlow<List<Track>?>(null)

    /** Null while the phone is being read. */
    val songs: StateFlow<List<Track>?> = _songs.asStateFlow()

    init {
        refresh()
    }

    /** Reads the phone's music again (after the permission was given, or the refresh button). */
    fun refresh() {
        _hasPermission.value = local.hasPermission()
        if (!_hasPermission.value) {
            _songs.value = emptyList()
            return
        }
        viewModelScope.launch { _songs.value = local.scan() }
    }
}

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val history: PlayHistory,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val days: StateFlow<List<HistoryDay>?> = history.history
        .map { LibraryRules.historyDays(it, ZoneId.systemDefault()) }
        .shown(null)

    /** A song from History plays on its own, with similar songs after it. */
    fun playOne(track: Track) = play(listOf(track))

    fun clear() {
        viewModelScope.launch { history.clear() }
    }
}

@HiltViewModel
class ArtistsViewModel @Inject constructor(
    liked: LikedSongs,
    history: PlayHistory,
    player: PlayerConnection,
) : SongPageViewModel(player) {

    val artists: StateFlow<List<ArtistStat>?> = combine(liked.songs, history.mostPlayed) { likes, plays ->
        LibraryRules.yourArtists(likes, plays)
    }.shown(null)
}
