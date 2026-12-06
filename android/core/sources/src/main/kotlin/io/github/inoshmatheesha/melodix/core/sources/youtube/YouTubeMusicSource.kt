package io.github.inoshmatheesha.melodix.core.sources.youtube

import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.AudioStream
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.CollectionKind
import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.MusicSource
import io.github.inoshmatheesha.melodix.core.sources.NoPlayableStreamException
import io.github.inoshmatheesha.melodix.core.sources.OriginalFirst
import io.github.inoshmatheesha.melodix.core.sources.StreamCache
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeItems
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeSetup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
import org.schabi.newpipe.extractor.stream.StreamInfo
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube Music, through NewPipe Extractor. The main source of Melodix.
 *
 * Ids: songs "yt:<videoId>", albums and playlists "ytpl:<listId>", artists "ytch:<channelId>".
 */
@Singleton
class YouTubeMusicSource @Inject constructor(private val newPipe: NewPipeSetup) : MusicSource {

    override val id: String = ID

    private val service get() = ServiceList.YouTube

    override fun search(query: String): Flow<SearchResults> = channelFlow {
        newPipe.ensureReady()
        val lock = Mutex()
        var results = SearchResults()
        val errors = mutableListOf<Throwable>()

        // The four groups load in parallel; the screen updates as each one lands.
        fun group(filter: String, apply: (SearchResults, List<InfoItem>) -> SearchResults) = launch {
            val items = runCatching { searchItems(query, filter) }
            lock.withLock {
                items.onSuccess { results = apply(results, it) }.onFailure { errors += it }
                send(results)
            }
        }
        val groups = listOf(
            group(MUSIC_SONGS) { r, items -> r.copy(songs = items.mapNotNull(::toTrack)) },
            group(MUSIC_ARTISTS) { r, items -> r.copy(artists = items.mapNotNull { NewPipeItems.artist(it, ::channelId) }) },
            group(MUSIC_ALBUMS) { r, items ->
                r.copy(albums = items.mapNotNull { NewPipeItems.collection(it, CollectionKind.Album, ::playlistId) })
            },
            group(MUSIC_PLAYLISTS) { r, items ->
                r.copy(playlists = items.mapNotNull { NewPipeItems.collection(it, CollectionKind.Playlist, ::playlistId) })
            },
        )
        groups.joinAll()
        // One group failing is fine (the others still show). All failing means offline or blocked.
        if (errors.size == groups.size) throw errors.first()
    }.flowOn(Dispatchers.IO)

    private fun searchItems(query: String, filter: String): List<InfoItem> {
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
        return SearchInfo.getInfo(service, handler).relatedItems
    }

    override suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        newPipe.ensureReady()
        service.suggestionExtractor.suggestionList(query)
    }

    override suspend fun stream(trackId: String, quality: AudioQuality): AudioStream = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val videoId = trackId.removePrefix("$ID:")
        val info = try {
            StreamInfo.getInfo(service, WATCH_URL + videoId)
        } catch (e: ContentNotAvailableException) {
            throw NoPlayableStreamException(trackId, e)
        }
        val audio = NewPipeItems.pickAudio(info.audioStreams, quality) ?: throw NoPlayableStreamException(trackId)
        val url = audio.content
        AudioStream(
            url = url,
            mimeType = audio.format?.mimeType,
            bitrateKbps = NewPipeItems.kbps(audio),
            expiresAtMs = StreamCache.expiryOf(url, System.currentTimeMillis()),
            headers = playbackHeaders(url),
        )
    }

    /** YouTube only serves a link to the same kind of client that asked for it. */
    private fun playbackHeaders(url: String): Map<String, String> =
        if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
            mapOf("User-Agent" to YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization()))
        } else {
            emptyMap()
        }

    override suspend fun related(trackId: String): List<Track> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val videoId = trackId.removePrefix("$ID:")
        // YouTube Music's own radio for the song ("RDAMVM" + id): the same mix the app plays.
        val radio = PlaylistInfo.getInfo(service, "$WATCH_URL$videoId&list=RDAMVM$videoId")
        val tracks = radio.relatedItems.mapNotNull(::toTrack).filter { it.id != trackId }.distinctBy { it.id }
        OriginalFirst.originalsOnly(tracks)
    }

    override suspend fun collectionTracks(collection: Collection): List<Track> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val listId = collection.id.substringAfter(':')
        val url = PLAYLIST_URL + listId
        val info = PlaylistInfo.getInfo(service, url)
        val items = info.relatedItems.toMutableList()
        // Long playlists come in pages; a few pages are plenty for playing.
        var page = info.nextPage
        var pages = 0
        while (page != null && pages < MAX_EXTRA_PAGES) {
            val more = PlaylistInfo.getMoreItems(service, url, page)
            items += more.items
            page = more.nextPage
            pages++
        }
        val tracks = items.mapNotNull { NewPipeItems.track(it, ::videoId, collection.artworkUrl) }
        if (collection.kind == CollectionKind.Album) {
            // Album songs show the album cover and artist (the videos have letterboxed
            // thumbnails and channel names like "Queen Official").
            tracks.map { track ->
                track.copy(
                    album = collection.title,
                    artworkUrl = collection.artworkUrl ?: track.artworkUrl,
                    artists = collection.subtitle?.let(::listOf) ?: track.artists,
                )
            }
        } else {
            tracks
        }
    }

    private fun toTrack(item: InfoItem): Track? = NewPipeItems.track(item, ::videoId)

    private fun videoId(url: String): String? =
        runCatching { "$ID:" + service.streamLHFactory.getId(url) }.getOrNull()

    private fun playlistId(url: String): String? =
        runCatching { "$PLAYLIST_PREFIX:" + service.playlistLHFactory.getId(url) }.getOrNull()

    private fun channelId(url: String): String? =
        runCatching { "$CHANNEL_PREFIX:" + service.channelLHFactory.getId(url) }.getOrNull()

    companion object {
        const val ID = "yt"
        const val PLAYLIST_PREFIX = "ytpl"
        const val CHANNEL_PREFIX = "ytch"
        private const val WATCH_URL = "https://www.youtube.com/watch?v="
        private const val PLAYLIST_URL = "https://www.youtube.com/playlist?list="
        private const val MAX_EXTRA_PAGES = 3
    }
}
