package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRulesTest {

    private fun track(id: String, title: String = id, artist: String = "A") = Track(id, title, listOf(artist))

    @Test
    fun needsMoreSongsOnlyOnTheLastSong() {
        assertFalse(QueueRules.needsMoreSongs(queueSize = 0, currentIndex = 0))
        assertFalse(QueueRules.needsMoreSongs(queueSize = 3, currentIndex = 1))
        assertTrue(QueueRules.needsMoreSongs(queueSize = 3, currentIndex = 2))
        assertTrue(QueueRules.needsMoreSongs(queueSize = 1, currentIndex = 0))
    }

    @Test
    fun autoplaySkipsSongsAlreadyQueued() {
        val queue = listOf(track("yt:1"), track("yt:2"))
        val related = listOf(track("yt:2"), track("yt:3"), track("yt:1"), track("yt:4"))
        assertEquals(listOf("yt:3", "yt:4"), QueueRules.autoplayAdditions(queue, related).map { it.id })
    }

    @Test
    fun autoplaySkipsOtherUploadsOfTheSameSong() {
        val queue = listOf(track("yt:1", "Song", "Artist"))
        val related = listOf(track("yt:9", "song ", "artist"), track("yt:3", "Other", "Artist"))
        assertEquals(listOf("yt:3"), QueueRules.autoplayAdditions(queue, related).map { it.id })
    }

    @Test
    fun autoplayAddsEachSongOnceAndAtMostTheLimit() {
        val related = listOf(track("yt:1"), track("yt:1b", "yt:1")) + (2..30).map { track("yt:$it") }
        val added = QueueRules.autoplayAdditions(emptyList(), related, max = 5)
        assertEquals(listOf("yt:1", "yt:2", "yt:3", "yt:4", "yt:5"), added.map { it.id })
    }

    @Test
    fun enteringTheLastSongAutoplaysAtOnce() {
        assertTrue(QueueRules.shouldAutoplay(queueSize = 1, currentIndex = 0, enteredSong = true, songLeftMs = -1))
        assertFalse(QueueRules.shouldAutoplay(queueSize = 3, currentIndex = 1, enteredSong = true, songLeftMs = 1_000))
    }

    @Test
    fun clearedQueueWaitsUntilTheSongIsAboutToEnd() {
        // The user cleared "up next" with two minutes of the song left: not yet.
        assertFalse(QueueRules.shouldAutoplay(queueSize = 4, currentIndex = 3, enteredSong = false, songLeftMs = 120_000))
        // Length not known yet: not yet.
        assertFalse(QueueRules.shouldAutoplay(queueSize = 4, currentIndex = 3, enteredSong = false, songLeftMs = -1))
        // Close to the end, or already ended: now.
        assertTrue(QueueRules.shouldAutoplay(4, 3, enteredSong = false, songLeftMs = QueueRules.AUTOPLAY_LEAD_MS))
        assertTrue(QueueRules.shouldAutoplay(4, 3, enteredSong = false, songLeftMs = 0))
    }

    @Test
    fun shuffleOffPutsTheOldOrderBack() {
        // Before shuffle: a b c d. Shuffled to c a d b, then b was removed and e added.
        val now = listOf("c", "a", "e", "d")
        val order = QueueRules.restoredOrder(now, before = listOf("a", "b", "c", "d"))
        assertEquals(listOf("a", "c", "d", "e"), order.map { now[it] })
    }

    @Test
    fun addToQueueGoesBeforeAutoplaySongs() {
        // a (playing), b (yours), c and d (autoplay): new songs go between b and c.
        val queue = QueueState(
            tracks = listOf(track("a"), track("b"), track("c"), track("d")),
            currentIndex = 0,
            autoplay = listOf(false, false, true, true),
        )
        assertEquals(2, QueueRules.addAt(queue))
    }

    @Test
    fun addToQueueGoesAtTheEndWithoutAutoplay() {
        val queue = QueueState(tracks = listOf(track("a"), track("b")), currentIndex = 0)
        assertEquals(2, QueueRules.addAt(queue))
        assertEquals(0, QueueRules.addAt(QueueState()))
    }
}
