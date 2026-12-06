package io.github.inoshmatheesha.melodix.core.data.lyrics

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** The LRCLIB look-up against a small local server. */
class LrcLibTest {

    private val server = MockWebServer()
    private val asked = mutableListOf<String>()

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun answer(get: Pair<Int, String>, search: String = "[]") {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.url
                synchronized(asked) { asked += url.encodedPath + "?" + url.encodedQuery }
                return when (url.encodedPath) {
                    "/api/get" -> MockResponse.Builder().code(get.first).body(get.second).build()
                    else -> MockResponse.Builder().code(200).body(search).build()
                }
            }
        }
    }

    private fun lib() = LrcLib(OkHttpClient(), server.url("/"))

    @Test
    fun anExactMatchIsUsedWithTheCleanNamesAndLength() = runBlocking {
        answer(200 to """{"trackName":"Numb","artistName":"Linkin Park","duration":185,"syncedLyrics":"[00:01.00]Hi"}""")
        val song = lib().find("Numb (Official Video)", "Linkin Park - Topic", durationMs = 185_400)!!
        assertEquals("[00:01.00]Hi", song.syncedLyrics)
        assertTrue(asked.single(), asked.single().contains("track_name=Numb&artist_name=Linkin%20Park&duration=185"))
    }

    @Test
    fun notFoundSearchesAndPicksSyncedOfTheRightLength() = runBlocking {
        answer(
            404 to "{}",
            search = """[
                {"duration":240,"syncedLyrics":"[00:01.00]Long version"},
                {"duration":186,"plainLyrics":"Plain only"},
                {"duration":184,"syncedLyrics":"[00:01.00]Right one"}
            ]""",
        )
        val song = lib().find("Numb", "Linkin Park", durationMs = 185_000)!!
        assertEquals("[00:01.00]Right one", song.syncedLyrics)
    }

    @Test
    fun nothingFoundIsNull() = runBlocking {
        answer(404 to "{}")
        assertNull(lib().find("Unknown", "Nobody", 200_000))
    }

    @Test
    fun aServerErrorIsAnError() {
        answer(500 to "oops")
        val failed = runCatching { runBlocking { lib().find("Numb", "Linkin Park", 0) } }.exceptionOrNull()
        assertTrue(failed is IOException)
    }

    @Test
    fun pickPrefersSyncedThenTheClosestLength() {
        val picked = LrcLib.pick(
            listOf(
                LrcLibSong(duration = 200.0, plainLyrics = "plain"),
                LrcLibSong(duration = 205.0, syncedLyrics = "far"),
                LrcLibSong(duration = 201.0, syncedLyrics = "near"),
                LrcLibSong(duration = 300.0, syncedLyrics = "other version"),
            ),
            durationMs = 200_000,
        )
        assertEquals("near", picked?.syncedLyrics)
        // Length unknown: any length will do.
        assertEquals("other version", LrcLib.pick(listOf(LrcLibSong(duration = 300.0, syncedLyrics = "other version")), 0)?.syncedLyrics)
        assertTrue(LrcLib.pick(listOf(LrcLibSong(duration = 100.0, instrumental = true)), 100_000)!!.instrumental)
    }
}
