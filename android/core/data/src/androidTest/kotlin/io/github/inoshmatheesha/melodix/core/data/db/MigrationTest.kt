package io.github.inoshmatheesha.melodix.core.data.db

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An M4 database (version 1, with a listen in it) opened by this version: the
 * listen must still be there and the new library tables must work. Room checks
 * the upgraded tables match what it expects, so a wrong migration fails here.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migration-test.db"

    @Before
    @After
    fun clean() {
        context.deleteDatabase(name)
    }

    @Test
    fun upgradesKeepTheHistory() = runBlocking {
        // The version 1 tables, exactly as Room made them in M4.
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use { old ->
            old.execSQL(
                "CREATE TABLE IF NOT EXISTS `plays` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` TEXT NOT NULL, " +
                    "`title` TEXT NOT NULL, `artists` TEXT NOT NULL, `album` TEXT, `durationMs` INTEGER NOT NULL, " +
                    "`artworkUrl` TEXT, `playedAt` INTEGER NOT NULL, `listenedMs` INTEGER NOT NULL)",
            )
            old.execSQL("CREATE INDEX IF NOT EXISTS `index_plays_trackId` ON `plays` (`trackId`)")
            old.execSQL("CREATE INDEX IF NOT EXISTS `index_plays_playedAt` ON `plays` (`playedAt`)")
            old.execSQL("CREATE TABLE IF NOT EXISTS `shelves` (`key` TEXT NOT NULL, `json` TEXT NOT NULL, `savedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))")
            old.execSQL(
                "INSERT INTO plays (trackId, title, artists, album, durationMs, artworkUrl, playedAt, listenedMs) " +
                    "VALUES ('yt:a', 'Old song', 'Old artist', NULL, 180000, NULL, 43200000, 60000)",
            )
            old.version = 1
        }

        val db = Room.databaseBuilder(context, MelodixDatabase::class.java, name)
            .addMigrations(*Migrations.all)
            .build()
        try {
            assertEquals(1, db.plays().count())
            assertEquals("Old song", db.plays().recent(10).first().single().title)
            val id = db.playlists().create(PlaylistEntity(name = "New", createdAt = 1, updatedAt = 1))
            db.playlists().append(id, SongColumns("yt:a", "Old song", "Old artist", null, 180_000, null), now = 2)
            assertEquals(1, db.playlists().rows().first().single().trackCount)
            // 2 → 3: the listen is in Wrapped's daily stats too, on its day.
            val stat = db.dailyStats().totals(Int.MIN_VALUE, Int.MAX_VALUE).first().single()
            assertEquals("yt:a", stat.song.trackId)
            assertEquals(1, stat.plays)
            assertEquals(60_000L, stat.listenedMs)
            // Played at noon on 1970-01-01 (UTC): that date in any time zone.
            assertEquals(0, stat.lastDay)
            // 3 → 4: the old listen is this phone's own, playlists have no shared id yet, no other devices.
            assertEquals("", db.sync().ownPlays(10).single().device)
            assertEquals(null, db.sync().playlists().single().uid)
            assertTrue(db.dailyStats().otherTotals(Int.MIN_VALUE, Int.MAX_VALUE).first().isEmpty())
        } finally {
            db.close()
        }
    }
}
