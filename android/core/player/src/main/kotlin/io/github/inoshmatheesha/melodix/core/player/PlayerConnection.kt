package io.github.inoshmatheesha.melodix.core.player

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import io.github.inoshmatheesha.melodix.core.model.StationFeed
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.model.isLocal
import io.github.inoshmatheesha.melodix.core.sources.StreamResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** What the screens need to know about playback. */
data class PlayerState(
    val track: Track? = null,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    /** True after an error that stopped playback (usually no internet). Play tries again. */
    val failed: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.Off,
)

/** Repeat: off, the whole queue, or the current song. */
enum class RepeatMode { Off, All, One }

/**
 * The app's handle on the playback service. Screens call [play], [togglePlay], ... and
 * watch [state]. Commands given before the service is connected wait and run once it is.
 * Use from the main thread.
 */
@Singleton
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerConnection @Inject constructor(
    @ApplicationContext private val context: Context,
    // Lazy: built on first use, so creating this (at app start) costs nothing.
    private val resolver: dagger.Lazy<StreamResolver>,
    private val autoplaySetting: AutoplaySetting,
    private val prefs: dagger.Lazy<PlaybackPrefs>,
    private val stations: dagger.Lazy<StationFeed>,
) {
    /** Whether similar songs play on when the queue runs out. */
    val autoplay: StateFlow<Boolean> = autoplaySetting.enabled

    fun setAutoplay(on: Boolean) = autoplaySetting.set(on)

    // Shuffle reorders the songs up next for real, so the queue shows the true order.
    // The order from before is kept, to put it back when shuffle is switched off.
    private var shuffle = false
    private var orderBeforeShuffle: List<String> = emptyList()

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _queue = MutableStateFlow(QueueState())

    /** The play queue. Changes when songs are added, moved or removed, or the song changes. */
    val queue: StateFlow<QueueState> = _queue.asStateFlow()

    private var controller: MediaController? = null
    private var connecting: ListenableFuture<MediaController>? = null
    private val waiting = ArrayDeque<(MediaController) -> Unit>()

    // For the tap-to-play time in the log ("adb logcat -s MelodixPlayer").
    private var tappedAt = 0L

    /** Connects to the playback service. Cheap; call it again any time. */
    @MainThread
    fun connect() {
        if (controller != null || connecting != null) return
        val token = SessionToken(context, ComponentName(context, MelodixPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        connecting = future
        future.addListener({
            connecting = null
            val connected = runCatching { future.get() }.getOrElse {
                Log.w(TAG, "Could not connect to the player", it)
                return@addListener
            }
            controller = connected
            connected.addListener(events)
            publish(connected)
            publishQueue(connected)
            while (waiting.isNotEmpty()) waiting.removeFirst().invoke(connected)
        }, ContextCompat.getMainExecutor(context))
    }

    /** Plays [tracks] as the new queue, starting at [startIndex]. */
    @MainThread
    fun play(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val start = startIndex.coerceIn(tracks.indices)
        tappedAt = SystemClock.elapsedRealtime()
        // A new queue leaves the radio station (Radio puts a station back on air right after playing its songs).
        stations.get().offAir()
        // Start fetching the link right away, while the queue travels to the service.
        prefetch(tracks[start])
        // Show the song at once; the real state follows from the player.
        _state.update { it.copy(track = tracks[start], isLoading = true, isPlaying = false, failed = false, shuffle = false) }
        _queue.value = QueueState(tracks, start)
        // A new queue starts in its own order.
        shuffle = false
        orderBeforeShuffle = emptyList()
        withController {
            it.setMediaItems(tracks.map(MediaItems::fromTrack), start, 0L)
            it.prepare()
            it.play()
        }
    }

    /** Gets [track]'s stream link ready in the background, so it starts at once if tapped. */
    fun prefetch(track: Track) {
        if (!track.isLocal) resolver.get().prefetch(track.id, prefs.get().streamQuality())
    }

    /**
     * Gets the first [count] songs of a list ready, when the list appears: they are the
     * likeliest taps, and Play starts the first. Finding a song's link takes about a
     * second; with it ready, the song starts in well under one. Data saver skips this.
     */
    fun prefetchFirst(tracks: List<Track>, count: Int = PREFETCH_FIRST) {
        if (prefs.get().savingData()) return
        tracks.asSequence().filter { !it.isLocal }.take(count).forEach(::prefetch)
    }

    // When the last "seen" lookups started (elapsed ms), for the limit below.
    private val seenLookups = ArrayDeque<Long>()

    /**
     * A song row stayed on screen: get its link ready. At most [SEEN_MAX] new lookups a
     * minute (a long list is not fetched song by song), none with data saver on.
     */
    @MainThread
    fun prefetchSeen(track: Track) {
        if (track.isLocal || prefs.get().savingData()) return
        val now = SystemClock.elapsedRealtime()
        while (seenLookups.isNotEmpty() && now - seenLookups.first() > SEEN_WINDOW_MS) seenLookups.removeFirst()
        if (seenLookups.size >= SEEN_MAX) return
        if (resolver.get().prefetch(track.id, prefs.get().streamQuality())) seenLookups.addLast(now)
    }

    /** Puts [tracks] right after the playing song. With nothing playing, plays them. */
    @MainThread
    fun playNext(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (_queue.value.current == null) return play(tracks)
        tracks.firstOrNull()?.let(::prefetch)
        withController { it.addMediaItems(it.currentMediaItemIndex + 1, tracks.map(MediaItems::fromTrack)) }
    }

    /**
     * Adds [tracks] after your other songs, before the ones autoplay added (those stay
     * at the end). With nothing playing, plays them.
     */
    @MainThread
    fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val queue = _queue.value
        if (queue.current == null) return play(tracks)
        val at = QueueRules.addAt(queue)
        withController { it.addMediaItems(at.coerceAtMost(it.mediaItemCount), tracks.map(MediaItems::fromTrack)) }
    }

    @MainThread
    fun togglePlay() = withController {
        if (it.isPlaying) {
            it.pause()
        } else {
            if (it.playbackState == Player.STATE_IDLE) it.prepare()
            if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition()
            it.play()
        }
    }

    @MainThread
    fun next() = withController { it.seekToNextMediaItem() }

    /** Shuffle on: the songs up next are mixed. Off: they go back to their order (new ones last). */
    @MainThread
    fun toggleShuffle() {
        val queue = _queue.value
        val keys = QueueState.keysOf(queue.upNext)
        shuffle = !shuffle
        val order = if (shuffle) {
            orderBeforeShuffle = keys
            keys.indices.shuffled()
        } else {
            QueueRules.restoredOrder(keys, orderBeforeShuffle)
        }
        _state.update { it.copy(shuffle = shuffle) }
        val reordered = queue.reorderedUpNext(order)
        if (reordered === queue || order == keys.indices.toList()) return
        _queue.value = reordered
        withController {
            val head = queue.currentIndex + 1
            val items = order.map { i -> it.getMediaItemAt(head + i) }
            it.replaceMediaItems(head, head + items.size, items)
        }
    }

    /** Repeat: off → the whole queue → this song → off. */
    @MainThread
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    @MainThread
    fun previous() = withController { it.seekToPrevious() }

    @MainThread
    fun seekTo(positionMs: Long) = withController { it.seekTo(positionMs) }

    /** Plays the song at [index] of the queue. */
    @MainThread
    fun playAt(index: Int) = withController {
        if (index !in 0 until it.mediaItemCount) return@withController
        it.seekTo(index, 0L)
        if (it.playbackState == Player.STATE_IDLE) it.prepare()
        it.play()
    }

    /** Moves the up-next song at [from] to [to] (both counted from the first song up next). */
    @MainThread
    fun moveUpNext(from: Int, to: Int) {
        val queue = _queue.value
        val moved = queue.movedUpNext(from, to)
        if (moved === queue) return
        // Show the new order at once; the player confirms it a moment later.
        _queue.value = moved
        withController { it.moveMediaItem(queue.queueIndexOf(from), queue.queueIndexOf(to)) }
    }

    /** Removes the up-next song at [index] (counted from the first song up next). */
    @MainThread
    fun removeUpNext(index: Int) {
        val queue = _queue.value
        val removed = queue.removedUpNext(index)
        if (removed === queue) return
        _queue.value = removed
        withController { it.removeMediaItem(queue.queueIndexOf(index)) }
    }

    /** Removes every song after the current one. */
    @MainThread
    fun clearUpNext() {
        val queue = _queue.value
        if (queue.upNext.isEmpty()) return
        _queue.value = queue.clearedUpNext()
        withController { it.removeMediaItems(queue.currentIndex + 1, Int.MAX_VALUE) }
    }

    /** Where we are in the current song, in ms. */
    @MainThread
    fun positionMs(): Long = controller?.currentPosition ?: 0L

    /** Length of the current song in ms, or 0 while it is not known. */
    @MainThread
    fun durationMs(): Long {
        val duration = controller?.duration ?: return 0L
        return if (duration == C.TIME_UNSET) _state.value.track?.durationMs ?: 0L else duration
    }

    /** How far into the song we are, 0..1. Cheap: meant to be read while drawing. */
    @MainThread
    fun progress(): Float {
        val player = controller ?: return 0f
        val duration = player.duration
        if (duration <= 0) return 0f
        return (player.currentPosition.toFloat() / duration).coerceIn(0f, 1f)
    }

    private fun withController(action: (MediaController) -> Unit) {
        val ready = controller
        if (ready != null) {
            action(ready)
        } else {
            waiting += action
            connect()
        }
    }

    private val events = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish(player)
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) publishQueue(player)
        }
    }

    private fun publish(player: Player) {
        if (tappedAt != 0L && player.isPlaying) {
            Log.i(TAG, "Tap to play: ${SystemClock.elapsedRealtime() - tappedAt} ms")
            tappedAt = 0L
        }
        _state.value = PlayerState(
            track = player.currentMediaItem?.let(MediaItems::toTrack),
            isPlaying = player.isPlaying,
            isLoading = player.playbackState == Player.STATE_BUFFERING ||
                (player.playWhenReady && player.playbackState == Player.STATE_IDLE && player.playerError == null),
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
            failed = player.playerError != null,
            shuffle = shuffle,
            repeat = when (player.repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.All
                Player.REPEAT_MODE_ONE -> RepeatMode.One
                else -> RepeatMode.Off
            },
        )
    }

    private fun publishQueue(player: Player) {
        val items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        _queue.value = QueueState(
            tracks = items.map(MediaItems::toTrack),
            currentIndex = if (items.isEmpty()) -1 else player.currentMediaItemIndex,
            autoplay = items.map(MediaItems::isAutoplay),
        )
    }

    private companion object {
        const val TAG = "MelodixPlayer"

        /** Songs of a list made ready when it appears (each is a few small YouTube requests). */
        const val PREFETCH_FIRST = 3

        /** New lookups for songs seen on screen, at most this many ... */
        const val SEEN_MAX = 8

        /** ... in this long. */
        const val SEEN_WINDOW_MS = 60_000L
    }
}
