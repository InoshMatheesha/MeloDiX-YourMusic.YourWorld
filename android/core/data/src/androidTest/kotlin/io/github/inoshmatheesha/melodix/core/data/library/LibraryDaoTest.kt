package io.github.inoshmatheesha.melodix.core.data.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.inoshmatheesha.melodix.core.data.db.AlbumEntity
import io.github.inoshmatheesha.melodix.core.data.db.DownloadEntity
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Likes, playlists, downloads and albums on a real (in-memory) Room database. */
@RunWith(AndroidJUnit4::class)
class LibraryDaoTest {

    private lateinit var db: MelodixDatabase
    private var clock = 1_000L
    private lateinit var playlists: Playlists

    @Before
    fun open() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, MelodixDatabase::class.java).build()
        playlists = Playlists(db.playlists()) { clock++ }
    }

    @After
    fun close() = db.close()

    private fun song(id: String, art: String? = "art$id") =
        Track(id = "yt:$id", title = "Song $id", artists = listOf("A", "B"), album = "Album", durationMs = 200_000, artworkUrl = art)

    @Test
    fun likesKeepTheSongAndTheLatestComesFirst() = runBlocking {
        // Its own scope: LikedSongs keeps a shared flow running in it until cancelled.
        val scope = CoroutineScope(SupervisorJob())
        val liked = LikedSongs(db.liked(), scope, now = { clock++ })
        liked.setLiked(song("a"), true)
        liked.setLiked(song("b"), true)
        val songs = liked.songs.first()
        assertEquals(listOf("yt:b", "yt:a"), songs.map { it.id })
        assertEquals(listOf("A", "B"), songs[1].artists)
        liked.setLiked(song("b"), false)
        assertEquals(listOf("yt:a"), liked.songs.first().map { it.id })
        assertTrue(db.liked().contains("yt:a"))
        assertFalse(db.liked().contains("yt:b"))
        scope.cancel()
    }

    @Test
    fun playlistsAddInOrderAndSkipRepeats() = runBlocking {
        val id = playlists.create("  Road   trip ", first = song("a"))
        assertTrue(playlists.add(id, song("b")))
        assertFalse(playlists.add(id, song("a")))
        val list = playlists.all.first().single()
        assertEquals("Road trip", list.name)
        assertEquals(2, list.trackCount)
        assertEquals(listOf("arta", "artb"), list.covers)
        assertEquals(listOf("yt:a", "yt:b"), playlists.tracks(id).first().map { it.id })
        assertEquals(setOf(id), playlists.containing("yt:a"))
    }

    @Test
    fun aBlankNameBecomesTheDefault() = runBlocking {
        val id = playlists.create("   ")
        assertEquals(Playlists.DEFAULT_NAME, playlists.playlist(id).first()?.name)
        playlists.rename(id, "Gym")
        playlists.rename(id, "  ")
        assertEquals("Gym", playlists.playlist(id).first()?.name)
    }

    @Test
    fun reorderAndRemoveKeepTheOrder() = runBlocking {
        val id = playlists.create("Mix")
        listOf("a", "b", "c", "d").forEach { playlists.add(id, song(it)) }
        playlists.reorder(id, listOf("yt:c", "yt:a", "yt:d", "yt:b"))
        assertEquals(listOf("yt:c", "yt:a", "yt:d", "yt:b"), playlists.tracks(id).first().map { it.id })
        playlists.remove(id, "yt:a")
        assertEquals(listOf("yt:c", "yt:d", "yt:b"), playlists.tracks(id).first().map { it.id })
        // A song added later goes after the last one.
        playlists.add(id, song("e"))
        assertEquals("yt:e", playlists.tracks(id).first().last().id)
    }

    @Test
    fun theLatestChangedPlaylistComesFirstAndDeleteTakesItsSongs() = runBlocking {
        val first = playlists.create("One")
        val second = playlists.create("Two")
        playlists.add(first, song("a"))
        assertEquals(listOf(first, second), playlists.all.first().map { it.id })
        playlists.delete(first)
        assertEquals(listOf(second), playlists.all.first().map { it.id })
        assertTrue(playlists.tracks(first).first().isEmpty())
        assertNull(playlists.playlist(first).first())
    }

    @Test
    fun onlyAFinishedDownloadPlaysOffline() = runBlocking {
        val dao = db.downloads()
        dao.save(DownloadEntity(SongColumns.of(song("a")), "Running", 0.4f, null, null, 0, savedAt = 1))
        assertNull(dao.doneFile("yt:a"))
        dao.finish("yt:a", "/music/yt_a.m4a", "/music/covers/yt_a.jpg", 4_000_000)
        assertEquals("/music/yt_a.m4a", dao.doneFile("yt:a"))
        val row = dao.all().first().single()
        assertEquals("Done", row.state)
        assertEquals(1f, row.progress)
        dao.remove("yt:a")
        assertTrue(dao.all().first().isEmpty())
    }

    @Test
    fun albumsAreSavedOnceAndTheLatestComesFirst() = runBlocking {
        val dao = db.albums()
        dao.save(AlbumEntity("al:1", "First", "Artist", null, 10, savedAt = 1))
        dao.save(AlbumEntity("al:2", "Second", null, null, null, savedAt = 2))
        dao.save(AlbumEntity("al:1", "First", "Artist", null, 10, savedAt = 3))
        assertEquals(listOf("al:1", "al:2"), dao.all().first().map { it.id })
    }
}
