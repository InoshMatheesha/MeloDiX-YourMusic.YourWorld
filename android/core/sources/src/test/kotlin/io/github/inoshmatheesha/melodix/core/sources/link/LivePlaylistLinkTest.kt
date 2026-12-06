package io.github.inoshmatheesha.melodix.core.sources.link

import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeItems
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeSetup
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_SONGS

/**
 * Reads a real Spotify playlist and finds its songs on YouTube Music, printing every
 * song that was left out with what YouTube Music offered. Skipped unless asked for:
 *
 *   ./gradlew :core:sources:testDebugUnitTest -Pmelodix.live=true --tests "*LivePlaylistLinkTest*"
 */
class LivePlaylistLinkTest {

    private val client = OkHttpClient()
    private val newPipe = NewPipeSetup(client)
    private val source = PlaylistLinkSource(newPipe, client)

    @Test
    fun findsTheSongsOfASpotifyPlaylist() = runBlocking {
        assumeTrue(System.getProperty("melodix.live") == "true")
        val playlist = source.read(PlaylistLink.Spotify(System.getProperty("melodix.spotify") ?: "37i9dQZF1DXcBWIGoYBM5M"))
        var found = 0
        playlist.wanted.forEach { song ->
            val match = source.find(song)
            if (match != null) {
                found++
                println("OK   ${song.title} / ${song.artists} -> ${match.title} / ${match.artists}")
            } else {
                println("MISS ${song.title} / ${song.artists} ${song.durationMs / 1000}s  query='${SongMatch.query(song)}'")
                val service = ServiceList.YouTube
                val handler = service.searchQHFactory.fromQuery(SongMatch.query(song), listOf(MUSIC_SONGS), "")
                SearchInfo.getInfo(service, handler).relatedItems.take(8).forEach { item ->
                    val t = NewPipeItems.track(item, { _: String -> "yt:x" })
                    println("       - ${t?.title} / ${t?.artists} ${t?.durationMs?.div(1000)}s")
                }
            }
        }
        println("found $found of ${playlist.wanted.size}")
    }
}
