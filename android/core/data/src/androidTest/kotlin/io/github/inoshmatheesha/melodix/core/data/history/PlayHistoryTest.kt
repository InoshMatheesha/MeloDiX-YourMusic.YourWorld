package io.github.inoshmatheesha.melodix.core.data.history

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.db.ShelfEntity
import io.github.inoshmatheesha.melodix.core.data.sync.SyncStore
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The play history and the Home cache, on a real (in-memory) Room database. */
@RunWith(AndroidJUnit4::class)
class PlayHistoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var db: MelodixDatabase
    private lateinit var history: PlayHistory

    @Before
    fun open() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, MelodixDatabase::class.java).build()
        history = PlayHistory(db.plays(), SyncStore(folder.newFolder()))
    }

    @After
    fun close() = db.close()

    private fun song(id: String, vararg artists: String) =
        Track(id = "yt:$id", title = "Song $id", artists = artists.toList(), album = "Album", durationMs = 200_000, artworkUrl = "art$id")

    /** [PlayHistory.record] saves in the background: wait until the rows are there. */
    private fun waitForPlays(n: Int) = runBlocking {
        withTimeout(5_000) { while (db.plays().count() < n) kotlinx.coroutines.delay(20) }
    }

    @Test
    fun recentIsNewestFirstAndKeepsEveryArtist() = runBlocking {
        history.record(song("a", "One", "Two"), listenedMs = 40_000, playedAtMs = 100)
        history.record(song("b", "Three"), listenedMs = 40_000, playedAtMs = 200)
        waitForPlays(2)
        val recent = history.recent.first()
        assertEquals(listOf("yt:b", "yt:a"), recent.map { it.id })
        assertEquals(listOf("One", "Two"), recent[1].artists)
        assertEquals("arta", recent[1].artworkUrl)
    }

    @Test
    fun mostPlayedCountsListensPerSong() = runBlocking {
        history.record(song("a", "X"), 40_000, playedAtMs = 100)
        history.record(song("b", "Y"), 40_000, playedAtMs = 150)
        history.record(song("a", "X"), 40_000, playedAtMs = 300)
        waitForPlays(3)
        val counts = history.mostPlayed.first()
        assertEquals(listOf("yt:a", "yt:b"), counts.map { it.track.id })
        assertEquals(2, counts[0].plays)
        assertEquals(300, counts[0].lastPlayed)
    }

    @Test
    fun shelvesAreReplacedAndOldOnesDropped() = runBlocking {
        val shelves = db.shelves()
        shelves.save(ShelfEntity("trending", "[1]", savedAt = 10))
        shelves.save(ShelfEntity("trending", "[2]", savedAt = 20))
        shelves.save(ShelfEntity("old", "[]", savedAt = 1))
        assertEquals("[2]", shelves.get("trending")?.json)
        shelves.deleteOlderThan(5)
        assertNull(shelves.get("old"))
        assertEquals(1, shelves.all().first().size)
    }
}
