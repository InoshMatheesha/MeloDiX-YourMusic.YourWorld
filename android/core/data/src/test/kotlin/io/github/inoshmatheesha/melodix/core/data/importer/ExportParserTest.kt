package io.github.inoshmatheesha.melodix.core.data.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading the old Melodix's export file. */
class ExportParserTest {

    private val sample = """
        { "format": "melodix-export", "version": 1, "exportedAt": 1765000000000,
          "liked": [
            { "id": "dQw4w9WgXcQ", "title": "One", "artist": "Artist A", "duration": 213, "platform": "youtube", "addedAt": 1764000000000 },
            { "title": "From a link", "artist": "B", "url": "https://youtu.be/9bZkp7q19f0?t=3" },
            { "title": "SoundCloud", "artist": "C", "platform": "soundcloud", "url": "https://soundcloud.com/user/track-name?in=x" },
            { "id": "local-1", "title": "My recording", "artist": "Me", "platform": "local", "path": "/music/a.mp3" },
            { "title": "", "id": "dQw4w9WgXcQ" }
          ],
          "playlists": [ { "name": "Road trip", "tracks": [ { "id": "9bZkp7q19f0", "title": "Two", "artist": "Artist B - Topic", "duration": "4:12" } ] } ],
          "history": [ { "id": "9bZkp7q19f0", "title": "Two", "artist": "Artist B", "playedAt": 1764500000000 } ],
          "stats": [ { "title": "Two", "artist": "Artist B", "plays": 7, "seconds": 1500, "lastPlayed": 1764500000000 } ],
          "somethingNew": true
        }
    """.trimIndent()

    @Test
    fun readsEveryPart() {
        val export = ExportParser.parse(sample)
        assertEquals(listOf("yt:dQw4w9WgXcQ", "yt:9bZkp7q19f0", "sc:user/track-name"), export.liked.map { it.track.id })
        assertEquals(1_764_000_000_000L, export.liked[0].likedAt)
        assertEquals(213_000L, export.liked[0].track.durationMs)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", export.liked[0].track.artworkUrl)

        val road = export.playlists.single()
        assertEquals("Road trip", road.name)
        // " - Topic" is YouTube's, not the artist's; "4:12" is minutes.
        assertEquals(listOf("Artist B"), road.tracks.single().artists)
        assertEquals(252_000L, road.tracks.single().durationMs)

        assertEquals(1_764_500_000_000L, export.history.single().playedAt)
        val stat = export.stats.single()
        // A stat is matched to the song seen elsewhere in the file, so it gets its id.
        assertEquals("yt:9bZkp7q19f0", stat.track.id)
        assertEquals(7, stat.plays)
        assertEquals(1_500_000L, stat.listenedMs)
    }

    @Test
    fun phoneFilesAndBrokenSongsAreCountedNotImported() {
        assertEquals(2, ExportParser.parse(sample).skipped)
    }

    @Test
    fun theFileKeyChangesWithTheFile() {
        val a = ExportParser.parse(sample)
        assertEquals(a.fileKey, ExportParser.parse(sample).fileKey)
        assertNotEquals(a.fileKey, ExportParser.parse(sample.replace("1765000000000", "1765000000001")).fileKey)
    }

    @Test
    fun otherFilesAreRefused() {
        assertThrows { ExportParser.parse("not json") }
        assertThrows { ExportParser.parse("""{ "name": "package.json" }""") }
        assertThrows { ExportParser.parse("[1, 2]") }
    }

    @Test
    fun anEmptyExportIsEmpty() {
        assertTrue(ExportParser.parse("""{ "format": "melodix-export", "liked": [] }""").isEmpty)
    }

    private fun obj(json: String) = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject

    @Test
    fun aSongWithNoLinkIsLookedUpLater() {
        // Chart and mix songs had no link in the old app, and "it-12345678" only looks like a YouTube id.
        val chart = ExportParser.toTrack(obj("""{ "id": "it-12345678", "title": "Sanda", "artist": "Yohani", "platform": "ytmusic", "url": "" }"""))!!
        assertTrue(ExportParser.isPending(chart))
        assertEquals("Sanda", chart.title)
        assertNull(ExportParser.toTrack(obj("""{ "title": "Mine", "platform": "local", "path": "/sdcard/a.mp3" }""")))
    }

