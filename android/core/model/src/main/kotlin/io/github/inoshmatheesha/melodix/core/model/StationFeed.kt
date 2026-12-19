package io.github.inoshmatheesha.melodix.core.model

/**
 * A radio station on air keeps the queue going in place of autoplay: when the queue
 * runs low, the player asks the station for its next songs. Playing anything else
 * (a new queue) takes the station off air; songs already queued stay.
 */
interface StationFeed {
    /** True while a station is on air. */
    fun onAir(): Boolean

    /**
     * The station's next songs, none of them already in [queue] (whose last song is the
     * one playing). Empty when nothing is on air or nothing could be found. Never throws.
     */
    suspend fun nextSongs(queue: List<Track>): List<Track>

    /** Leaves the station. */
    fun offAir()
}
