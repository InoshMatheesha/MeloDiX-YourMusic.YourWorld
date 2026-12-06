package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.AudioStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns a track id into a playable link, as fast as possible:
 * - links are cached until shortly before they expire ([StreamCache]),
 * - two requests for the same song at once share one network call
 *   (the player asking while the next song is being prefetched).
 */
@Singleton
class StreamResolver internal constructor(
    private val sources: (String) -> MusicSource,
    private val cache: StreamCache,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(sources: MusicSources) : this(
        sources = sources::forItem,
        cache = StreamCache(),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    private val inFlight = HashMap<String, Deferred<AudioStream>>()

    /** The link for [trackId]. Throws when no source can play it. */
    suspend fun resolve(trackId: String, quality: AudioQuality): AudioStream {
        val key = keyOf(trackId, quality)
        cache.get(key)?.let { return it }
        val job = synchronized(inFlight) {
            inFlight.getOrPut(key) {
                scope.async {
                    try {
                        sources(trackId).stream(trackId, quality).also { cache.put(key, it) }
                    } finally {
                        synchronized(inFlight) { inFlight.remove(key) }
                    }
                }
            }
        }
        return job.await()
    }

    /**
     * Starts resolving [trackId] in the background (the next song in the queue).
     * False when its link is already saved (nothing to do).
     */
    fun prefetch(trackId: String, quality: AudioQuality): Boolean {
        if (cache.get(keyOf(trackId, quality)) != null) return false
        scope.launch { runCatching { resolve(trackId, quality) } }
        return true
    }

    /** Forget the link for [trackId] (it stopped working, e.g. HTTP 403). */
    fun invalidate(trackId: String) {
        AudioQuality.entries.forEach { cache.invalidate(keyOf(trackId, it)) }
    }

    /** Forget every saved link (Settings' "Clear cache"). */
    fun clear() = cache.clear()

    private fun keyOf(trackId: String, quality: AudioQuality) = "$trackId|$quality"
}
