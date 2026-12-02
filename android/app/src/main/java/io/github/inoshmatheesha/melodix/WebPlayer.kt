package io.github.inoshmatheesha.melodix

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * A Media3 player that plays nothing itself: the WebView plays the music.
 * It mirrors the page's now-playing state for the media session
 * (notification, lock screen, Bluetooth, Wear, Auto) and turns every command
 * into a navigator.mediaSession action on the page.
 *
 * The playlist is a three-slot window (previous / current / next) so Media3
 * always offers the skip buttons; which song is next is the page's business.
 */
@OptIn(UnstableApi::class)
class WebPlayer : SimpleBasePlayer(Looper.getMainLooper()) {

    fun refresh() = invalidateState()

    override fun getState(): State {
        val hub = PlayerHub
        val commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
            )
        if (!hub.hasTrack) {
            return State.Builder()
                .setAvailableCommands(commands.build())
                .setPlaybackState(Player.STATE_IDLE)
                .build()
        }
        commands.addAll(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        )

        val metadata = MediaMetadata.Builder()
            .setTitle(hub.title)
            .setArtist(hub.artist)
            .setAlbumTitle(hub.album.ifEmpty { null })
            .setDisplayTitle(hub.title)
            .setArtworkUri(hub.artwork.takeIf { it.startsWith("http") }?.let(Uri::parse))
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        val durationUs = if (hub.durationMs > 0) hub.durationMs * 1000 else androidx.media3.common.C.TIME_UNSET
        val playlist = listOf("previous", "current", "next").map { slot ->
            MediaItemData.Builder(slot)
                .setMediaItem(MediaItem.Builder().setMediaId(slot).setMediaMetadata(metadata).build())
                .setMediaMetadata(metadata)
                .setDurationUs(durationUs)
                .setIsSeekable(hub.durationMs > 0)
                .build()
        }

        val position = if (hub.playing) {
            PositionSupplier.getExtrapolating(hub.currentPositionMs(), hub.rate)
        } else {
            PositionSupplier.getConstant(hub.positionMs)
        }
        val builder = State.Builder()
            .setAvailableCommands(commands.build())
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(1)
            .setPlayWhenReady(hub.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(Player.STATE_READY)
            .setContentPositionMs(position)
            .setPlaybackParameters(PlaybackParameters(hub.rate))
        if (hub.jumped) {
            hub.jumped = false
            builder.setPositionDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, hub.positionMs)
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        PlayerHub.dispatch(if (playWhenReady) "play" else "pause")
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        PlayerHub.dispatch("pause")
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> PlayerHub.dispatch("nexttrack")
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> PlayerHub.dispatch("previoustrack")
            else -> when {
                mediaItemIndex == 2 -> PlayerHub.dispatch("nexttrack")
                mediaItemIndex == 0 -> PlayerHub.dispatch("previoustrack")
                positionMs >= 0 -> PlayerHub.dispatch("seekto", positionMs / 1000.0)
            }
        }
        return Futures.immediateVoidFuture()
    }
}
