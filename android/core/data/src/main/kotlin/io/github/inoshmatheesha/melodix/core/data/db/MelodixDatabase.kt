package io.github.inoshmatheesha.melodix.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * The app's database.
 * - Version 1: the play history and the Home cache.
 * - Version 2 (M5): the library: liked songs, playlists, downloads and saved albums.
 * - Version 3 (M6): saved lyrics, and the daily listening stats Wrapped is built from.
 * - Version 4 (3.5): sync. Playlists have a shared id, listens know which device they come
 *   from, and the listening of your other devices has its own table.
 */
@Database(
    entities = [
        PlayEntity::class,
        ShelfEntity::class,
        LikedEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        DownloadEntity::class,
        AlbumEntity::class,
        LyricsEntity::class,
        DailyStatEntity::class,
        OtherStatEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class MelodixDatabase : RoomDatabase() {
    abstract fun plays(): PlayDao
    abstract fun shelves(): ShelfDao
    abstract fun liked(): LikedDao
    abstract fun playlists(): PlaylistDao
    abstract fun downloads(): DownloadDao
    abstract fun albums(): AlbumDao
    abstract fun lyrics(): LyricsDao
    abstract fun dailyStats(): DailyStatsDao
    abstract fun sync(): SyncDao
}

/** One listen. Artists are joined with [ARTIST_SEPARATOR]. */
@Entity(tableName = "plays", indices = [Index("trackId"), Index("playedAt")])
data class PlayEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationMs: Long,
    val artworkUrl: String?,
    /** When the listen started, wall clock ms. */
    val playedAt: Long,
    /** How long was actually listened, ms. */
    val listenedMs: Long,
    /** The other device it was heard on (synced from there); empty for this phone. */
    @ColumnInfo(defaultValue = "") val device: String = "",
)

/** A song with how often and how lately it was played. */
data class TrackPlays(
    val trackId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationMs: Long,
    val artworkUrl: String?,
    val plays: Int,
    val lastPlayed: Long,
)

/** A saved Home row: its content as JSON and when it was fetched. */
@Entity(tableName = "shelves")
data class ShelfEntity(
    @PrimaryKey val key: String,
    val json: String,
    val savedAt: Long,
)

/**
 * A song's details, stored with every library entry so the library works offline
 * and never has to ask a music source what a saved song was.
 */
data class SongColumns(
    val trackId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationMs: Long,
    val artworkUrl: String?,
) {
    fun toTrack(): Track = Track(
        id = trackId,
        title = title,
        artists = artists.split(ARTIST_SEPARATOR).filter { it.isNotBlank() },
        album = album,
        durationMs = durationMs,
        artworkUrl = artworkUrl,
    )

    companion object {
        fun of(track: Track) = SongColumns(
            trackId = track.id,
            title = track.title,
            artists = track.artists.joinToString(ARTIST_SEPARATOR),
            album = track.album,
            durationMs = track.durationMs,
            artworkUrl = track.artworkUrl,
        )
    }
}

/** A liked song. */
@Entity(tableName = "liked", primaryKeys = ["trackId"], indices = [Index("likedAt")])
data class LikedEntity(
    @Embedded val song: SongColumns,
    val likedAt: Long,
)

/** A playlist (its songs are in [PlaylistTrackEntity]). */
@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** Its id shared by all your devices, once synced. */
    val uid: String? = null,
)

/** A song in a playlist. A song is in a playlist at most once; [position] orders them. */
@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index("playlistId", "position")],
)
data class PlaylistTrackEntity(
    val playlistId: Long,
    @Embedded val song: SongColumns,
    val position: Int,
    val addedAt: Long,
)

/** A playlist with how many songs it has. */
data class PlaylistRow(
    val id: Long,
    val name: String,
    val updatedAt: Long,
    val trackCount: Int,
)

/** One cover of a playlist's song, for the playlist collage. */
data class PlaylistCover(val playlistId: Long, val artworkUrl: String)

/**
 * A downloaded (or downloading) song. [state] is a DownloadState name.
 * [coverPath] is the cover saved next to the audio, for offline use.
 */
@Entity(tableName = "downloads", primaryKeys = ["trackId"], indices = [Index("savedAt")])
data class DownloadEntity(
    @Embedded val song: SongColumns,
    val state: String,
    val progress: Float,
    val filePath: String?,
    val coverPath: String?,
    val sizeBytes: Long,
    val savedAt: Long,
)

