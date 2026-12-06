package io.github.inoshmatheesha.melodix.core.data.importer

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Export your music" must give a file that "Import from a file" reads back the same. */
class ExportWriterTest {

    private val one = Track(id = "yt:dQw4w9WgXcQ", title = "One", artists = listOf("Artist A", "Artist B"), album = "First", durationMs = 213_000, artworkUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
    private val two = Track(id = "sc:someone/two", title = "Two", artists = listOf("Someone"), durationMs = 180_000)
    private val mine = Track(id = "local:42", title = "My recording", artists = listOf("Me"), durationMs = 60_000)

    @Test
    fun whatIsExportedImportsBack() {
        val text = ExportWriter.write(
            liked = listOf(one to 1_000L, mine to 2_000L),
            playlists = listOf("Road trip" to listOf(two, one)),
            history = listOf(two to 5_000L),
            stats = listOf(ExportStat(one, plays = 7, listenedMs = 1_500_000, lastPlayed = 9_000L)),
            now = 10_000L,
        ).toString()

        val back = ExportParser.parse(text)

        assertEquals(listOf(one.id), back.liked.map { it.track.id })
        assertEquals(1_000L, back.liked.single().likedAt)
        assertEquals(1, back.skipped) // the phone's own file stays on this phone
        assertEquals("Road trip", back.playlists.single().name)
        assertEquals(listOf(two.id, one.id), back.playlists.single().tracks.map { it.id })
        assertEquals(two.id to 5_000L, back.history.single().let { it.track.id to it.playedAt })
        val stat = back.stats.single()
        assertEquals(one.id, stat.track.id)
        assertEquals(7, stat.plays)
        assertEquals(1_500_000L, stat.listenedMs)
        assertEquals(9_000L, stat.lastPlayed)
        assertEquals(listOf("Artist A", "Artist B"), back.liked.single().track.artists)
        assertEquals(213_000L, back.liked.single().track.durationMs)
    }
}
