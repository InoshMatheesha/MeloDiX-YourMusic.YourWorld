package io.github.inoshmatheesha.melodix.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.player.BassMeter
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import io.github.inoshmatheesha.melodix.core.player.PlayerState
import io.github.inoshmatheesha.melodix.core.player.QueueState
import io.github.inoshmatheesha.melodix.core.player.Sleep
import io.github.inoshmatheesha.melodix.core.player.SleepTimer
import io.github.inoshmatheesha.melodix.core.player.SoundChoice
import io.github.inoshmatheesha.melodix.core.player.SoundSetting
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.coroutines.cancellation.CancellationException
import io.github.inoshmatheesha.melodix.core.data.lyrics.LyricsRepository
import io.github.inoshmatheesha.melodix.core.model.Lyrics
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import javax.inject.Inject

/**
 * Now Playing and the queue screens talk to the player through this. The player
 * lives in the app, not here, so the state survives the screens.
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val player: PlayerConnection,
    private val likedSongs: LikedSongs,
    private val lyricsRepository: LyricsRepository,
    private val settingsRepository: SettingsRepository,
    private val soundSetting: SoundSetting,
    private val sleepTimer: SleepTimer,
    /** The bass of what is playing, for the pulsing cover. */
    val bassMeter: BassMeter,
) : ViewModel() {

    val state: StateFlow<PlayerState> = player.state
    val queue: StateFlow<QueueState> = player.queue

    fun togglePlay() = player.togglePlay()
    fun next() = player.next()
    fun previous() = player.previous()
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)

    /** Plays the up-next song at [index]. */
    fun playUpNext(index: Int) = player.playAt(queue.value.queueIndexOf(index))
    fun moveUpNext(from: Int, to: Int) = player.moveUpNext(from, to)
    fun removeUpNext(index: Int) = player.removeUpNext(index)
    fun clearUpNext() = player.clearUpNext()

    /** Whether similar songs play on when the queue runs out. */
    val autoplay: StateFlow<Boolean> = player.autoplay
    fun setAutoplay(on: Boolean) = player.setAutoplay(on)
    fun toggleShuffle() = player.toggleShuffle()
    fun cycleRepeat() = player.cycleRepeat()

    /** Whether the song playing now is liked. */
    val liked: StateFlow<Boolean> = combine(player.state, likedSongs.ids) { state, ids -> state.track?.id in ids }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Likes the song playing now, or unlikes it. */
    fun toggleLike() {
        player.state.value.track?.let(likedSongs::toggle)
    }

    /** The sound preset or own mix, and whether the original is held to compare. */
    val sound: StateFlow<SoundChoice> = soundSetting.choice
    val comparingSound: StateFlow<Boolean> = soundSetting.comparing
    internal val soundActions = SoundActions(
        pick = soundSetting::pick,
        pickOwn = soundSetting::pickOwn,
        strength = soundSetting::setStrength,
        tune = soundSetting::tune,
        reset = soundSetting::reset,
        compare = soundSetting::compare,
    )

    /** The sleep timer, and the time until it stops the music (null when no time is set). */
    val sleep: StateFlow<Sleep> = sleepTimer.state
    fun sleepLeftMs(): Long? = sleepTimer.leftMs()
    internal val sleepActions = SleepActions(
        start = sleepTimer::start,
        startEndOfSong = sleepTimer::startEndOfSong,
        cancel = sleepTimer::cancel,
    )

    /** Lyrics on or off, the bass pulse and its strength (Settings, or the lyrics button). */
    val settings: StateFlow<AppSettings> = settingsRepository.settings

    /** Shows or hides the lyrics (hidden: Now Playing shows a bigger cover instead). */
    fun setShowLyrics(on: Boolean) = settingsRepository.update { it.copy(showLyrics = on) }

    // Bumped by "Try again" to ask for the lyrics once more.
    private val lyricsRetry = MutableStateFlow(0)

    /**
     * The lyrics of the song playing now (with its id, so a new song starts fresh).
     * With lyrics switched off nothing is asked from the internet.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lyrics: StateFlow<Pair<String?, LyricsUiState>> = combine(
        player.state.map { it.track }.distinctUntilChanged { a, b -> a?.id == b?.id },
        settingsRepository.settings.map { it.showLyrics }.distinctUntilChanged(),
        lyricsRetry,
    ) { track, show, _ -> track.takeIf { show } }
        .flatMapLatest { track ->
            flow {
                if (track == null) {
                    emit(null to LyricsUiState.Ready(Lyrics.None))
                    return@flow
                }
                emit(track.id to LyricsUiState.Loading)
                val result = try {
                    LyricsUiState.Ready(lyricsRepository.lyrics(track))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LyricsUiState.Failed
                }
                emit(track.id to result)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null to LyricsUiState.Loading)

    fun retryLyrics() {
        lyricsRetry.value++
    }

    /** Read these while drawing or in a ticker: they ask the player directly. */
    fun positionMs(): Long = player.positionMs()
    fun durationMs(): Long = player.durationMs()
}
