package io.github.inoshmatheesha.melodix.core.player

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import io.github.inoshmatheesha.melodix.core.model.LOCAL_PREFIX
import io.github.inoshmatheesha.melodix.core.model.OfflineAudio
import io.github.inoshmatheesha.melodix.core.model.PlayLog
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import io.github.inoshmatheesha.melodix.core.model.StationFeed
import io.github.inoshmatheesha.melodix.core.sources.MusicSources
import io.github.inoshmatheesha.melodix.core.sources.NoPlayableStreamException
import io.github.inoshmatheesha.melodix.core.sources.StreamResolver
import io.github.inoshmatheesha.melodix.core.sources.skip.NonMusicParts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

/**
 * Plays music in the background. Media3 gives us, from this one class: the media
 * notification, lock screen controls, headset and Bluetooth buttons, audio focus
 * (pause for calls, duck for navigation) and pause when headphones are unplugged.
 *
 * It also keeps the music going: it fetches the next song's link early, adds similar
 * songs when the queue runs out (autoplay), refreshes expired links, skips songs
 * that cannot be played, crossfades from one song into the next ([Crossfader]) and stops
 * for the sleep timer ([SleepStopper]).
 */
@UnstableApi
@AndroidEntryPoint
class MelodixPlaybackService : MediaSessionService() {

    @Inject lateinit var client: OkHttpClient

    @Inject lateinit var resolver: StreamResolver

    @Inject lateinit var sources: MusicSources

    @Inject lateinit var playLog: PlayLog

    @Inject lateinit var autoplaySetting: AutoplaySetting

    @Inject lateinit var offline: OfflineAudio

    @Inject lateinit var bassMeter: BassMeter

    @Inject lateinit var soundSetting: SoundSetting

    @Inject lateinit var sleepTimer: SleepTimer

    @Inject lateinit var prefs: PlaybackPrefs

    @Inject lateinit var nonMusicParts: NonMusicParts

    @Inject lateinit var stations: StationFeed

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var autoplayJob: Job? = null
    private var autoplayFailedFor: String? = null
    private var endWatch: Job? = null
    private val listens = ListenCounter(SystemClock::elapsedRealtime)
    private var listenCheck: Job? = null
    private var timeReport: Job? = null
    private var refreshedLinkFor: String? = null
    private var crossfader: Crossfader? = null
    private var songOnly: SongOnly? = null