/** An album you played, kept on the Albums page. */
@Entity(tableName = "saved_albums", indices = [Index("savedAt")])
data class AlbumEntity(
    @PrimaryKey val id: String,
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val trackCount: Int?,
    val savedAt: Long,
)

@Dao
interface PlayDao {
    @Insert
    suspend fun insert(play: PlayEntity)

    /** The latest listens, newest first. */
    @Query("SELECT * FROM plays ORDER BY playedAt DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<PlayEntity>>

    /** Songs by how often they were played (then how lately). */
    @Query(
        """
        SELECT trackId, title, artists, album, durationMs, artworkUrl,
               COUNT(*) AS plays, MAX(playedAt) AS lastPlayed
        FROM plays GROUP BY trackId
        ORDER BY plays DESC, lastPlayed DESC LIMIT :limit
        """,
    )
    fun mostPlayed(limit: Int): Flow<List<TrackPlays>>

    @Query("SELECT COUNT(*) FROM plays")
    suspend fun count(): Int

    /** True if [trackId] was already written down as played at [playedAt] (imports skip it). */
    @Query("SELECT EXISTS(SELECT 1 FROM plays WHERE trackId = :trackId AND playedAt = :playedAt)")
    suspend fun has(trackId: String, playedAt: Long): Boolean

    /** Forgets every listen (History's "Clear"). */
    @Query("DELETE FROM plays")
    suspend fun clear()
}

@Dao
interface ShelfDao {
    @Query("SELECT * FROM shelves")
    fun all(): Flow<List<ShelfEntity>>

    @Query("SELECT * FROM shelves WHERE `key` = :key")
    suspend fun get(key: String): ShelfEntity?

    @Upsert
    suspend fun save(shelf: ShelfEntity)

    /** Drops rows nobody asks for any more (an old artist photo, yesterday's mixes...). */
    @Query("DELETE FROM shelves WHERE savedAt < :before")
    suspend fun deleteOlderThan(before: Long)
}

@Dao
interface LikedDao {
    /** Liked songs, the latest first. */
    @Query("SELECT * FROM liked ORDER BY likedAt DESC")
    fun all(): Flow<List<LikedEntity>>

    @Query("SELECT trackId FROM liked")
    fun ids(): Flow<List<String>>

    @Upsert
    suspend fun add(song: LikedEntity)

    /** Likes a song unless it is liked already (keeps when it was first liked). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addIfMissing(song: LikedEntity): Long

    @Query("DELETE FROM liked WHERE trackId = :trackId")
    suspend fun remove(trackId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM liked WHERE trackId = :trackId)")
    suspend fun contains(trackId: String): Boolean
}

@Dao
interface PlaylistDao {
    /** Playlists with their song counts, the latest changed first. */
    @Query(
        """
        SELECT p.id, p.name, p.updatedAt,
               (SELECT COUNT(*) FROM playlist_tracks t WHERE t.playlistId = p.id) AS trackCount
        FROM playlists p ORDER BY p.updatedAt DESC
        """,
    )
    fun rows(): Flow<List<PlaylistRow>>

    /** Every playlist song's cover, in playlist order (the repository keeps four per playlist). */
    @Query("SELECT playlistId, artworkUrl FROM playlist_tracks WHERE artworkUrl IS NOT NULL ORDER BY playlistId, position")
    fun covers(): Flow<List<PlaylistCover>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun playlist(id: Long): Flow<PlaylistEntity?>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :id ORDER BY position")
    fun tracks(id: Long): Flow<List<PlaylistTrackEntity>>

    @Insert
    suspend fun create(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: Long, name: String, now: Long)

    @Query("UPDATE playlists SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: Long, now: Long)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylistOnly(id: Long)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id")
    suspend fun deleteTracksOf(id: Long)

    /** Deletes the playlist and its songs. */
    @Transaction
    suspend fun delete(id: Long) {
        deleteTracksOf(id)
        deletePlaylistOnly(id)
    }

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :id")
    suspend fun lastPosition(id: Long): Int

    /** Adds a song; returns -1 when it is already in the playlist. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrack(track: PlaylistTrackEntity): Long

    /** Adds [song] at the end of playlist [id]. False when it was already there. */
    @Transaction
    suspend fun append(id: Long, song: SongColumns, now: Long): Boolean {
        val added = insertTrack(PlaylistTrackEntity(id, song, lastPosition(id) + 1, now)) != -1L
        if (added) touch(id, now)
        return added
    }

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id AND trackId = :trackId")
    suspend fun removeTrack(id: Long, trackId: String)

    @Query("UPDATE playlist_tracks SET position = :position WHERE playlistId = :id AND trackId = :trackId")
    suspend fun setPosition(id: Long, trackId: String, position: Int)

