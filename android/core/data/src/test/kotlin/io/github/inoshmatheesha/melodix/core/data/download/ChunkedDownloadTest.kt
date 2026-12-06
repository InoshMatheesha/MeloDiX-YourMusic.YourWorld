package io.github.inoshmatheesha.melodix.core.data.download

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.random.Random

/** Downloads in pieces against a small local server. */
class ChunkedDownloadTest {

    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val file = ByteArray(10_000).also { Random(7).nextBytes(it) }
    private val ranges = mutableListOf<String?>()

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    /** Answers Range requests like a music host. */
    private fun servesRanges(body: ByteArray = file) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                synchronized(ranges) { ranges += range }
                val (from, to) = range!!.removePrefix("bytes=").split('-').map { it.toInt() }
                if (from >= body.size) return MockResponse.Builder().code(416).build()
                val end = minOf(to, body.size - 1)
                return MockResponse.Builder()
                    .code(206)
                    .addHeader("Content-Range", "bytes $from-$end/${body.size}")
                    .body(okio.Buffer().write(body, from, end - from + 1))
                    .build()
            }
        }
    }

    @Test
    fun downloadsInPieces() = runBlocking {
        servesRanges()
        val out = folder.newFile("song.m4a")
        val progress = mutableListOf<Float>()
        val size = ChunkedDownload(client, chunkBytes = 4_000).fetch(server.url("/a").toString(), mapOf("X-Test" to "1"), out) { progress += it }
        assertEquals(10_000L, size)
        assertArrayEquals(file, out.readBytes())
        assertEquals(listOf("bytes=0-3999", "bytes=4000-7999", "bytes=8000-11999"), ranges)
        assertEquals(1f, progress.last())
    }

    @Test
    fun sizeAMultipleOfThePieceEndsCleanly() = runBlocking {
        val body = file.copyOf(8_000)
        servesRanges(body)
        val out = folder.newFile("even.m4a")
        val size = ChunkedDownload(client, chunkBytes = 4_000).fetch(server.url("/a").toString(), emptyMap(), out) {}
        assertEquals(8_000L, size)
        assertArrayEquals(body, out.readBytes())
    }

    @Test
    fun aServerWithoutRangeSendsTheWholeFile() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(file)).build())
        val out = folder.newFile("whole.m4a")
        val size = ChunkedDownload(client, chunkBytes = 4_000).fetch(server.url("/a").toString(), emptyMap(), out) {}
        assertEquals(10_000L, size)
        assertArrayEquals(file, out.readBytes())
    }

    @Test
    fun anErrorFails() {
        server.enqueue(MockResponse.Builder().code(403).build())
        val out = folder.newFile("no.m4a")
        val failed = runCatching {
            runBlocking { ChunkedDownload(client).fetch(server.url("/a").toString(), emptyMap(), out) {} }
        }.exceptionOrNull()
        assertTrue(failed is IOException)
    }

    @Test
    fun readsTheTotalSize() {
        assertEquals(4567L, ChunkedDownload.totalOf("bytes 0-1023/4567"))
        assertNull(ChunkedDownload.totalOf("bytes 0-1023/*"))
        assertNull(ChunkedDownload.totalOf(null))
    }

    @Test
    fun fileNamesAndExtensions() {
        assertEquals("yt_abc-1_x", Downloads.fileName("yt:abc-1/x"))
        assertEquals("m4a", Downloads.extensionFor("audio/mp4"))
        assertEquals("webm", Downloads.extensionFor("audio/webm"))
        assertEquals("opus", Downloads.extensionFor("audio/ogg"))
        assertEquals("audio", Downloads.extensionFor(null))
    }
}
