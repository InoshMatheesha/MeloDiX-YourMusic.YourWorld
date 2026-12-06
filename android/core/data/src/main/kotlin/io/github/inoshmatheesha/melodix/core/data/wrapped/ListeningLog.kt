package io.github.inoshmatheesha.melodix.core.data.wrapped

import io.github.inoshmatheesha.melodix.core.data.history.PlayHistory
import io.github.inoshmatheesha.melodix.core.model.PlayLog
import io.github.inoshmatheesha.melodix.core.model.Track
import javax.inject.Inject
import javax.inject.Singleton

/** What the player writes to: a play goes into the history and into Wrapped; time into Wrapped. */
@Singleton
class ListeningLog @Inject constructor(
    private val history: PlayHistory,
    private val stats: ListeningStats,
) : PlayLog {

    override fun record(track: Track, listenedMs: Long, playedAtMs: Long) {
        history.record(track, listenedMs, playedAtMs)
        stats.addPlay(track, playedAtMs)
    }

    override fun addListeningTime(track: Track, heardMs: Long, atMs: Long) = stats.addTime(track, heardMs, atMs)
}
