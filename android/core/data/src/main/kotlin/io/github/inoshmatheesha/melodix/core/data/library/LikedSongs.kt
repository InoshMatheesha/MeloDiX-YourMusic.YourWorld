package io.github.inoshmatheesha.melodix.core.data.library

import io.github.inoshmatheesha.melodix.core.data.db.LikedDao
import io.github.inoshmatheesha.melodix.core.data.db.LikedEntity
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Liked songs. Every heart in the app (Now Playing, the queue, the song menu) goes
 * through here, so they all agree.
 */
@Singleton
class LikedSongs internal constructor(
    private val dao: LikedDao,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    @Inject
    constructor(dao: LikedDao) : this(dao, CoroutineScope(SupervisorJob() + Dispatchers.IO), System::currentTimeMillis)

    /** Liked songs, the latest liked first. */
    val songs: Flow<List<Track>> = dao.all().map { rows -> rows.map { it.song.toTrack() } }

    /** Ids of every liked song: cheap to check a heart against. */
    val ids: StateFlow<Set<String>> = dao.ids()
        .map { it.toHashSet() as Set<String> }
        .stateIn(scope, SharingStarted.Lazily, emptySet())

    suspend fun setLiked(track: Track, liked: Boolean) {
        if (liked) dao.add(LikedEntity(SongColumns.of(track), now())) else dao.remove(track.id)
    }

    /** Likes [track], or unlikes it when it was liked. */
    fun toggle(track: Track) {
        scope.launch { setLiked(track, !dao.contains(track.id)) }
    }
}
