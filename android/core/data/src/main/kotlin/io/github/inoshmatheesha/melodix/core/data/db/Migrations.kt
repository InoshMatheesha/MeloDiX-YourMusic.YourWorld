package io.github.inoshmatheesha.melodix.core.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Database upgrades. Each one keeps everything that is already stored (the play
 * history above all) and only adds what is new.
 */
object Migrations {

    /** 1 → 2 (M5): adds the library tables. The SQL is the same Room writes for a new database. */
    val From1To2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `liked` (`likedAt` INTEGER NOT NULL, `trackId` TEXT NOT NULL, " +
                    "`title` TEXT NOT NULL, `artists` TEXT NOT NULL, `album` TEXT, `durationMs` INTEGER NOT NULL, " +
                    "`artworkUrl` TEXT, PRIMARY KEY(`trackId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_liked_likedAt` ON `liked` (`likedAt`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `playlist_tracks` (`playlistId` INTEGER NOT NULL, `position` INTEGER NOT NULL, " +
                    "`addedAt` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artists` TEXT NOT NULL, " +
                    "`album` TEXT, `durationMs` INTEGER NOT NULL, `artworkUrl` TEXT, PRIMARY KEY(`playlistId`, `trackId`))",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playlist_tracks_playlistId_position` " +
                    "ON `playlist_tracks` (`playlistId`, `position`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `downloads` (`state` TEXT NOT NULL, `progress` REAL NOT NULL, `filePath` TEXT, " +
                    "`coverPath` TEXT, `sizeBytes` INTEGER NOT NULL, `savedAt` INTEGER NOT NULL, `trackId` TEXT NOT NULL, " +
                    "`title` TEXT NOT NULL, `artists` TEXT NOT NULL, `album` TEXT, `durationMs` INTEGER NOT NULL, " +
                    "`artworkUrl` TEXT, PRIMARY KEY(`trackId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_savedAt` ON `downloads` (`savedAt`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `saved_albums` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT, " +
                    "`artworkUrl` TEXT, `trackCount` INTEGER, `savedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_albums_savedAt` ON `saved_albums` (`savedAt`)")
        }
    }

    /**
     * 2 → 3 (M6): adds saved lyrics and the daily stats, and fills the stats from the
     * play history so far (one play per listen, on the local day it started).
     */
    val From2To3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `lyrics` (`trackId` TEXT NOT NULL, `synced` TEXT, `plain` TEXT, " +
                    "`instrumental` INTEGER NOT NULL, `savedAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `daily_stats` (`day` INTEGER NOT NULL, `plays` INTEGER NOT NULL, " +
                    "`listenedMs` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artists` TEXT NOT NULL, " +
                    "`album` TEXT, `durationMs` INTEGER NOT NULL, `artworkUrl` TEXT, PRIMARY KEY(`day`, `trackId`))",
            )
            // julianday of 1970-01-01 is 2440587.5, so this is the local date as days since then.
            db.execSQL(
                """
                INSERT OR IGNORE INTO daily_stats (day, plays, listenedMs, trackId, title, artists, album, durationMs, artworkUrl)
                SELECT CAST(julianday(date(playedAt / 1000, 'unixepoch', 'localtime')) - 2440587.5 AS INTEGER) AS d,
                       COUNT(*), SUM(listenedMs), trackId, title, artists, album, durationMs, artworkUrl
                FROM plays GROUP BY d, trackId
                """.trimIndent(),
            )
        }
    }

    /** 3 → 4 (3.5): what syncing between devices needs. Nothing stored changes. */
    val From3To4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `playlists` ADD COLUMN `uid` TEXT")
            db.execSQL("ALTER TABLE `plays` ADD COLUMN `device` TEXT NOT NULL DEFAULT ''")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `other_stats` (`device` TEXT NOT NULL, `day` INTEGER NOT NULL, `plays` INTEGER NOT NULL, " +
                    "`listenedMs` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artists` TEXT NOT NULL, " +
                    "`album` TEXT, `durationMs` INTEGER NOT NULL, `artworkUrl` TEXT, PRIMARY KEY(`device`, `day`, `trackId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_other_stats_day` ON `other_stats` (`day`)")
        }
    }

    val all = arrayOf(From1To2, From2To3, From3To4)
}
