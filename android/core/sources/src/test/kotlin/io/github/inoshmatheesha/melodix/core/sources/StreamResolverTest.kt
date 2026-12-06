package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.AudioStream
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamResolverTest {

    /** A source that counts stream() calls and can be held until we release it. */
    private class CountingSource : MusicSource {
        override val id = "yt"
        var calls = 0
        val gate = CompletableDeferred<Unit>().apply { complete(Unit) }
        var nextGate: CompletableDeferred<Unit> = gate

        override suspend fun stream(trackId: String, quality: AudioQuality): AudioStream {
            calls++
            nextGate.await()
            return AudioStream("https://x/$trackId/$calls", null, 128, Long.MAX_VALUE)
        }

        override fun search(query: String): Flow<SearchResults> = emptyFlow()
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun related(trackId: String) = emptyList<Track>()
        override suspend fun collectionTracks(collection: Collection) = emptyList<Track>()
    }

    @Test
    fun secondRequestComesFromTheCache() = runTest {
        val source = CountingSource()
        val resolver = StreamResolver({ source }, StreamCache(), TestScope(StandardTestDispatcher(testScheduler)))
        val first = resolver.resolve("yt:a", AudioQuality.High)
        val second = resolver.resolve("yt:a", AudioQuality.High)
        assertEquals(first, second)
        assertEquals(1, source.calls)
    }

    @Test
    fun requestsAtTheSameTimeShareOneCall() = runTest {
        val source = CountingSource().apply { nextGate = CompletableDeferred() }
        val resolver = StreamResolver({ source }, StreamCache(), TestScope(StandardTestDispatcher(testScheduler)))
        val a = async { resolver.resolve("yt:a", AudioQuality.High) }
        val b = async { resolver.resolve("yt:a", AudioQuality.High) }
        testScheduler.runCurrent()
        source.nextGate.complete(Unit)
        assertEquals(a.await(), b.await())
        assertEquals(1, source.calls)
    }

    @Test
    fun invalidateMakesTheNextRequestFetchAgain() = runTest {
        val source = CountingSource()
        val resolver = StreamResolver({ source }, StreamCache(), TestScope(StandardTestDispatcher(testScheduler)))
        resolver.resolve("yt:a", AudioQuality.High)
        resolver.invalidate("yt:a")
        resolver.resolve("yt:a", AudioQuality.High)
        assertEquals(2, source.calls)
    }

    @Test
    fun eachQualityHasItsOwnLink() = runTest {
        val source = CountingSource()
        val resolver = StreamResolver({ source }, StreamCache(), TestScope(StandardTestDispatcher(testScheduler)))
        resolver.resolve("yt:a", AudioQuality.High)
        resolver.resolve("yt:a", AudioQuality.DataSaver)
        assertEquals(2, source.calls)
    }
}
