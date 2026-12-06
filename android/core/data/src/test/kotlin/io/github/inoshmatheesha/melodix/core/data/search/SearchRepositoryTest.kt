package io.github.inoshmatheesha.melodix.core.data.search

import io.github.inoshmatheesha.melodix.core.model.Artist
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.AudioStream
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.MusicSource
import io.github.inoshmatheesha.melodix.core.sources.MusicSources
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SearchRepositoryTest {

    private fun song(id: String, title: String) = Track(id = id, title = title, artists = listOf("A"))

    /** A source whose search emits [emissions] in order, or fails with [failure] after them. */
    private class FakeSource(
        override val id: String,
        private val emissions: List<SearchResults> = emptyList(),
        private val failure: Exception? = null,
        private val suggestions: List<String> = emptyList(),
    ) : MusicSource {
        var searches = 0
        override fun search(query: String): Flow<SearchResults> = flow {
            searches++
            emissions.forEach { emit(it) }
            failure?.let { throw it }
        }
        override suspend fun suggestions(query: String): List<String> = failure?.let { throw it } ?: suggestions
        override suspend fun stream(trackId: String, quality: AudioQuality): AudioStream = error("unused")
        override suspend fun related(trackId: String) = emptyList<Track>()
        override suspend fun collectionTracks(collection: Collection) = emptyList<Track>()
    }

    private fun repo(vararg sources: MusicSource) = SearchRepository(MusicSources(sources.toSet()))

    @Test
    fun emitsEachGroupAsItArrives() = runTest {
        val songs = SearchResults(songs = listOf(song("yt:1", "Song")))
        val withArtists = songs.copy(artists = listOf(Artist("ytch:1", "A")))
        val all = repo(FakeSource("yt", listOf(songs, withArtists)), FakeSource("sc")).search("song").toList()
        assertEquals(listOf(songs, withArtists), all)
    }

    @Test
    fun ranksOriginalsFirst() = runTest {
        val results = SearchResults(songs = listOf(song("yt:1", "Song (Remix)"), song("yt:2", "Song")))
        val ranked = repo(FakeSource("yt", listOf(results))).search("song").last()
        assertEquals(listOf("yt:2", "yt:1"), ranked.songs.map { it.id })
    }

    @Test
    fun noFallbackWhenTheMainSourceHasSongs() = runTest {
        val soundCloud = FakeSource("sc", listOf(SearchResults(songs = listOf(song("sc:1", "Other")))))
        repo(FakeSource("yt", listOf(SearchResults(songs = listOf(song("yt:1", "Song"))))), soundCloud)
            .search("song").last()
        assertEquals(0, soundCloud.searches)
    }

    @Test
    fun fallsBackWhenTheMainSourceFindsNoSongs() = runTest {
        val mainOnlyArtists = SearchResults(artists = listOf(Artist("ytch:1", "A")))
        val soundCloud = FakeSource("sc", listOf(SearchResults(songs = listOf(song("sc:1", "Song")))))
        val last = repo(FakeSource("yt", listOf(mainOnlyArtists)), soundCloud).search("song").last()
        assertEquals(listOf("sc:1"), last.songs.map { it.id })
        // The main source's other groups are kept.
        assertEquals(1, last.artists.size)
    }

    @Test
    fun fallsBackWhenTheMainSourceFails() = runTest {
        val soundCloud = FakeSource("sc", listOf(SearchResults(songs = listOf(song("sc:1", "Song")))))
        val last = repo(FakeSource("yt", failure = IOException("offline")), soundCloud).search("song").last()
        assertEquals(listOf("sc:1"), last.songs.map { it.id })
    }

    @Test(expected = IOException::class)
    fun failsWhenEverySourceFails() = runTest {
        repo(FakeSource("yt", failure = IOException("offline")), FakeSource("sc", failure = IOException("offline")))
            .search("song").last()
    }

    @Test
    fun nothingFoundAnywhereGivesEmptyResults() = runTest {
        val last = repo(FakeSource("yt"), FakeSource("sc")).search("zzzz").last()
        assertTrue(last.isEmpty)
    }

    @Test
    fun suggestionsNeverFail() = runTest {
        assertEquals(listOf("a", "b"), repo(FakeSource("yt", suggestions = listOf("a", "b"))).suggestions("a"))
        assertEquals(emptyList<String>(), repo(FakeSource("yt", failure = IOException())).suggestions("a"))
    }
}
