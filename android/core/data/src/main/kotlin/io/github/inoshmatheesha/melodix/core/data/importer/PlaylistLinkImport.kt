package io.github.inoshmatheesha.melodix.core.data.importer

import io.github.inoshmatheesha.melodix.core.data.library.Playlists
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.link.LinkedPlaylist
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistLinkSource
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistLinks
import io.github.inoshmatheesha.melodix.core.sources.link.WantedSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/** The pasted text has no Spotify, YouTube Music or YouTube playlist link in it. */
class NotAPlaylistLinkException : IllegalArgumentException("Not a playlist link")

/** A playlist brought in from a link. */
data class LinkImportResult(
    val playlistId: Long,
    val name: String,
    /** Songs now in the playlist. */
    val added: Int,
    /** Spotify songs with no matching original on YouTube Music (left out). */
    val notFound: Int,
    /** Spotify songs that could not be looked up (no connection, YouTube busy): left out too. */
    val unreached: Int = 0,
    /** Spotify's public page may have listed only the first part of the playlist. */
    val maybeCut: Boolean,
)

/**
 * Makes a Melodix playlist from a Spotify, YouTube Music or YouTube playlist link.
 * Spotify songs are each found on YouTube Music (originals only, see SongMatch);
 * the order of the playlist is kept.
 */
@Singleton
class PlaylistLinkImport @Inject constructor(
    private val source: PlaylistLinkSource,
    private val playlists: Playlists,
) {
    /** Reads the playlist behind the link in [text] (nothing is saved yet). */
    suspend fun read(text: String): LinkedPlaylist {
        val link = PlaylistLinks.parse(text) ?: throw NotAPlaylistLinkException()
        return source.read(link)
    }

    /**
     * Finds the songs (for Spotify) and saves the playlist. [onProgress] gets
     * (songs looked up, songs in all) as the lookups finish.
     */
    suspend fun save(playlist: LinkedPlaylist, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): LinkImportResult {
        // Each Spotify song: its YouTube Music track, null for "no original", or a failure.
        val lookups: List<Result<Track?>> = if (playlist.wanted.isEmpty()) {
            playlist.tracks.map { Result.success(it) }
        } else {
            val total = playlist.wanted.size
            var done = 0
            onProgress(0, total)
            coroutineScope {
                // A few lookups at a time: quick, without flooding YouTube with searches.
                playlist.wanted.chunked(LOOKUPS_AT_ONCE).flatMap { batch ->
                    batch.map { song -> async { lookUp(song) } }.awaitAll()
                        .also {
                            done += batch.size
                            onProgress(done, total)
                        }
                }
            }
        }
        // Not one song could be looked up: no internet. Say so rather than make an empty playlist.
        if (lookups.isNotEmpty() && lookups.all { it.isFailure }) throw lookups.first().exceptionOrNull()!!
        val tracks = lookups.mapNotNull { it.getOrNull() }
        val unique = tracks.distinctBy { it.id }
        val id = playlists.create(playlist.name)
        unique.forEach { playlists.add(id, it) }
        return LinkImportResult(
            playlistId = id,
            name = playlist.name,
            added = unique.size,
            notFound = lookups.count { it.isSuccess && it.getOrNull() == null },
            unreached = lookups.count { it.isFailure },
            maybeCut = playlist.maybeCut,
        )
    }

    /** One song's lookup; a failure (after the source's own retries) is kept as a failure. */
    private suspend fun lookUp(song: WantedSong): Result<Track?> = try {
        Result.success(source.find(song))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private companion object {
        const val LOOKUPS_AT_ONCE = 4
    }
}
