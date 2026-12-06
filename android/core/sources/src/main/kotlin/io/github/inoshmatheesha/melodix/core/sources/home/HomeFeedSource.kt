package io.github.inoshmatheesha.melodix.core.sources.home

import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.CollectionKind
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.OriginalFirst
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeItems
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeSetup
import io.github.inoshmatheesha.melodix.core.sources.youtube.YouTubeMusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.VIDEOS
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the Home rows that are not about your own listening are made of: YouTube
 * Charts, YouTube Music searches and the Sri Lanka trending list. All of it is
 * YouTube, the main music source; nothing else is contacted.
 */
@Singleton
class HomeFeedSource @Inject constructor(private val newPipe: NewPipeSetup) {

    private val service get() = ServiceList.YouTube

    /** YouTube Charts: this week's trending music videos in a [country] ("IN", "US", ...). */
    suspend fun chart(country: String, limit: Int = 25): List<Track> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val extractor = service.kioskList.getExtractorById(TRENDING_MUSIC, null)
        extractor.forceContentCountry(ContentCountry(country))
        extractor.fetchPage()
        extractor.initialPage.items.mapNotNull(::toTrack).distinctBy { it.id }.take(limit)
    }

    /** Songs for a YouTube Music search (originals only), for the genre rows. */
    suspend fun songs(query: String, limit: Int = 20): List<Track> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        // Originals only, unless the search itself asks for a kind ("lofi chill songs").
        search(query, MUSIC_SONGS).mapNotNull(::toTrack)
            .filterNot { OriginalFirst.isUnwantedVariant(it, query) }
            // "3 hours of lofi" and other long mixes are not songs.
            .filter { it.durationMs <= MAX_SONG_MS }
            .distinctBy { it.id }
            .take(limit)
    }

    /** Albums for a YouTube Music search. */
    suspend fun albums(query: String, limit: Int = 24): List<Collection> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        search(query, MUSIC_ALBUMS)
            .mapNotNull { NewPipeItems.collection(it, CollectionKind.Album, ::playlistId) }
            .distinctBy { it.id }
            .take(limit)
    }

    /** The photo of the artist called [name] on YouTube Music, or null. */
    suspend fun artistImage(name: String): String? = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val artists = search(name, MUSIC_ARTISTS).mapNotNull { NewPipeItems.artist(it, ::channelId) }
        (artists.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: artists.firstOrNull())?.artworkUrl
    }

    /**
     * "Trending in Sri Lanka" (see [SriLankaTrending]): the trending music videos are
     * found first (two searches at a time), then each is swapped for its song version
     * on YouTube Music, so the row plays just the music with no video intros. Videos
     * that have no song version are left out.
     */
    suspend fun sriLankaTrending(year: Int, max: Int = 30): List<Track> = coroutineScope {
        newPipe.ensureReady()
        val lists = SriLankaTrending.queries(year).chunked(2).flatMap { pair ->
            pair.map { query -> async(Dispatchers.IO) { runCatching { videoCandidates(query) }.getOrDefault(emptyList()) } }.awaitAll()
        }
        // More videos than needed: some will have no song version.
        val videos = SriLankaTrending.pick(lists, year, max = max + max / 2)
        videos.chunked(SONG_LOOKUPS).flatMap { batch ->
            batch.map { video -> async(Dispatchers.IO) { runCatching { songVersion(video) }.getOrNull() } }.awaitAll()
        }
            .filterNotNull()
            .distinctBy { it.id }
            .take(max)
    }

    /** The YouTube Music song for a trending [video], or null when there is none. */
    private fun songVersion(video: Track): Track? {
        val query = (listOf(video.title) + video.artists).joinToString(" ")
        val songs = search(query, MUSIC_SONGS).mapNotNull(::toTrack).take(SONG_RESULTS)
        return SriLankaTrending.songVersion(video, songs)
    }

    private fun videoCandidates(query: String): List<VideoCandidate> =
        search(query, VIDEOS).filterIsInstance<StreamInfoItem>().mapNotNull { item ->
            val id = runCatching { service.streamLHFactory.getId(item.url) }.getOrNull() ?: return@mapNotNull null
            VideoCandidate(
                videoId = id,
                title = item.name.orEmpty(),
                channel = item.uploaderName.orEmpty(),
                durationSec = item.duration.coerceAtLeast(0),
                views = item.viewCount.coerceAtLeast(0),
            )
        }

    private fun search(query: String, filter: String): List<InfoItem> {
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
        return SearchInfo.getInfo(service, handler).relatedItems
    }

    private fun toTrack(item: InfoItem): Track? = NewPipeItems.track(item, ::videoId)

    private fun videoId(url: String): String? =
        runCatching { "${YouTubeMusicSource.ID}:" + service.streamLHFactory.getId(url) }.getOrNull()

    private fun playlistId(url: String): String? =
        runCatching { "${YouTubeMusicSource.PLAYLIST_PREFIX}:" + service.playlistLHFactory.getId(url) }.getOrNull()

    private fun channelId(url: String): String? =
        runCatching { "${YouTubeMusicSource.CHANNEL_PREFIX}:" + service.channelLHFactory.getId(url) }.getOrNull()

    private companion object {
        /** NewPipe's kiosk for YouTube Charts' "Trending music videos". */
        const val TRENDING_MUSIC = "trending_music"

        /** Song searches run at the same time for the trending row. */
        const val SONG_LOOKUPS = 4

        /** Song search results looked at for each trending video. */
        const val SONG_RESULTS = 8

        /** Longer than this is a mix or a compilation, not a song. */
        const val MAX_SONG_MS = 15 * 60_000L
    }
}
