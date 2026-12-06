package io.github.inoshmatheesha.melodix.core.data.importer

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneOffset

/** The import from the old Melodix, and the settings file, on a real (in-memory) database. */
@RunWith(AndroidJUnit4::class)
class OldMelodixImportTest {

    private lateinit var db: MelodixDatabase
    private lateinit var prefs: SharedPreferences
    private var onMobileData = false
    private lateinit var settings: SettingsRepository
    private lateinit var importer: OldMelodixImport

    @Before
    fun open() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, MelodixDatabase::class.java).build()
        prefs = context.getSharedPreferences("import_test_settings", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        settings = SettingsRepository(prefs) { onMobileData }
        importer = OldMelodixImport(db, settings) { ZoneOffset.UTC }
    }

    @After
    fun close() {
        db.close()
        prefs.edit().clear().commit()
    }

    private val file = """
        { "format": "melodix-export", "exportedAt": 1765000000000,
          "liked": [
            { "id": "aaaaaaaaaaa", "title": "Newest like", "artist": "A", "addedAt": 1764000002000 },
            { "id": "bbbbbbbbbbb", "title": "Older like", "artist": "B", "addedAt": 1764000001000 },
            { "id": "local", "title": "Phone file", "platform": "local", "path": "/a.mp3" }
          ],
          "playlists": [
            { "name": "Road trip", "tracks": [ { "id": "aaaaaaaaaaa", "title": "Newest like", "artist": "A" }, { "id": "ccccccccccc", "title": "C", "artist": "C" } ] }
          ],
          "history": [
            { "id": "ccccccccccc", "title": "C", "artist": "C", "playedAt": 1764500000000 },
            { "id": "ccccccccccc", "title": "C", "artist": "C", "playedAt": 1764600000000 }
          ],
          "stats": [ { "title": "C", "artist": "C", "plays": 9, "seconds": 600, "lastPlayed": 1764600000000 } ]
        }
    """.trimIndent()

    @Test
    fun everythingComesOver() = runBlocking {
        val export = ExportParser.parse(file)
        assertFalse(importer.wasImported(export))
        val result = importer.import(export)

        assertEquals(2, result.liked)
        assertEquals(1, result.playlistsNew)
        assertEquals(2, result.playlistSongs)
        assertEquals(2, result.history)
        assertEquals(1, result.statSongs)
        assertEquals(1, result.skipped)
        assertFalse(result.repeated)

        // Liked songs keep their order: the newest on top.
        assertEquals(listOf("yt:aaaaaaaaaaa", "yt:bbbbbbbbbbb"), db.liked().all().first().map { it.song.trackId })
        val road = db.playlists().rows().first().single()
        assertEquals("Road trip", road.name)
        assertEquals(2, road.trackCount)
        assertEquals(2, db.plays().count())
        val stat = db.dailyStats().totals(Int.MIN_VALUE, Int.MAX_VALUE).first().single()
        assertEquals("yt:ccccccccccc", stat.song.trackId)
        assertEquals(9, stat.plays)
        assertEquals(600_000L, stat.listenedMs)
    }

    @Test
    fun importingTheSameFileTwiceAddsNothingTwice() = runBlocking {
        val export = ExportParser.parse(file)
        importer.import(export)
        assertTrue(importer.wasImported(export))

        val again = importer.import(export)
        assertTrue(again.repeated)
        assertEquals(0, again.liked)
        assertEquals(0, again.playlistsNew)
        assertEquals(1, again.playlistsTopped)
        assertEquals(0, again.playlistSongs)
        assertEquals(0, again.history)
        assertEquals(0, again.statSongs)
        assertEquals(1, db.playlists().rows().first().size)
        assertEquals(2, db.plays().count())
        assertEquals(9, db.dailyStats().totals(Int.MIN_VALUE, Int.MAX_VALUE).first().single().plays)
    }

    @Test
    fun aPlaylistWithTheSameNameIsToppedUp() = runBlocking {
        importer.import(ExportParser.parse(file))
        // A newer export: the playlist gained a song.
        val newer = file
            .replace("1765000000000", "1765100000000")
            .replace("""{ "id": "ccccccccccc", "title": "C", "artist": "C" } ]""", """{ "id": "ccccccccccc", "title": "C", "artist": "C" }, { "id": "ddddddddddd", "title": "D", "artist": "D" } ]""")
        val result = importer.import(ExportParser.parse(newer))
        assertEquals(1, result.playlistsTopped)
        assertEquals(1, result.playlistSongs)
        assertEquals(3, db.playlists().rows().first().single().trackCount)
    }

    @Test
    fun settingsAreSavedAndKeptInRange() {
        assertEquals(AppSettings(), settings.settings.value)
        settings.update { it.copy(showLyrics = false, crossfadeSeconds = 99, pulseStrength = 3f, audioQuality = AudioQuality.Normal) }
        val saved = SettingsRepository(prefs) { false }.settings.value
        assertFalse(saved.showLyrics)
        assertEquals(AppSettings.MAX_CROSSFADE_SECONDS, saved.crossfadeSeconds)
        assertEquals(1f, saved.pulseStrength)
        assertEquals(AppSettings.MAX_CROSSFADE_SECONDS * 1000L, settings.crossfadeMs())
        assertEquals(AudioQuality.Normal, settings.streamQuality())
    }

    @Test
    fun dataSaverOnlyBitesOnMobileData() {
        settings.update { it.copy(dataSaver = true) }
        onMobileData = false
        assertEquals(AudioQuality.High, settings.streamQuality())
        onMobileData = true
        assertEquals(AudioQuality.DataSaver, settings.streamQuality())
        assertTrue(settings.savingData())
    }
}
