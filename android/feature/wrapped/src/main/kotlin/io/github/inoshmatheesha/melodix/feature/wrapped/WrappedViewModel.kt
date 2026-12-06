package io.github.inoshmatheesha.melodix.feature.wrapped

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.wrapped.ListeningStats
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedPeriod
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedSummary
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** Wrapped: the chosen tab and its live summary. */
@HiltViewModel
class WrappedViewModel @Inject constructor(
    private val stats: ListeningStats,
    private val player: PlayerConnection,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** The tab shown; This month at first (Today is often still empty). */
    val period: StateFlow<WrappedPeriod> = savedState.getStateFlow(PERIOD, WrappedPeriod.Month.ordinal)
        .map { WrappedPeriod.entries[it] }
        .stateIn(viewModelScope, SharingStarted.Eagerly, WrappedPeriod.Month)

    /** The tab's numbers and lists; null while they are first read. Updates as music plays. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val summary: StateFlow<WrappedSummary?> = period
        .flatMapLatest { stats.summary(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The first day anything was heard (All time says "Since ..."). */
    val firstDay: StateFlow<LocalDate?> = stats.firstDay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setPeriod(period: WrappedPeriod) {
        savedState[PERIOD] = period.ordinal
    }

    /** Plays [tracks] from [index] (a top song, or an artist's songs). */
    fun play(tracks: List<Track>, index: Int = 0) = player.play(tracks, index)

    fun reset() {
        viewModelScope.launch { stats.reset() }
    }

    private companion object {
        const val PERIOD = "period"
    }
}