    @Test
    fun songsWithoutALinkAreFoundOrLeftOut() = kotlinx.coroutines.runBlocking {
        val text = """{ "format": "melodix-export", "exportedAt": 1,
            "liked": [ { "id": "cand_ab12cd34", "title": "Sanda", "artist": "Yohani", "duration": 230 },
                       { "id": "cand_zz", "title": "Lost song", "artist": "Nobody" },
                       { "id": "dQw4w9WgXcQ", "title": "One", "artist": "A" } ],
            "playlists": [ { "name": "Mix", "tracks": [ { "id": "ym_1", "title": "Sanda", "artist": "Yohani" } ] } ] }"""
        val parsed = ExportParser.parse(text)
        assertEquals(2, parsed.pending) // Sanda (twice in the file, looked up once) and Lost song
        val sanda = io.github.inoshmatheesha.melodix.core.model.Track(id = "yt:sanda123456", title = "Sanda", artists = listOf("Yohani"), durationMs = 230_000)
        var lookups = 0
        val resolved = ExportParser.resolvePending(parsed, { wanted -> lookups++; if (wanted.title == "Sanda") sanda else null })
        assertEquals(2, lookups)
        assertEquals(listOf("yt:sanda123456", "yt:dQw4w9WgXcQ"), resolved.liked.map { it.track.id })
        assertEquals(listOf("yt:sanda123456"), resolved.playlists.single().tracks.map { it.id })
        assertEquals(1, resolved.skipped) // Lost song
        assertEquals(0, resolved.unreached)
        assertEquals(0, resolved.pending)
    }

    /** A lookup that fails (no internet) is not "no original": it is counted as unreached. */
    @Test
    fun failedLookupsAreCountedApart() = kotlinx.coroutines.runBlocking {
        val text = """{ "format": "melodix-export", "exportedAt": 1,
            "liked": [ { "id": "cand_a", "title": "Sanda", "artist": "Yohani" },
                       { "id": "cand_b", "title": "Lost song", "artist": "Nobody" } ] }"""
        val parsed = ExportParser.parse(text)
        val resolved = ExportParser.resolvePending(parsed, { wanted ->
            if (wanted.title == "Sanda") throw java.io.IOException("offline") else null
        })
        assertEquals(1, resolved.unreached)
        assertEquals(2, resolved.skipped)
        assertTrue(resolved.liked.isEmpty())
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: NotAnExportException) {
            return
        }
        throw AssertionError("Expected NotAnExportException")
    }

    /** The old app's own store on the phone: every value is a JSON text. */
    @Test
    fun readsTheOldAppsOwnStore() {
        fun text(json: String) = "\"" + json.replace("\"", "\\\"") + "\""
        val liked = """[{ "id": "dQw4w9WgXcQ", "title": "One", "artist": "Artist A", "duration": 213, "addedAt": 1764000000000 },
            { "id": "local_1", "title": "Mine", "platform": "local", "path": "/sdcard/a.mp3" }]"""
        val playlists = """[{ "name": "Road trip", "tracks": [{ "id": "9bZkp7q19f0", "title": "Two", "artist": "Artist B" }] }]"""
        val history = """[{ "id": "9bZkp7q19f0", "title": "Two", "artist": "Artist B", "playedAt": 1764500000000 }]"""
        val stats = """{ "two|artist b": { "title": "Two", "artist": "Artist B", "count": 7, "seconds": 1500, "lastPlayed": 1764500000000 } }"""
        val store = """{ "devsize_favorites": ${text(liked)}, "devsize_playlists": ${text(playlists)},
            "devsize_history": ${text(history)}, "moodex_play_stats": ${text(stats)}, "moodex_theme": "\"dark\"" }"""

        val parsed = ExportParser.parseOldStorage(store, savedAt = 1765000000000)

        assertEquals(listOf("yt:dQw4w9WgXcQ"), parsed.liked.map { it.track.id })
        assertEquals(1, parsed.skipped) // the phone's own file
        assertEquals("Road trip", parsed.playlists.single().name)
        assertEquals(1764500000000, parsed.history.single().playedAt)
        val stat = parsed.stats.single()
        assertEquals(7, stat.plays)
        assertEquals(1_500_000L, stat.listenedMs)
    }

    @Test
    fun anOldStoreWithoutMusicIsEmpty() {
        val parsed = ExportParser.parseOldStorage("""{ "moodex_theme": "\"dark\"", "devsize_favorites": "not json" }""", 1)
        assertTrue(parsed.isEmpty)
    }
}
