package io.github.inoshmatheesha.melodix.core.data.history

import io.github.inoshmatheesha.melodix.core.data.db.ARTIST_SEPARATOR
import io.github.inoshmatheesha.melodix.core.data.db.PlayDao
import io.github.inoshmatheesha.melodix.core.data.db.PlayEntity
import io.github.inoshmatheesha.melodix.core.data.db.TrackPlays
import io.github.inoshmatheesha.melodix.core.data.library.HistoryEntry
import io.github.inoshmatheesha.melodix.core.data.sync.SyncStore
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** A song and how often (and how lately) it was played. */
data class PlayCount(val track: Track, val plays: Int, val lastPlayed: Long)

/**
 * The play history: every song listened to long enough to count (the player decides,
 * see ListenCounter). Home builds its personal rows from it.
 */
@Singleton
class PlayHistory @Inject constructor(private val dao: PlayDao, private val sync: SyncStore) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun record(track: Track, listenedMs: Long, playedAtMs: Long) {
        scope.launch {
            dao.insert(
                PlayEntity(
                    trackId = track.id,
                    title = track.title,
                    artists = track.artists.joinToString(ARTIST_SEPARATOR),
                    album = track.album,
                    durationMs = track.durationMs,
                    artworkUrl = track.artworkUrl,
                    playedAt = playedAtMs,
                    listenedMs = listenedMs,
                ),
            )
        }
    }

    /** The latest listens, newest first (the same song can be in it many times). */
    val recent: Flow<List<Track>> = dao.recent(RECENT_LIMIT).map { plays ->
        plays.map { toTrack(it.trackId, it.title, it.artists, it.album, it.durationMs, it.artworkUrl) }
    }

    /** History: the latest listens with when they started, newest first. */
    val history: Flow<List<HistoryEntry>> = dao.recent(HISTORY_LIMIT).map { plays ->
        plays.map { HistoryEntry(toTrack(it.trackId, it.title, it.artists, it.album, it.durationMs, it.artworkUrl), it.playedAt) }
    }

    /**
     * Forgets every listen, on your other devices too when signed in. Home's personal rows
     * start again from nothing (Wrapped has its own reset).
     */
    suspend fun clear() {
        sync.historyCleared()
        dao.clear()
    }

    /** Songs by play count. */
    val mostPlayed: Flow<List<PlayCount>> = dao.mostPlayed(MOST_PLAYED_LIMIT).map { rows -> rows.map(::toCount) }

    private fun toCount(row: TrackPlays) = PlayCount(
        track = toTrack(row.trackId, row.title, row.artists, row.album, row.durationMs, row.artworkUrl),
        plays = row.plays,
        lastPlayed = row.lastPlayed,
    )

    private fun toTrack(id: String, title: String, artists: String, album: String?, durationMs: Long, artworkUrl: String?) =
        Track(
            id = id,
            title = title,
            artists = artists.split(ARTIST_SEPARATOR).filter { it.isNotBlank() },
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUrl,
        )

    private companion object {
        const val RECENT_LIMIT = 200
        const val MOST_PLAYED_LIMIT = 200
        const val HISTORY_LIMIT = 500
    }
}
