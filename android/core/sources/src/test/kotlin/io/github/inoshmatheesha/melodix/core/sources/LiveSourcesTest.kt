package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeSetup
import io.github.inoshmatheesha.melodix.core.sources.youtube.YouTubeMusicSource
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * Talks to the real YouTube Music. Skipped unless you ask for it, because it needs
 * the internet and YouTube changes over time:
 *
 *   ./gradlew :core:sources:testDebugUnitTest -Pmelodix.live=true --tests "*LiveSourcesTest*"
 */
class LiveSourcesTest {

    private val client = OkHttpClient()
    private val youTube = YouTubeMusicSource(NewPipeSetup(client))

    @Test
    fun searchThenResolveAndDownloadAStream() = runBlocking {
        assumeTrue(System.getProperty("melodix.live") == "true")

        lateinit var results: io.github.inoshmatheesha.melodix.core.model.SearchResults
        val searchMs = measureTimeMillis { results = youTube.search("Bohemian Rhapsody Queen").last() }
        println("search: ${searchMs}ms songs=${results.songs.size} artists=${results.artists.size} " +
            "albums=${results.albums.size} playlists=${results.playlists.size}")
        results.songs.take(3).forEach { println("  song $it") }
        results.albums.take(2).forEach { println("  album $it") }
        results.artists.take(1).forEach { println("  artist $it") }
        assertTrue(results.songs.isNotEmpty())

        val song = results.songs.first()
        lateinit var stream: io.github.inoshmatheesha.melodix.core.model.AudioStream
        val streamMs = measureTimeMillis { stream = youTube.stream(song.id, AudioQuality.High) }
        println("stream: ${streamMs}ms ${stream.mimeType} ${stream.bitrateKbps}kbps headers=${stream.headers.keys}")
        // A second song, now that NewPipe is warm: this is the usual tap-to-play cost.
        results.songs.drop(1).take(2).forEach { other ->
            println("stream (warm): ${measureTimeMillis { youTube.stream(other.id, AudioQuality.High) }}ms")
        }

        // The link must really serve audio, with the headers we give the player.
        val request = Request.Builder().url(stream.url).header("Range", "bytes=0-65535")
            .apply { stream.headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(request).execute().use { response ->
            println("download: HTTP ${response.code} ${response.body.bytes().size} bytes")
            assertTrue(response.code == 200 || response.code == 206)
        }

        val related = youTube.related(song.id)
        println("related: ${related.size}, first ${related.take(3).map { it.title }}")
        assertTrue(related.isNotEmpty())

        results.albums.firstOrNull()?.let { album ->
            val tracks = youTube.collectionTracks(album)
            println("album '${album.title}': ${tracks.size} tracks, first ${tracks.firstOrNull()}")
        }
        println("suggestions: ${youTube.suggestions("bohem")}")
    }
}
