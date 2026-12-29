package io.github.inoshmatheesha.melodix.core.model

/**
 * Where listening is written down (the play history and the Wrapped stats that Home,
 * History and Wrapped are built from). The player calls it; the data layer stores it.
 */
interface PlayLog {
    /** [track] was listened to long enough to count as a play, starting at [playedAtMs] (wall clock). */
    fun record(track: Track, listenedMs: Long, playedAtMs: Long)

    /**
     * [heardMs] more of [track] was heard, up to [atMs] (wall clock). Called every few
     * seconds while music plays, so the time listened in Wrapped is live.
     */
    fun addListeningTime(track: Track, heardMs: Long, atMs: Long)
}
