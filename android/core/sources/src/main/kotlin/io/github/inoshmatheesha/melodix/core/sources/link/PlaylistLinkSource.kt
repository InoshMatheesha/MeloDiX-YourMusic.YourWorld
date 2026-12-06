package io.github.inoshmatheesha.melodix.core.sources.link

import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeItems
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeSetup
import io.github.inoshmatheesha.melodix.core.sources.youtube.YouTubeMusicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** A playlist from a pasted link, before it is saved. */
data class LinkedPlaylist(
    val name: String,
    val coverUrl: String?,
    /** Songs that play as they are (a YouTube or YouTube Music playlist). */
    val tracks: List<Track> = emptyList(),
    /** Songs to find on YouTube Music first (a Spotify playlist). */
    val wanted: List<WantedSong> = emptyList(),
    /** Spotify's public page lists only the first part of a longer playlist. */
    val maybeCut: Boolean = false,
)

/** The playlist is private, removed, or the link is not a playlist. */
class PlaylistNotFoundException(message: String) : IOException(message)

/**
 * Brings playlists in from links: YouTube Music and YouTube playlists (read like any
 * other YouTube playlist) and Spotify playlists (their public page, then every song is
 * looked up on YouTube Music). Only called when someone pastes a link.
 */
@Singleton
class PlaylistLinkSource @Inject constructor(
    private val newPipe: NewPipeSetup,
    private val client: OkHttpClient,
) {
    private val service get() = ServiceList.YouTube

    suspend fun read(link: PlaylistLink): LinkedPlaylist = when (link) {
        is PlaylistLink.YouTube -> youTube(link.listId)
        is PlaylistLink.Spotify -> spotify(link.id)
    }

    /**
     * The YouTube Music song for [song], or null when there is no good match.
     * A search that fails (a weak connection, YouTube busy) is tried again a few
     * times; if it still fails, this throws, so "not found" is never a network error.
     */
    suspend fun find(song: WantedSong): Track? = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val handler = service.searchQHFactory.fromQuery(SongMatch.query(song), listOf(MUSIC_SONGS), "")
        val results = tryAgainOnError { SearchInfo.getInfo(service, handler) }
            .relatedItems.mapNotNull(::toTrack).take(SEARCH_RESULTS)
        SongMatch.best(song, results)
    }

    /** Runs [block]; when it fails, waits a little (longer each time) and runs it again. */
    private suspend fun <T> tryAgainOnError(block: () -> T): T {
        repeat(SEARCH_TRIES - 1) { attempt ->
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                delay(RETRY_WAIT_MS * (attempt + 1))
            }
        }
        return block()
    }

    private suspend fun youTube(listId: String): LinkedPlaylist = withContext(Dispatchers.IO) {
        newPipe.ensureReady()
        val url = PLAYLIST_URL + listId
        val info = runCatching { PlaylistInfo.getInfo(service, url) }
            .getOrElse { throw PlaylistNotFoundException("YouTube playlist $listId: ${it.message}") }
        val items = info.relatedItems.toMutableList<InfoItem>()
        var page = info.nextPage
        while (page != null && items.size < MAX_SONGS) {
            val more = PlaylistInfo.getMoreItems(service, url, page)
            items += more.items
            page = more.nextPage
        }
        val tracks = items.mapNotNull(::toTrack).distinctBy { it.id }.take(MAX_SONGS)
        LinkedPlaylist(
            name = info.name?.takeIf { it.isNotBlank() } ?: "YouTube playlist",
            coverUrl = tracks.firstOrNull()?.artworkUrl,
            tracks = tracks,
        )
    }

    private suspend fun spotify(id: String): LinkedPlaylist = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$id")
            .header("User-Agent", BROWSER)
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        val html = client.newCall(request).execute().use { response ->
            if (response.code == 404) throw PlaylistNotFoundException("Spotify playlist $id not found")
            if (!response.isSuccessful) throw IOException("Spotify said ${response.code}")
            response.body.string()
        }
        val page = SpotifyEmbed.parse(html) ?: throw PlaylistNotFoundException("Spotify playlist $id has no public songs")
        if (page.songs.isEmpty()) throw PlaylistNotFoundException("Spotify playlist $id is empty or private")
        LinkedPlaylist(
            name = page.name,
            coverUrl = page.coverUrl,
            wanted = page.songs,
            maybeCut = page.songs.size >= SPOTIFY_PAGE_MAX,
        )
    }

    private fun toTrack(item: InfoItem): Track? = NewPipeItems.track(item, ::videoId)

    private fun videoId(url: String): String? =
        runCatching { "${YouTubeMusicSource.ID}:" + service.streamLHFactory.getId(url) }.getOrNull()

    private companion object {
        const val PLAYLIST_URL = "https://www.youtube.com/playlist?list="

        /** Longer playlists are cut here (a playlist this long is an archive, not a playlist). */
        const val MAX_SONGS = 1_000

        /** Search results looked at for each Spotify song. */
        const val SEARCH_RESULTS = 8

        /** Each song's search is tried at most this many times. */
        const val SEARCH_TRIES = 3

        /** Wait before trying a failed search again (longer for each try). */
        const val RETRY_WAIT_MS = 800L

        /** Spotify's public page stops listing songs at about this many. */
        const val SPOTIFY_PAGE_MAX = 100

        /** Spotify serves its public page to web browsers. */
        const val BROWSER = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    }
}
