package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamCacheTest {

    private var now = 1_000_000L
    private val cache = StreamCache(maxEntries = 2, safetyMarginMs = 100, clock = { now })

    private fun stream(expires: Long) = AudioStream("https://x/$expires", "audio/mp4", 128, expires)

    @Test
    fun keepsALinkUntilJustBeforeItExpires() {
        cache.put("a", stream(now + 1_000))
        assertEquals(now + 1_000, cache.get("a")?.expiresAtMs)
        now += 899
        assertEquals(now + 101, cache.get("a")?.expiresAtMs)
        now += 1 // Now inside the safety margin.
        assertNull(cache.get("a"))
    }

    @Test
    fun dropsTheLeastRecentlyUsedWhenFull() {
        cache.put("a", stream(now + 10_000))
        cache.put("b", stream(now + 10_000))
        cache.get("a") // "a" was used, so "b" is the oldest now.
        cache.put("c", stream(now + 10_000))
        assertNull(cache.get("b"))
        assertEquals(now + 10_000, cache.get("a")?.expiresAtMs)
    }

    @Test
    fun invalidateForgetsALink() {
        cache.put("a", stream(now + 10_000))
        cache.invalidate("a")
        assertNull(cache.get("a"))
    }

    @Test
    fun readsYouTubeExpiryFromTheUrl() {
        val url = "https://rr1.googlevideo.com/videoplayback?expire=1767225600&ei=x&itag=251"
        assertEquals(1_767_225_600_000L, StreamCache.expiryOf(url, now = 5))
    }

    @Test
    fun otherHostsGetTheFallbackLifetime() {
        assertEquals(5 + 60_000L, StreamCache.expiryOf("https://cdn.example/a.mp3", now = 5, fallbackTtlMs = 60_000L))
    }
}
