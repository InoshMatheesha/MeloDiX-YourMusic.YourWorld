package io.github.inoshmatheesha.melodix.core.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import io.github.inoshmatheesha.melodix.core.model.Track

/**
 * How songs travel through Media3.
 *
 * A queued song does not hold a stream link (links expire after a few hours). Its URI
 * is "melodix://track/<trackId>", and [StreamDataSource] swaps that for a fresh link
 * the moment the player starts loading it.
 */
internal object MediaItems {
    private const val SCHEME = "melodix"
    private const val HOST = "track"
    private const val EXTRA_ARTISTS = "melodix.artists"
    private const val EXTRA_AUTOPLAY = "melodix.autoplay"

    fun playbackUri(trackId: String): Uri = Uri.Builder().scheme(SCHEME).authority(HOST).appendPath(trackId).build()

    /** The track id inside a "melodix://track/<id>" URI, or null for any other URI. */
    fun trackIdOf(uri: Uri): String? = if (uri.scheme == SCHEME && uri.host == HOST) uri.lastPathSegment else null

    /** A song for the player; [autoplay] marks the ones autoplay added (shown apart in the queue). */
    fun fromTrack(track: Track, autoplay: Boolean = false): MediaItem = MediaItem.Builder()
        .setMediaId(track.id)
        .setUri(playbackUri(track.id))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artistLine)
                .setAlbumTitle(track.album)
                .setArtworkUri(track.artworkUrl?.let(Uri::parse))
                .setDurationMs(track.durationMs.takeIf { it > 0 })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(
                    Bundle().apply {
                        putStringArrayList(EXTRA_ARTISTS, ArrayList(track.artists))
                        if (autoplay) putBoolean(EXTRA_AUTOPLAY, true)
                    },
                )
                .build(),
        )
        .build()

    /** Whether autoplay added this song. */
    fun isAutoplay(item: MediaItem): Boolean = item.mediaMetadata.extras?.getBoolean(EXTRA_AUTOPLAY) == true

    /** The same song, marked or unmarked as added by autoplay. */
    fun withAutoplay(item: MediaItem, autoplay: Boolean): MediaItem = fromTrack(toTrack(item), autoplay)

    fun toTrack(item: MediaItem): Track {
        val meta = item.mediaMetadata
        val artists = meta.extras?.getStringArrayList(EXTRA_ARTISTS)
            ?: meta.artist?.toString()?.split(", ")?.filter { it.isNotBlank() }
            ?: emptyList()
        return Track(
            id = item.mediaId,
            title = meta.title?.toString().orEmpty(),
            artists = artists,
            album = meta.albumTitle?.toString(),
            durationMs = meta.durationMs ?: 0,
            artworkUrl = meta.artworkUri?.toString(),
        )
    }

    /**
     * Songs sent from the app to the service lose their URI on the way (Media3 does not
     * pass it on), so the service puts it back.
     */
    fun withPlaybackUri(item: MediaItem): MediaItem = item.buildUpon().setUri(playbackUri(item.mediaId)).build()
}
