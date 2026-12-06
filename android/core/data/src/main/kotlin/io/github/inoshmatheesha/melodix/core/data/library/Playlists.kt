package io.github.inoshmatheesha.melodix.core.data.library

import io.github.inoshmatheesha.melodix.core.data.db.PlaylistDao
import io.github.inoshmatheesha.melodix.core.data.db.PlaylistEntity
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.model.Playlist
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Your playlists: create, rename, delete, add and remove songs, reorder them. */
@Singleton
class Playlists internal constructor(
    private val dao: PlaylistDao,
    private val now: () -> Long,
) {
    @Inject
    constructor(dao: PlaylistDao) : this(dao, System::currentTimeMillis)

    /** Every playlist, the latest changed first, with its collage covers. */
    val all: Flow<List<Playlist>> = combine(dao.rows(), dao.covers()) { rows, covers ->
        val collage = LibraryRules.playlistCovers(covers)
        rows.map { Playlist(it.id, it.name, it.trackCount, collage[it.id].orEmpty(), it.updatedAt) }
    }

    /** One playlist, or null once it is deleted. */
    fun playlist(id: Long): Flow<Playlist?> = all.map { list -> list.firstOrNull { it.id == id } }

    /** A playlist's songs, in its order. */
    fun tracks(id: Long): Flow<List<Track>> = dao.tracks(id).map { rows -> rows.map { it.song.toTrack() } }

    /** Makes a playlist (with [first] in it, when given) and returns its id. */
    suspend fun create(name: String, first: Track? = null): Long {
        val time = now()
        val id = dao.create(PlaylistEntity(name = LibraryRules.cleanName(name) ?: DEFAULT_NAME, createdAt = time, updatedAt = time))
        if (first != null) dao.append(id, SongColumns.of(first), time)
        return id
    }

    /** Renames playlist [id]. A blank name is ignored. */
    suspend fun rename(id: Long, name: String) {
        val clean = LibraryRules.cleanName(name) ?: return
        dao.rename(id, clean, now())
    }

    suspend fun delete(id: Long) = dao.delete(id)

    /** Adds [track] at the end of playlist [id]. False when it was already in it. */
    suspend fun add(id: Long, track: Track): Boolean = dao.append(id, SongColumns.of(track), now())

    suspend fun remove(id: Long, trackId: String) {
        dao.removeTrack(id, trackId)
        dao.touch(id, now())
    }

    /** Saves a new order of playlist [id]'s songs. */
    suspend fun reorder(id: Long, trackIds: List<String>) = dao.reorder(id, trackIds, now())

    /** Ids of the playlists that already have [trackId]. */
    suspend fun containing(trackId: String): Set<Long> = dao.playlistsWith(trackId).toSet()

    companion object {
        /** Used when a playlist is made without a name. */
        const val DEFAULT_NAME = "My playlist"
    }
}
