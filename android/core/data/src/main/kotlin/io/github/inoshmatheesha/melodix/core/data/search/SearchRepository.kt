package io.github.inoshmatheesha.melodix.core.data.search

import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.sources.MusicSources
import io.github.inoshmatheesha.melodix.core.sources.OriginalFirst
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.lastOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Search across the music sources.
 *
 * - The main source (YouTube Music) is asked first; its results stream in group by group.
 * - Songs are ranked originals first (covers, remixes, live... go after, unless asked for).
 * - If the main source finds no songs or fails, the fallbacks (SoundCloud) are tried.
 */
@Singleton
class SearchRepository @Inject constructor(private val sources: MusicSources) {

    /**
     * Results for [query], emitted again as more groups arrive.
     * Throws only when no source could answer at all (offline, blocked).
     */
    fun search(query: String): Flow<SearchResults> = flow {
        var latest: SearchResults? = null
        var mainError: Throwable? = null
        try {
            sources.main.search(query).collect { results ->
                latest = results.copy(songs = OriginalFirst.rank(results.songs, query))
                emit(latest!!)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mainError = e
        }

        if (latest?.songs.isNullOrEmpty()) {
            for (fallback in sources.fallbacks) {
                val songs = try {
                    fallback.search(query).lastOrNull()?.songs.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                if (songs.isNotEmpty()) {
                    emit((latest ?: SearchResults()).copy(songs = OriginalFirst.rank(songs, query)))
                    return@flow
                }
            }
            mainError?.let { throw it }
            // Nothing anywhere: make sure the screen hears about it (shows "no results").
            if (latest == null) emit(SearchResults())
        }
    }

    /** Suggestions while typing. Empty on any error (they are only a nice-to-have). */
    suspend fun suggestions(query: String): List<String> = try {
        sources.main.suggestions(query.trim())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }
}
