package io.github.inoshmatheesha.melodix.core.sources.newpipe

import io.github.inoshmatheesha.melodix.core.model.Artist
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.CollectionKind
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.Artwork
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Turns NewPipe's items into our model types. Each source passes a function that
 * makes our id from the item's URL (or returns null to skip the item).
 */
internal object NewPipeItems {

    fun track(item: InfoItem, idOf: (String) -> String?, fallbackArtwork: String? = null, album: String? = null): Track? {
        if (item !is StreamInfoItem) return null
        val id = idOf(item.url) ?: return null
        return Track(
            id = id,
            title = item.name.orEmpty().trim(),
            artists = listOfNotNull(cleanArtist(item.uploaderName)),
            album = album,
            durationMs = if (item.duration > 0) item.duration * 1000 else 0,
            artworkUrl = Artwork.best(item.thumbnails) ?: fallbackArtwork,
        )
    }

    fun artist(item: InfoItem, idOf: (String) -> String?): Artist? {
        if (item !is ChannelInfoItem) return null
        val id = idOf(item.url) ?: return null
        return Artist(id = id, name = cleanArtist(item.name) ?: return null, artworkUrl = Artwork.best(item.thumbnails))
    }

    fun collection(item: InfoItem, kind: CollectionKind, idOf: (String) -> String?): Collection? {
        if (item !is PlaylistInfoItem) return null
        val id = idOf(item.url) ?: return null
        return Collection(
            id = id,
            kind = kind,
            title = item.name.orEmpty().trim(),
            subtitle = cleanArtist(item.uploaderName),
            artworkUrl = Artwork.best(item.thumbnails),
            trackCount = item.streamCount.takeIf { it >= 0 }?.toInt(),
        )
    }

    /** "Artist - Topic" (YouTube's auto channels) becomes "Artist". Blank becomes null. */
    fun cleanArtist(name: String?): String? =
        name?.removeSuffix(" - Topic")?.trim()?.takeIf { it.isNotEmpty() }

    /** Audio formats ExoPlayer plays as a plain file on every Android version we support. */
    private val playableFormats = setOf(MediaFormat.M4A, MediaFormat.WEBMA_OPUS, MediaFormat.MP3, MediaFormat.OPUS)

    /**
     * The audio stream to play for [quality]: only direct file links in the original
     * language (never a dubbed or audio-description track).
     * High = the best bitrate, Normal = the best up to ~140 kbps, DataSaver = the smallest.
     */
    fun pickAudio(streams: List<AudioStream>, quality: AudioQuality): AudioStream? {
        val playable = streams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format in playableFormats
        }
        val original = playable.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
        val pool = original.ifEmpty { playable }
        if (pool.isEmpty()) return null
        return when (quality) {
            AudioQuality.High -> pool.maxBy { kbps(it) }
            AudioQuality.Normal -> pool.filter { kbps(it) in 1..NORMAL_MAX_KBPS }.maxByOrNull { kbps(it) }
                ?: pool.minBy { kbps(it) }
            AudioQuality.DataSaver -> pool.minBy { kbps(it).takeIf { k -> k > 0 } ?: Int.MAX_VALUE }
        }
    }

    /** Bitrate in kbps (0 when unknown). */
    fun kbps(stream: AudioStream): Int = when {
        stream.averageBitrate > 0 -> stream.averageBitrate
        stream.bitrate > 0 -> stream.bitrate / 1000
        else -> 0
    }

    private const val NORMAL_MAX_KBPS = 140
}
