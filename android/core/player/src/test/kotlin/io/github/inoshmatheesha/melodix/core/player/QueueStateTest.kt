package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class QueueStateTest {

    private fun track(id: String, durationMs: Long = 0) = Track(id, id, listOf("A"), durationMs = durationMs)

    /** Queue a, b, c, d, e with "b" playing. */
    private val queue = QueueState(listOf("a", "b", "c", "d", "e").map { track(it, 60_000) }, currentIndex = 1)

    private fun QueueState.ids() = tracks.map { it.id }

    @Test
    fun upNextIsEverythingAfterTheCurrentSong() {
        assertEquals("b", queue.current?.id)
        assertEquals(listOf("c", "d", "e"), queue.upNext.map { it.id })
        assertEquals(2, queue.queueIndexOf(0))
    }

    @Test
    fun emptyQueueHasNothing() {
        val empty = QueueState()
        assertNull(empty.current)
        assertEquals(emptyList<Track>(), empty.upNext)
        assertEquals(0L, empty.remainingMs(0, 0))
    }

    @Test
    fun movingDownAndUpKeepsTheCurrentSong() {
        assertEquals(listOf("a", "b", "d", "e", "c"), queue.movedUpNext(0, 2).ids())
        assertEquals(listOf("a", "b", "e", "c", "d"), queue.movedUpNext(2, 0).ids())
        assertEquals(1, queue.movedUpNext(0, 2).currentIndex)
    }

    @Test
    fun invalidMovesChangeNothing() {
        assertSame(queue, queue.movedUpNext(0, 0))
        assertSame(queue, queue.movedUpNext(-1, 1))
        assertSame(queue, queue.movedUpNext(0, 3))
    }

    @Test
    fun removeAndClearOnlyTouchUpNext() {
        assertEquals(listOf("a", "b", "c", "e"), queue.removedUpNext(1).ids())
        assertSame(queue, queue.removedUpNext(3))
        assertEquals(listOf("a", "b"), queue.clearedUpNext().ids())
        assertEquals(emptyList<Track>(), queue.clearedUpNext().upNext)
    }

    @Test
    fun remainingTimeIsRestOfSongPlusUpNext() {
        // 40 s left of "b" (60 s song at 20 s) + three 60 s songs.
        assertEquals(40_000L + 180_000L, queue.remainingMs(positionMs = 20_000, currentDurationMs = 60_000))
        // Player length unknown: the song's own length is used.
        assertEquals(40_000L + 180_000L, queue.remainingMs(positionMs = 20_000, currentDurationMs = 0))
    }

    @Test
    fun keysStayUniqueWhenASongIsQueuedTwice() {
        val tracks = listOf(track("yt:1"), track("yt:2"), track("yt:1"), track("yt:1"))
        assertEquals(listOf("yt:1", "yt:2", "yt:1#2", "yt:1#3"), QueueState.keysOf(tracks))
    }

    @Test
    fun autoplaySongsAreFoundAndFollowMovesAndRemovals() {
        val q = QueueState(
            tracks = listOf(track("yt:0"), track("yt:1"), track("yt:2"), track("yt:3")),
            currentIndex = 0,
            autoplay = listOf(false, false, true, true),
        )
        // Up next is 1, 2, 3; autoplay starts at the second of them.
        assertEquals(1, q.autoplayStart)
        val moved = q.movedUpNext(from = 2, to = 0) // yt:3 to the front
        assertEquals(listOf("yt:0", "yt:3", "yt:1", "yt:2"), moved.ids())
        assertEquals(listOf(false, true, false, true), moved.autoplay)
        assertEquals(0, moved.autoplayStart)
        val removed = q.removedUpNext(1) // yt:2
        assertEquals(listOf(false, false, true), removed.autoplay)
        assertEquals(-1, q.clearedUpNext().autoplayStart)
        assertEquals(-1, QueueState(listOf(track("yt:0"), track("yt:1")), 0).autoplayStart)
    }

    @Test
    fun upNextCanBeReordered() {
        val q = QueueState(listOf(track("yt:0"), track("yt:1"), track("yt:2"), track("yt:3")), 1, listOf(false, false, false, true))
        val r = q.reorderedUpNext(listOf(1, 0))
        assertEquals(listOf("yt:0", "yt:1", "yt:3", "yt:2"), r.ids())
        assertEquals(listOf(false, false, true, false), r.autoplay)
        // Not a full order of the up-next songs: unchanged.
        assertSame(q, q.reorderedUpNext(listOf(0, 0)))
    }
}