    override fun onCreate() {
        super.onCreate()
        val dataSources = StreamDataSource.factory(this, client, resolver, offline, prefs)
        val music = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val place = SongPlace()
        val player = ExoPlayer.Builder(this, BassTapRenderers(this, bassMeter, place, soundSetting::heard))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
            .setAudioAttributes(music, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Start as soon as ~0.75 s of audio is in (the default waits for 2.5 s).
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 120_000, 750, 2_000)
                    .build(),
            )
            .build()
        // Song only: talking in music videos is skipped, and the crossfade ends where the music does.
        val sleep = SleepStopper(player, sleepTimer, scope, setLoudness = { crossfader?.loudness = it })
        val talkSkipper = SongOnly(player, prefs, scope, nonMusicParts, stopHere = sleep::stopHere)
        songOnly = talkSkipper
        // The crossfade's second player only plays the old song's last seconds. It
        // shares the main player's audio focus (it never asks for its own).
        crossfader = Crossfader(
            main = player,
            prefs = prefs,
            scope = scope,
            mainPlace = place,
            makeTail = { tailPlace ->
                ExoPlayer.Builder(this, SongPlaceRenderers(this, tailPlace, soundSetting::heard))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
                    .setAudioAttributes(music, /* handleAudioFocus = */ false)
                    .setWakeMode(C.WAKE_MODE_NETWORK)
                    .build()
            },
            soundChanged = { soundSetting.heard() != SoundMix.Original },
            startOf = talkSkipper::startOf,
            endOf = talkSkipper::endOf,
            endsHere = sleep::atEndOfSong,
        )
        // Speed and pitch are the player's; the other effects are in its SoundChain.
        fun setSpeed(mix: SoundMix) {
            player.playbackParameters = PlaybackParameters(mix.playbackSpeed, mix.playbackPitch)
        }
        setSpeed(soundSetting.heard())
        scope.launch {
            combine(soundSetting.choice, soundSetting.comparing) { _, _ -> soundSetting.heard() }
                .distinctUntilChanged { a, b -> a.playbackSpeed == b.playbackSpeed && a.playbackPitch == b.playbackPitch }
                .collectLatest {
                    // A slider passes many speeds: only where it rests is played.
                    delay(SPEED_SETTLE_MS)
                    setSpeed(it)
                }
        }
        val events = PlayerEvents(player)
        player.addListener(events)
        // The speaker buffer's size: the bass meter looks back by that much (see BassMeter).
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                bassMeter.onOutputBuffer(
                    audioTrackConfig.bufferSize,
                    audioTrackConfig.sampleRate,
                    audioTrackConfig.channelConfig,
                    audioTrackConfig.encoding,
                )
            }
        })
        // Autoplay switched back on while the last song plays: add songs if it is time.
        scope.launch { autoplaySetting.enabled.collect { on -> if (on) events.recheck() } }

        // Covers for the notification and lock screen, through the shared client and its
        // cache (or from the phone, for downloads and the phone's own music).
        val bitmapLoader = CacheBitmapLoader(
            LocalCoverBitmapLoader(
                this,
                DataSourceBitmapLoader.Builder(this)
                    .setDataSourceFactory(DefaultDataSource.Factory(this, OkHttpDataSource.Factory(client)))
                    .setMaximumOutputDimension(COVER_PX)
                    .build(),
            ),
        )

        session = MediaSession.Builder(this, player)
            .setCallback(SessionCallback())
            .setBitmapLoader(bitmapLoader)
            .apply { openAppIntent()?.let(::setSessionActivity) }
            .build()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat_melodix) },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        reportTime()
        sleepTimer.cancel()
        crossfader?.release()
        songOnly?.release()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    /** Writes down the time heard since last time (for Wrapped). */
    private fun reportTime() {
        listens.takeHeard()?.let { playLog.addListeningTime(it.track, it.ms, System.currentTimeMillis()) }
    }

    /** Tapping the notification opens the app. */
    private fun openAppIntent(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.mapTo(ArrayList(), MediaItems::withPlaybackUri))
    }

    private inner class PlayerEvents(private val player: ExoPlayer) : Player.Listener {

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            refreshedLinkFor = null
            countListen()
            reportTime()
            mediaItem?.let { listens.start(MediaItems.toTrack(it), System.currentTimeMillis(), player.isPlaying) }
            watchListen()
            prepareAhead(enteredSong = true)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            listens.setPlaying(isPlaying)
            watchListen()
            if (isPlaying) {
                // Time heard goes to Wrapped every few seconds, so it is live there.
                timeReport?.cancel()
                timeReport = scope.launch {
                    while (true) {
                        delay(TIME_REPORT_MS)
                        reportTime()
                    }
                }
            } else {
                timeReport?.cancel()
                reportTime()
            }
        }

        /** Writes the song into the play history once it has been heard long enough. */
        private fun countListen() {
            listens.takeListen(songLengthMs())?.let { playLog.record(it.track, it.heardMs, it.startedAtMs) }
        }

        /** While playing, wake up when the song will have been heard long enough. */
        private fun watchListen() {
            listenCheck?.cancel()
            if (!player.isPlaying) return
            listenCheck = scope.launch {
                delay(listens.msUntilCounts(songLengthMs()) + 100)
                countListen()
            }
        }

        private fun songLengthMs(): Long =
            player.duration.takeIf { it != C.TIME_UNSET } ?: player.currentMediaItem?.mediaMetadata?.durationMs ?: 0L

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            prepareAhead(enteredSong = false)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The last song ended before autoplay could add more (slow network, or the
            // queue was cleared late in the song): add them now and carry on.
            if (playbackState == Player.STATE_ENDED) prepareAhead(enteredSong = false)
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = player.currentMediaItem?.mediaId ?: return
            when {
                // Links expire. Fetch a fresh one once and carry on from the same spot.
                error.isExpiredLink() && refreshedLinkFor != id -> {
                    Log.i(TAG, "Link for $id expired, refreshing")
                    refreshedLinkFor = id
                    resolver.invalidate(id)
                    player.prepare()
                    player.play()
                }
                // This song cannot be played at all: skip it, like the old app.
                error.isUnplayable() && player.hasNextMediaItem() -> {
                    Log.w(TAG, "Skipping $id: ${error.cause?.cause?.message ?: error.message}")
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
                // Anything else (usually no internet): stop and let the user press play again.
                else -> Log.w(TAG, "Playback error on $id", error)
            }
        }

        /** Looks again whether songs should be added (autoplay was switched on). */
        fun recheck() = prepareAhead(enteredSong = false)

        /** Fetch the next song's link now, and add songs when the queue is about to run out. */
        private fun prepareAhead(enteredSong: Boolean) {
            val next = player.currentMediaItemIndex + 1
            if (next < player.mediaItemCount) {
                val nextId = player.getMediaItemAt(next).mediaId
                if (!nextId.startsWith(LOCAL_PREFIX)) resolver.prefetch(nextId, prefs.streamQuality())
            }
            if (!QueueRules.needsMoreSongs(player.mediaItemCount, player.currentMediaItemIndex)) {
                endWatch?.cancel()
                return
            }
            if (QueueRules.shouldAutoplay(player.mediaItemCount, player.currentMediaItemIndex, enteredSong, songLeftMs())) {
                autoplay()
            } else {
                watchEnd()
            }
        }

        /**
         * The last song is playing but it is not time for autoplay yet (the user cleared
         * the queue). Check every few seconds until it is.
         */
        private fun watchEnd() {
            if (endWatch?.isActive == true) return
            endWatch = scope.launch {
                while (QueueRules.needsMoreSongs(player.mediaItemCount, player.currentMediaItemIndex)) {
                    if (QueueRules.shouldAutoplay(player.mediaItemCount, player.currentMediaItemIndex, false, songLeftMs())) {
                        autoplay()
                        break
                    }
                    delay(END_CHECK_MS)
                }
            }
        }

        /**
         * Music left in the current song (talking at the end does not count), 0 once it
         * ended, or -1 when its length is not known yet.
         */
        private fun songLeftMs(): Long {
            val id = player.currentMediaItem?.mediaId
            return when {
                player.playbackState == Player.STATE_ENDED -> 0
                player.duration == C.TIME_UNSET || id == null -> -1
                else -> {
                    val end = songOnly?.endOf(id, player.duration) ?: player.duration
                    (end - player.currentPosition).coerceAtLeast(0)
                }
            }
        }

        private fun autoplay() {
            val seed = player.currentMediaItem?.mediaId ?: return
            // A radio station on air picks the songs itself, even with autoplay off.
            val radio = stations.onAir()
            // Switched off in the queue, or the queue repeats: nothing to add.
            if ((!radio && !autoplaySetting.enabled.value) || player.repeatMode != Player.REPEAT_MODE_OFF) return
            // One run at a time, and a seed that gave nothing is not asked again and again.
            if (autoplayJob?.isActive == true || seed == autoplayFailedFor) return
            autoplayJob = scope.launch {
                val queue = (0 until player.mediaItemCount).map { MediaItems.toTrack(player.getMediaItemAt(it)) }
                val related = try {
                    if (radio) stations.nextSongs(queue) else sources.forItem(seed).related(seed)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Autoplay failed for $seed", e)
                    emptyList()
                }
                val additions = QueueRules.autoplayAdditions(queue, related)
                if (additions.isEmpty()) {
                    autoplayFailedFor = seed
                    return@launch
                }
                val ended = player.playbackState == Player.STATE_ENDED
                // A station's songs belong to it, not to autoplay (the queue shows them as yours).
                player.addMediaItems(additions.map { MediaItems.fromTrack(it, autoplay = !radio) })
                if (ended) {
                    // Goes on by itself, unless it was stopped meanwhile (pause, sleep timer).
                    player.seekToNextMediaItem()
                }
            }
        }
    }

    private fun PlaybackException.isExpiredLink(): Boolean {
        val http = causes().filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        return http != null && (http.responseCode == 403 || http.responseCode == 410)
    }

    private fun PlaybackException.isUnplayable(): Boolean = causes().any { it is NoPlayableStreamException }

    private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }

    private companion object {
        const val TAG = "MelodixPlayback"
        const val COVER_PX = 720
        const val SPEED_SETTLE_MS = 90L
        const val END_CHECK_MS = 5_000L
        /** How often the time heard is written down while music plays. */
        const val TIME_REPORT_MS = 10_000L
    }
}
