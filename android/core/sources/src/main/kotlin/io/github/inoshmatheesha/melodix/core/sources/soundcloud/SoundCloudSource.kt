package io.github.inoshmatheesha.melodix.core.sources.soundcloud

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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SoundCloud, through NewPipe Extractor. Used when YouTube Music finds nothing or fails.
 *
 * SoundCloud ids are long numbers that need an extra request to turn back into a
 * link, so our ids keep the link path instead: "sc:<user>/<track>", "scpl:<user>/sets/<set>".
 */
@Singleton
class SoundCloudSource @Inject constructor(private val newPipe: NewPipeSetup) : MusicSource {

    override val id: String = ID

    private val service get() = ServiceList.SoundCloud

    override fun search(query: String): Flow<SearchResults> = flow {
        newPipe.ensureReady()
        val handler = service.searchQHFactory.fromQuery(query, listOf(TRACKS_FILTER), "")
        val songs = SearchInfo.getInfo(service, handler).relatedItems
            .mapNotNull { NewPipeItems.track(it, { url -> idFor(ID, url) }) }
        emit(SearchResults(songs = songs))
    }.flowOn(Dispatchers.IO)

    override suspend fun suggestions(query: String): List<String> = emptyList()

    override suspend fun stream(trackId: String, quality: AudioQuality): AudioStream = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val info = try {
            StreamInfo.getInfo(service, urlFor(trackId))
        } catch (e: ContentNotAvailableException) {
            throw NoPlayableStreamException(trackId, e)
        }
        val audio = NewPipeItems.pickAudio(info.audioStreams, quality) ?: throw NoPlayableStreamException(trackId)
        AudioStream(
            url = audio.content,
            mimeType = audio.format?.mimeType,
            bitrateKbps = NewPipeItems.kbps(audio),
            // SoundCloud links last a short while and do not say when they end.
            expiresAtMs = StreamCache.expiryOf(audio.content, System.currentTimeMillis(), fallbackTtlMs = 20 * 60_000L),
        )
    }

    override suspend fun related(trackId: String): List<Track> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val info = StreamInfo.getInfo(service, urlFor(trackId))
        val tracks = info.relatedItems.mapNotNull { NewPipeItems.track(it, { url -> idFor(ID, url) }) }
        OriginalFirst.originalsOnly(tracks.filter { it.id != trackId })
    }

    override suspend fun collectionTracks(collection: Collection): List<Track> = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val info = PlaylistInfo.getInfo(service, urlFor(collection.id))
        val album = collection.title.takeIf { collection.kind == CollectionKind.Album }
        info.relatedItems.mapNotNull { NewPipeItems.track(it, { url -> idFor(ID, url) }, collection.artworkUrl, album) }
    }

    companion object {
        const val ID = "sc"
        private const val TRACKS_FILTER = "tracks"
        private const val BASE = "https://soundcloud.com/"

        /** "https://soundcloud.com/user/track?x" -> "sc:user/track". */
        internal fun idFor(prefix: String, url: String): String? {
            val path = url.substringAfter("soundcloud.com/", "").substringBefore('?').trim('/')
            return if (path.isEmpty()) null else "$prefix:$path"
        }

        internal fun urlFor(itemId: String): String = BASE + itemId.substringAfter(':')
    }
}
