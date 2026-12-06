package io.github.inoshmatheesha.melodix.core.data.importer

import androidx.room.withTransaction
import io.github.inoshmatheesha.melodix.core.data.db.ARTIST_SEPARATOR
import io.github.inoshmatheesha.melodix.core.data.db.LikedEntity
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.db.PlayEntity
import io.github.inoshmatheesha.melodix.core.data.db.PlaylistEntity
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.data.library.LibraryRules
import io.github.inoshmatheesha.melodix.core.data.library.Playlists
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** What an import added. */
data class ImportResult(
    val liked: Int,
    val playlistsNew: Int,
    val playlistsTopped: Int,
    val playlistSongs: Int,
    val history: Int,
    val statSongs: Int,
    val skipped: Int,
    /** The file was imported before: its plays and stats were not added again. */
    val repeated: Boolean,
)

/**
 * Brings liked songs, playlists, history and Wrapped stats over from the old Melodix.
 * Safe to run twice: songs already liked or in a playlist stay as they are, history
 * entries already there are skipped, and a file's stats are only ever added once.
 */
@Singleton
class OldMelodixImport internal constructor(
    private val db: MelodixDatabase,
    private val settings: SettingsRepository,
    private val zone: () -> ZoneId,
) {
    @Inject
    constructor(db: MelodixDatabase, settings: SettingsRepository) : this(db, settings, ZoneId::systemDefault)

    /** True if [parsed] was imported before (only its liked songs and playlists would be topped up). */
    fun wasImported(parsed: ParsedExport): Boolean = settings.wasImported(parsed.fileKey)

    suspend fun import(parsed: ParsedExport): ImportResult = withContext(Dispatchers.IO) {
        val firstTime = !settings.wasImported(parsed.fileKey)
        var liked = 0
        var playlistsNew = 0
        var playlistsTopped = 0
        var playlistSongs = 0
        var history = 0
        // Read before the transaction: a Flow query inside one would wait for it to end.
        val existing = db.playlists().rows().first().associateBy { it.name.trim().lowercase() }
        db.withTransaction {
            // Liked songs: oldest first, so the newest ends up on top.
            val likedDao = db.liked()
            parsed.liked.withIndex().reversed().forEach { (index, like) ->
                val at = like.likedAt ?: (FALLBACK_TIME - index)
                if (likedDao.addIfMissing(LikedEntity(SongColumns.of(like.track), at)) != -1L) liked++
            }

            // Playlists: one with the same name gets the missing songs; others are made.
            val playlistDao = db.playlists()
            val now = System.currentTimeMillis()
            parsed.playlists.forEach { playlist ->
                if (playlist.tracks.isEmpty() && playlist.name.lowercase() in existing) return@forEach
                val id = existing[playlist.name.trim().lowercase()]?.id?.also { playlistsTopped++ }
                    ?: playlistDao.create(
                        PlaylistEntity(name = LibraryRules.cleanName(playlist.name) ?: Playlists.DEFAULT_NAME, createdAt = now, updatedAt = now),
                    ).also { playlistsNew++ }
                playlist.tracks.forEach { track -> if (playlistDao.append(id, SongColumns.of(track), now)) playlistSongs++ }
            }

            // History: every listen that is not there yet.
            val plays = db.plays()
            parsed.history.forEach { play ->
                if (!plays.has(play.track.id, play.playedAt)) {
                    plays.insert(
                        PlayEntity(
                            trackId = play.track.id,
                            title = play.track.title,
                            artists = play.track.artists.joinToString(ARTIST_SEPARATOR),
                            album = play.track.album,
                            durationMs = play.track.durationMs,
                            artworkUrl = play.track.artworkUrl,
                            playedAt = play.playedAt,
                            // The old history did not keep how long each listen was.
                            listenedMs = 0,
                        ),
                    )
                    history++
                }
            }

            // Wrapped: the old app kept one total per song, so it goes on the day the
            // song was last heard. Only once per file.
            if (firstTime) {
                val stats = db.dailyStats()
                parsed.stats.forEach { stat ->
                    val day = WrappedStats.dayOf(stat.lastPlayed, zone())
                    stats.add(day, SongColumns.of(stat.track), stat.plays, stat.listenedMs)
                }
            }
        }
        if (firstTime) settings.markImported(parsed.fileKey)
        ImportResult(
            liked = liked,
            playlistsNew = playlistsNew,
            playlistsTopped = playlistsTopped,
            playlistSongs = playlistSongs,
            history = history,
            statSongs = if (firstTime) parsed.stats.size else 0,
            skipped = parsed.skipped,
            repeated = !firstTime,
        )
    }

    private companion object {
        /** "Liked at" for songs the old app had no date for: long ago, in list order. */
        const val FALLBACK_TIME = 1_600_000_000_000L
    }
}
