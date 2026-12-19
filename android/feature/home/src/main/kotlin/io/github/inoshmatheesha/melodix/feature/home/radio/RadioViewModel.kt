package io.github.inoshmatheesha.melodix.feature.home.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.radio.RadioLineup
import io.github.inoshmatheesha.melodix.core.data.radio.RadioStations
import io.github.inoshmatheesha.melodix.core.data.radio.Station
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A short note for the listener after steering ("Tuning toward …"). */
sealed interface RadioNote {
    data class Steering(val title: String) : RadioNote
    data object Already : RadioNote
    data class Less(val artist: String) : RadioNote
    data object Failed : RadioNote
}

@HiltViewModel
class RadioViewModel @Inject constructor(
    private val radio: RadioStations,
    private val player: PlayerConnection,
) : ViewModel() {

    val lineup: StateFlow<RadioLineup?> = radio.lineup.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val onAir: StateFlow<Station?> = radio.onAir
    val tuning: StateFlow<String?> = radio.tuning
    /** The song playing now (only a new song redraws the page, not play/pause or loading). */
    val track: StateFlow<Track?> = player.state.map { it.track }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), player.state.value.track)
    /** Music is heard right now (the on-air lights only move then). */
    val playing: StateFlow<Boolean> = player.state.map { it.isPlaying }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), player.state.value.isPlaying)

    private val notes = Channel<RadioNote>(Channel.CONFLATED)
    val note: Flow<RadioNote> = notes.receiveAsFlow()

    private var tuneJob: Job? = null
    private var retuneJob: Job? = null

    /** Plays [station]: its first songs are fetched, then it is on air. */
    fun tune(station: Station) {
        if (onAir.value?.id == station.id || tuning.value == station.id) return
        tuneJob?.cancel()
        tuneJob = viewModelScope.launch {
            val tuned = radio.tune(station)
            if (tuned == null) {
                notes.trySend(RadioNote.Failed)
                return@launch
            }
            val (st, songs) = tuned
            player.play(songs)
            radio.putOnAir(st)
            // The first songs came from the quickest seed; the rest are mostly loaded by now.
            val more = radio.nextSongs(songs)
            if (more.isNotEmpty() && radio.onAir.value?.id == st.id) player.addToQueue(more)
        }
    }

    /** Leaves the station; the songs already queued play on. */
    fun stop() {
        tuneJob?.cancel()
        radio.offAir()
    }

    fun setMode(mode: Int) {
        if (radio.setMode(mode)) retune()
    }

    fun moreLikeThis() {
        val track = player.state.value.track ?: return
        if (radio.moreLike(track)) {
            notes.trySend(RadioNote.Steering(track.title))
            retune()
        } else {
            notes.trySend(RadioNote.Already)
        }
    }

    fun lessOfThis() {
        val track = player.state.value.track ?: return
        radio.lessOf(track)
        notes.trySend(RadioNote.Less(track.artists.firstOrNull() ?: track.artistLine))
        retune(skip = true)
    }

    /**
     * The station was steered: the songs lined up after this one go, and new ones come.
     * With [skip], moves on to the first of them.
     */
    private fun retune(skip: Boolean = false) {
        retuneJob?.cancel()
        player.clearUpNext()
        // What played up to now (the playing song last), so nothing comes round again.
        val queue = player.queue.value
        val sofar: List<Track> = queue.tracks.take(queue.currentIndex + 1)
        retuneJob = viewModelScope.launch {
            val songs = radio.nextSongs(sofar)
            if (songs.isEmpty() || radio.onAir.value == null) return@launch
            player.addToQueue(songs)
            if (skip) player.next()
        }
    }
}
