package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioStream

/**
 * Remembers resolved stream links until shortly before they expire, so replaying a
 * song, seeking after a pause or going back to the previous song starts instantly.
 * Thread-safe; keeps at most [maxEntries] links (oldest dropped first).
 *
 * @param clock current time in ms (replaced in tests).
 */
class StreamCache(
    private val maxEntries: Int = 300,
    private val safetyMarginMs: Long = 5 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = object : LinkedHashMap<String, AudioStream>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AudioStream>?) = size > maxEntries
    }

    /** The cached link for [key], or null if there is none or it is about to expire. */
    @Synchronized
    fun get(key: String): AudioStream? {
        val stream = entries[key] ?: return null
        if (stream.expiresAtMs - safetyMarginMs <= clock()) {
            entries.remove(key)
            return null
        }
        return stream
    }

    @Synchronized
    fun put(key: String, stream: AudioStream) {
        entries[key] = stream
    }

    /** Forget a link (e.g. it failed with 403). */
    @Synchronized
    fun invalidate(key: String) {
        entries.remove(key)
    }

    @Synchronized
    fun clear() = entries.clear()

    companion object {
        /**
         * When a stream URL stops working. YouTube puts it in the "expire" parameter
         * (unix seconds); for others assume [fallbackTtlMs] from now.
         */
        fun expiryOf(url: String, now: Long, fallbackTtlMs: Long = 60 * 60_000L): Long {
            val seconds = Regex("""[?&]expire=(\d+)""").find(url)?.groupValues?.get(1)?.toLongOrNull()
            return if (seconds != null) seconds * 1000 else now + fallbackTtlMs
        }
    }
}