    /** Puts playlist [id]'s songs in the order of [trackIds]. */
    @Transaction
    suspend fun reorder(id: Long, trackIds: List<String>, now: Long) {
        trackIds.forEachIndexed { index, trackId -> setPosition(id, trackId, index) }
        touch(id, now)
    }

    /** The playlists [trackId] is in. */
    @Query("SELECT playlistId FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun playlistsWith(trackId: String): List<Long>
}

@Dao
interface DownloadDao {
    /** Downloads, the latest first. */
    @Query("SELECT * FROM downloads ORDER BY savedAt DESC")
    fun all(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE trackId = :trackId")
    suspend fun get(trackId: String): DownloadEntity?

    /**
     * The finished file of [trackId], or null. Not a suspend function on purpose:
     * the player calls it from its own loading thread.
     */
    @Query("SELECT filePath FROM downloads WHERE trackId = :trackId AND state = 'Done'")
    fun doneFile(trackId: String): String?

    @Upsert
    suspend fun save(download: DownloadEntity)

    @Query("UPDATE downloads SET state = :state, progress = :progress WHERE trackId = :trackId")
    suspend fun setProgress(trackId: String, state: String, progress: Float)

    @Query(
        """
        UPDATE downloads SET state = 'Done', progress = 1, filePath = :filePath,
               coverPath = :coverPath, sizeBytes = :sizeBytes
        WHERE trackId = :trackId
        """,
    )
    suspend fun finish(trackId: String, filePath: String, coverPath: String?, sizeBytes: Long)

    @Query("DELETE FROM downloads WHERE trackId = :trackId")
    suspend fun remove(trackId: String)
}

@Dao
interface AlbumDao {
    @Query("SELECT * FROM saved_albums ORDER BY savedAt DESC")
    fun all(): Flow<List<AlbumEntity>>

    @Upsert
    suspend fun save(album: AlbumEntity)

    @Query("DELETE FROM saved_albums WHERE id = :id")
    suspend fun remove(id: String)
}

/**
 * A song's lyrics as LRCLIB gave them: [synced] (LRC text) and/or [plain]. Both null and
 * not [instrumental] means "none found" (asked again after a while).
 */
@Entity(tableName = "lyrics")
data class LyricsEntity(
    @PrimaryKey val trackId: String,
    val synced: String?,
    val plain: String?,
    val instrumental: Boolean,
    val savedAt: Long,
)

@Dao
interface LyricsDao {
    @Query("SELECT * FROM lyrics WHERE trackId = :trackId")
    suspend fun get(trackId: String): LyricsEntity?

    @Upsert
    suspend fun save(lyrics: LyricsEntity)

