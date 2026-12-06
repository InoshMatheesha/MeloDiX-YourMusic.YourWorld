package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.AudioStream
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * A place music comes from. Every source (YouTube Music, SoundCloud, ...) implements
 * this, so the rest of the app never knows which one it talks to, and sources can be
 * added or swapped later.
 *
 * Ids are prefixed with the source [id] ("yt:...", "sc:..."), so any track or
 * collection id says which source owns it. All functions do network work: call them
 * from a coroutine (they switch to the IO dispatcher themselves).
 */
interface MusicSource {
    /** Short id used as the prefix of every id from this source, e.g. "yt". */
    val id: String

    /**
     * Songs, artists, albums and playlists matching [query]. Emits again each time
     * another group arrives (songs usually come first), so the screen fills in fast.
     * The last emission holds everything that was found.
     */
    fun search(query: String): Flow<SearchResults>

    /** Search suggestions while typing. */
    suspend fun suggestions(query: String): List<String>

    /** A playable audio-only stream for [trackId]. */
    suspend fun stream(trackId: String, quality: AudioQuality): AudioStream

    /** Songs like [trackId], for autoplay ("more like this"). */
    suspend fun related(trackId: String): List<Track>

    /** The songs of an album or playlist. */
    suspend fun collectionTracks(collection: Collection): List<Track>

    /** True if [itemId] ("yt:abc", "ytpl:..." for a playlist) belongs to this source. */
    fun owns(itemId: String): Boolean = itemId.substringBefore(':').startsWith(id)
}

/** Thrown when no source owns an id. */
class UnknownSourceException(itemId: String) : IllegalArgumentException("No music source for '$itemId'")

/** Thrown when a song has no audio we can play (removed, region-locked, premium only...). */
class NoPlayableStreamException(trackId: String, cause: Throwable? = null) :
    IllegalStateException("No playable audio for '$trackId'", cause)
