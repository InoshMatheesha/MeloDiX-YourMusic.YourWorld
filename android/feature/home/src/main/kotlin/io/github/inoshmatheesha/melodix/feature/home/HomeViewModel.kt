package io.github.inoshmatheesha.melodix.feature.home

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.home.HomeFeed
import io.github.inoshmatheesha.melodix.core.data.home.HomeRepository
import io.github.inoshmatheesha.melodix.core.data.home.HomeRules
import io.github.inoshmatheesha.melodix.core.data.home.Mix
import io.github.inoshmatheesha.melodix.core.data.radio.RadioStations
import io.github.inoshmatheesha.melodix.core.data.radio.Station
import io.github.inoshmatheesha.melodix.core.data.search.CollectionRepository
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val home: HomeRepository,
    private val collections: CollectionRepository,
    private val player: PlayerConnection,
    radio: RadioStations,
) : ViewModel() {

    /** Null only for the first moment, while the saved rows are read from the database. */
    val feed: StateFlow<HomeFeed?> = home.feed.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The radio station playing now (the On-air button glows), or null. */
    val onAir: StateFlow<Station?> = radio.onAir

    /** On air and heard right now: the on-air lights only move then. */
    val onAirLive: StateFlow<Boolean> = combine(radio.onAir, player.state) { st, p -> st != null && p.isPlaying }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _opening = MutableStateFlow<String?>(null)

    /** The album or artist whose songs are being fetched to play (shows a spinner on it). */
    val opening: StateFlow<String?> = _opening.asStateFlow()

    init {
        // Home shows the saved rows at once; this only fetches what is stale.
        refresh(force = false)
    }

    fun refresh(force: Boolean) {
        viewModelScope.launch { home.refresh(force) }
    }

    /** A song card: plays it, and autoplay follows with similar songs (the old app's song radio). */
    fun playSong(track: Track) = player.play(listOf(track))

    /** Plays a fixed list from [index] (On repeat, a Daily Mix). */
    fun playList(tracks: List<Track>, index: Int = 0) = player.play(tracks, index)

    fun playMix(mix: Mix) = player.play(mix.tracks)

    /**
     * The big For you card: all of today's mixes taking turns, shuffled. Before there
     * is enough history for mixes, the trending songs instead.
     */
    fun playForYou() {
        val feed = feed.value ?: return
        val tracks = if (feed.mixes.isNotEmpty()) {
            HomeRules.mergeRadios(feed.mixes.map { it.tracks }, max = 100)
        } else {
            feed.trending.orEmpty() + feed.discovery.values.firstOrNull { !it.isNullOrEmpty() }.orEmpty()
        }
        if (tracks.isNotEmpty()) player.play(tracks.shuffled())
    }

    fun playAlbum(album: Collection) = openAndPlay(album.id) { collections.tracks(album) }

    fun playArtist(name: String) = openAndPlay("artist:$name") { home.artistSongs(name) }

    private fun openAndPlay(key: String, load: suspend () -> List<Track>) {
        if (_opening.value != null) return
        _opening.value = key
        viewModelScope.launch {
            try {
                val tracks = load()
                if (tracks.isNotEmpty()) player.play(tracks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MelodixHome", "Could not open $key", e)
            } finally {
                _opening.value = null
            }
        }
    }
}
