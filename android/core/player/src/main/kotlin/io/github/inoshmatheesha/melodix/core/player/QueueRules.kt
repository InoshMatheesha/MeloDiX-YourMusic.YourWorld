package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.model.Track

/** Pure queue decisions, kept apart from the player so they are easy to test. */
object QueueRules {

    /** How many songs autoplay adds at a time. */
    const val AUTOPLAY_BATCH = 20

    /** How early, before the last song ends, autoplay adds more songs. */
    const val AUTOPLAY_LEAD_MS = 30_000L

    /**
     * True when the queue has nothing after the current song (and is not empty).
     */
    fun needsMoreSongs(queueSize: Int, currentIndex: Int): Boolean =
        queueSize > 0 && currentIndex >= queueSize - 1

    /**
     * Whether autoplay should add songs now.
     *
     * - Moving to the last song (or starting a new queue on it) adds them at once, so the
     *   next song is ready long before it is needed.
     * - Otherwise (the user cleared or removed what was up next) it waits until the song
     *   is about to end ([AUTOPLAY_LEAD_MS]), so "Clear" does not refill the queue at once.
     *
     * @param songLeftMs time left in the current song, or a negative number when unknown.
     */
    fun shouldAutoplay(queueSize: Int, currentIndex: Int, enteredSong: Boolean, songLeftMs: Long): Boolean {
        if (!needsMoreSongs(queueSize, currentIndex)) return false
        return enteredSong || songLeftMs in 0..AUTOPLAY_LEAD_MS
    }

    /**
     * The songs autoplay adds after the queue: [related] songs that are not in the
     * queue already (by id, or the same title and artist from another upload), at most [max].
     */
    fun autoplayAdditions(queue: List<Track>, related: List<Track>, max: Int = AUTOPLAY_BATCH): List<Track> {
        val ids = queue.mapTo(HashSet()) { it.id }
        val songs = queue.mapTo(HashSet()) { songKey(it) }
        return related
            .filter { it.id !in ids && songKey(it) !in songs }
            .distinctBy { songKey(it) }
            .take(max)
    }

    /**
     * Turning shuffle off: the order (indexes into [keys], the songs up next now) that
     * puts them back as they were [before] shuffling. Songs added since go last, in
     * their current order; songs removed since are simply gone.
     */
    fun restoredOrder(keys: List<String>, before: List<String>): List<Int> {
        val rank = before.withIndex().associate { it.value to it.index }
        return keys.indices.sortedWith(compareBy({ rank[keys[it]] ?: Int.MAX_VALUE }, { it }))
    }

    /**
     * Where "Add to queue" puts songs (an index in the whole queue): after your own
     * songs, before the first one autoplay added, or at the very end when there is none.
     */
    fun addAt(queue: QueueState): Int {
        val autoplayStart = queue.autoplayStart
        return if (autoplayStart >= 0) queue.queueIndexOf(autoplayStart) else queue.tracks.size
    }

    private fun songKey(track: Track) = track.title.trim().lowercase() + "|" + track.artistLine.trim().lowercase()
}