    /** Settings' "Clear cache": forget saved lyrics, but keep those of downloaded songs (for offline). */
    @Query("DELETE FROM lyrics WHERE trackId NOT IN (SELECT trackId FROM downloads)")
    suspend fun clearAllButDownloaded()
}

/**
 * One song on one day: how many times it was played and how long it was heard.
 * [day] is the local date as days since 1970-01-01. Wrapped adds these up.
 */
@Entity(tableName = "daily_stats", primaryKeys = ["day", "trackId"])
data class DailyStatEntity(
    val day: Int,
    @Embedded val song: SongColumns,
    val plays: Int,
    val listenedMs: Long,
)

/** A song's totals over some days (with its details from the latest of them). */
data class TrackTotal(
    @Embedded val song: SongColumns,
    val plays: Int,
    val listenedMs: Long,
    /** The latest day the song was heard. */
    val lastDay: Int,
)

@Dao
interface DailyStatsDao {
    @Query(
        "UPDATE daily_stats SET plays = plays + :plays, listenedMs = listenedMs + :listenedMs " +
            "WHERE day = :day AND trackId = :trackId",
    )
    suspend fun bump(day: Int, trackId: String, plays: Int, listenedMs: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(stat: DailyStatEntity): Long

    /** Adds [plays] and [listenedMs] to [song] on [day]. */
    @Transaction
    suspend fun add(day: Int, song: SongColumns, plays: Int, listenedMs: Long) {
        if (bump(day, song.trackId, plays, listenedMs) == 0) insert(DailyStatEntity(day, song, plays, listenedMs))
    }

    /**
     * Every song's totals from day [from] to day [to]. (With MAX(day), SQLite takes the
     * other columns from that latest row, so a song shows its newest cover.)
     */
    @Query(
        """
        SELECT trackId, title, artists, album, durationMs, artworkUrl,
               SUM(plays) AS plays, SUM(listenedMs) AS listenedMs, MAX(day) AS lastDay
        FROM daily_stats WHERE day BETWEEN :from AND :to GROUP BY trackId
        """,
    )
    fun totals(from: Int, to: Int): Flow<List<TrackTotal>>

    /** The same for your other devices, added up. */
    @Query(
        """
        SELECT trackId, title, artists, album, durationMs, artworkUrl,
               SUM(plays) AS plays, SUM(listenedMs) AS listenedMs, MAX(day) AS lastDay
        FROM other_stats WHERE day BETWEEN :from AND :to GROUP BY trackId
        """,
    )
    fun otherTotals(from: Int, to: Int): Flow<List<TrackTotal>>

    /** Time heard per device ("" is this phone). */
    @Query(
        """
        SELECT '' AS device, COALESCE(SUM(listenedMs), 0) AS listenedMs FROM daily_stats WHERE day BETWEEN :from AND :to
        UNION ALL
        SELECT device, SUM(listenedMs) AS listenedMs FROM other_stats WHERE day BETWEEN :from AND :to GROUP BY device
        """,
    )
    fun perDevice(from: Int, to: Int): Flow<List<DeviceTime>>

    /** The first day anything was heard, or null. */
    @Query("SELECT MIN(day) FROM (SELECT day FROM daily_stats UNION ALL SELECT day FROM other_stats)")
    fun firstDay(): Flow<Int?>

    @Query("DELETE FROM daily_stats")
    suspend fun clearOwn()

    @Query("DELETE FROM other_stats")
    suspend fun clearOthers()

    @Transaction
    suspend fun clear() {
        clearOwn()
        clearOthers()
    }
}

/** One song on one day on another of your devices (see [DailyStatEntity]). */
@Entity(tableName = "other_stats", primaryKeys = ["device", "day", "trackId"], indices = [Index("day")])
data class OtherStatEntity(
    val device: String,
    val day: Int,
    @Embedded val song: SongColumns,
    val plays: Int,
    val listenedMs: Long,
)

/** Time heard on one device. */
data class DeviceTime(val device: String, val listenedMs: Long)

/** What syncing reads and changes, all in one transaction (see SyncEngine). */
@Dao
interface SyncDao {
    @Query("SELECT * FROM liked ORDER BY likedAt DESC")
    suspend fun liked(): List<LikedEntity>

    @Upsert
    suspend fun like(songs: List<LikedEntity>)

    @Query("DELETE FROM liked WHERE trackId IN (:trackIds)")
    suspend fun unlike(trackIds: List<String>)

    @Query("SELECT * FROM playlists")
    suspend fun playlists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position")
    suspend fun playlistTracks(): List<PlaylistTrackEntity>

    @Insert
    suspend fun create(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET uid = :uid WHERE id = :id")
    suspend fun setUid(id: Long, uid: String)

    @Query("UPDATE playlists SET name = :name, updatedAt = :at WHERE id = :id")
    suspend fun update(id: Long, name: String, at: Long)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id")
    suspend fun clearPlaylist(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun fill(tracks: List<PlaylistTrackEntity>)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("SELECT * FROM plays WHERE device = '' ORDER BY playedAt DESC LIMIT :limit")
    suspend fun ownPlays(limit: Int): List<PlayEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM plays WHERE trackId = :trackId AND playedAt = :playedAt)")
    suspend fun hasPlay(trackId: String, playedAt: Long): Boolean

    @Insert
    suspend fun addPlays(plays: List<PlayEntity>)

    @Query("DELETE FROM plays WHERE playedAt <= :until")
    suspend fun clearPlays(until: Long)

    @Query("SELECT * FROM daily_stats")
    suspend fun ownStats(): List<DailyStatEntity>

    @Query("DELETE FROM daily_stats WHERE day <= :until")
    suspend fun clearOwnStats(until: Int)

    @Query("DELETE FROM daily_stats WHERE trackId = :trackId AND day BETWEEN :from AND :to")
    suspend fun dropOwnStat(trackId: String, from: Int, to: Int)

    @Query("DELETE FROM other_stats WHERE day <= :until")
    suspend fun clearOtherStats(until: Int)

    @Query("DELETE FROM other_stats WHERE device = :device")
    suspend fun clearOther(device: String)

    @Query("DELETE FROM other_stats WHERE device NOT IN (:devices)")
    suspend fun keepOthers(devices: List<String>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addOther(stats: List<OtherStatEntity>)
}

const val ARTIST_SEPARATOR = "\u001F"
