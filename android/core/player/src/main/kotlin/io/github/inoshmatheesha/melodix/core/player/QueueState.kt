package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.model.Track

/**
 * The play queue as the screens see it: every song in order and which one is playing.
 * Songs before [currentIndex] were already played; the queue screens show the current
 * song and the ones after it ("up next").
 *
 * Pure data with pure helpers, so the queue logic is easy to test.
 */
data class QueueState(
    val tracks: List<Track> = emptyList(),
    /** Index of the playing song in [tracks], or -1 when the queue is empty. */
    val currentIndex: Int = -1,
    /** Which songs autoplay added (same order as [tracks]); empty = none. */
    val autoplay: List<Boolean> = emptyList(),
) {
    /** True when the song at [index] of [tracks] was added by autoplay. */
    fun isAutoplay(index: Int): Boolean = autoplay.getOrElse(index) { false }

    /**
     * Where the "Autoplay: more like this" part starts in [upNext]: the first song
     * autoplay added, or -1 when there is none.
     */
    val autoplayStart: Int
        get() = upNext.indices.firstOrNull { isAutoplay(queueIndexOf(it)) } ?: -1

    val current: Track? get() = tracks.getOrNull(currentIndex)

    /** The songs after the current one. */
    val upNext: List<Track>
        get() = if (tracks.isEmpty()) emptyList() else tracks.subList((currentIndex + 1).coerceIn(0, tracks.size), tracks.size)

    /** Where the song at [upNextIndex] in [upNext] sits in the whole queue (what the player counts). */
    fun queueIndexOf(upNextIndex: Int): Int = currentIndex + 1 + upNextIndex

    /** This queue with the up-next song at [from] moved to [to] (both up-next indexes). */
    fun movedUpNext(from: Int, to: Int): QueueState {
        val upNextSize = upNext.size
        if (from !in 0 until upNextSize || to !in 0 until upNextSize || from == to) return this
        val list = tracks.toMutableList()
        list.add(queueIndexOf(to), list.removeAt(queueIndexOf(from)))
        return copy(tracks = list, autoplay = autoplay.moved(queueIndexOf(from), queueIndexOf(to)))
    }

    /** This queue without the up-next song at [upNextIndex]. */
    fun removedUpNext(upNextIndex: Int): QueueState {
        if (upNextIndex !in upNext.indices) return this
        val at = queueIndexOf(upNextIndex)
        return copy(
            tracks = tracks.toMutableList().apply { removeAt(at) },
            autoplay = if (at < autoplay.size) autoplay.toMutableList().apply { removeAt(at) } else autoplay,
        )
    }

    /** This queue with nothing after the current song. */
    fun clearedUpNext(): QueueState =
        if (currentIndex < 0) this else copy(
            tracks = tracks.subList(0, currentIndex + 1).toList(),
            autoplay = autoplay.take(currentIndex + 1),
        )

    /** This queue with the up-next songs in a new [order] (up-next indexes, each once). */
    fun reorderedUpNext(order: List<Int>): QueueState {
        if (order.sorted() != upNext.indices.toList()) return this
        val head = currentIndex + 1
        return copy(
            tracks = tracks.take(head) + order.map { tracks[head + it] },
            autoplay = if (autoplay.isEmpty()) autoplay else autoplay.take(head) + order.map { isAutoplay(head + it) },
        )
    }

    private fun List<Boolean>.moved(from: Int, to: Int): List<Boolean> {
        if (from >= size || to >= size) return this
        return toMutableList().apply { add(to, removeAt(from)) }
    }

    /**
     * How long until the queue runs out, in ms: what is left of the current song plus
     * every song up next (songs of unknown length count as 0).
     */
    fun remainingMs(positionMs: Long, currentDurationMs: Long): Long {
        val currentLeft = (currentDurationMs.takeIf { it > 0 } ?: current?.durationMs ?: 0L) - positionMs
        return currentLeft.coerceAtLeast(0) + upNext.sumOf { it.durationMs.coerceAtLeast(0) }
    }

    companion object {
        /**
         * Stable keys for the songs of a list, even when the same song is in it twice:
         * "yt:abc", then "yt:abc#2", "yt:abc#3", ...
         */
        fun keysOf(tracks: List<Track>): List<String> {
            val seen = HashMap<String, Int>()
            return tracks.map { track ->
                val n = seen.merge(track.id, 1, Int::plus)!!
                if (n == 1) track.id else "${track.id}#$n"
            }
        }
    }
}
