package io.github.inoshmatheesha.melodix.feature.search

import android.util.Log
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.search.CollectionRepository
import io.github.inoshmatheesha.melodix.core.data.search.RecentSearches
import io.github.inoshmatheesha.melodix.core.data.search.SearchRepository
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The result groups the chips can show. */
enum class SearchFilter { All, Songs, Artists, Albums }

/** What the results part of the screen shows for the submitted query. */
sealed interface ResultsState {
    data object Loading : ResultsState
    data object Failed : ResultsState
    data class Ready(val results: SearchResults, val stillLoading: Boolean) : ResultsState
}

data class SearchUiState(
    /** Last searches, shown while the field is empty. */
    val recent: List<String> = emptyList(),
    /** Suggestions for the text being typed. */
    val suggestions: List<String> = emptyList(),
    /** The query whose results are shown, or null before the first search. */
    val submitted: String? = null,
    val results: ResultsState? = null,
    val filter: SearchFilter = SearchFilter.All,
    /** The song playing now, to highlight it in the list. */
    val playingId: String? = null,
    /** The album or playlist whose songs are being fetched to play. */
    val openingId: String? = null,
)

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val search: SearchRepository,
    private val collections: CollectionRepository,
    private val recentSearches: RecentSearches,
    private val player: PlayerConnection,
) : ViewModel() {

    /** The text field. Lives here so typing state survives rotation. */
    val query = TextFieldState()

    private val local = MutableStateFlow(SearchUiState())
    private var searchJob: Job? = null

    private val suggestions = snapshotFlow { query.text.toString().trim() }
        .distinctUntilChanged()
        .debounce(SUGGEST_DELAY_MS)
        .mapLatest { text -> if (text.length < 2 || text == local.value.submitted) emptyList() else search.suggestions(text) }
        .catch { emit(emptyList()) }
        .onStart { emit(emptyList()) }

    val state: StateFlow<SearchUiState> = combine(
        local,
        recentSearches.items,
        suggestions,
        player.state.map { it.track?.id }.distinctUntilChanged(),
    ) { state, recent, suggested, playingId ->
        state.copy(recent = recent, suggestions = suggested, playingId = playingId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    /** Runs a search for the text in the field (or [text], e.g. a tapped suggestion). */
    fun submit(text: String = query.text.toString()) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (query.text.toString() != clean) query.setTextAndPlaceCursorAtEnd(clean)
        viewModelScope.launch { recentSearches.add(clean) }
        local.update { it.copy(submitted = clean, results = ResultsState.Loading, filter = SearchFilter.All) }

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            var prefetched = false
            try {
                search.search(clean).collect { results ->
                    local.update { it.copy(results = ResultsState.Ready(results, stillLoading = true)) }
                    // The top songs are the ones most likely to be tapped: get their links ready,
                    // so they start in about a second instead of two or three.
                    if (!prefetched && results.songs.isNotEmpty()) {
                        player.prefetchFirst(results.songs, PREFETCH_SONGS)
                        prefetched = true
                    }
                }
                local.update { state ->
                    val ready = state.results as? ResultsState.Ready
                    state.copy(results = ready?.copy(stillLoading = false) ?: ResultsState.Ready(SearchResults(), false))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Search failed", e)
                local.update { it.copy(results = ResultsState.Failed) }
            }
        }
    }

    fun retry() {
        local.value.submitted?.let(::submit)
    }

    fun setFilter(filter: SearchFilter) = local.update { it.copy(filter = filter) }

    /** Plays [track]; autoplay then fills the queue with similar songs. */
    fun play(track: Track) = player.play(listOf(track))

    /** Plays an album or playlist from its first song. */
    fun play(collection: Collection) {
        if (local.value.openingId != null) return
        local.update { it.copy(openingId = collection.id) }
        viewModelScope.launch {
            try {
                val tracks = collections.tracks(collection)
                player.play(tracks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not open ${collection.id}", e)
            } finally {
                local.update { it.copy(openingId = null) }
            }
        }
    }

    fun removeRecent(text: String) {
        viewModelScope.launch { recentSearches.remove(text) }
    }

    fun clearRecent() {
        viewModelScope.launch { recentSearches.clear() }
    }

    private companion object {
        const val TAG = "MelodixSearch"
        const val SUGGEST_DELAY_MS = 250L
        const val PREFETCH_SONGS = 3
    }
}
