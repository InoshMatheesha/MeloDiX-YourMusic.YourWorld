package io.github.inoshmatheesha.melodix.core.data.search

import io.github.inoshmatheesha.melodix.core.data.library.SavedAlbums
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.CollectionKind
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.MusicSources
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The songs of albums and playlists from the music sources. Cached in memory for the
 * session. Albums that are opened are kept on the Albums page.
 */
@Singleton
class CollectionRepository @Inject constructor(
    private val sources: MusicSources,
    private val albums: SavedAlbums,
) {

    private val cache = object : LinkedHashMap<String, List<Track>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Track>>?) = size > 30
    }

    suspend fun tracks(collection: Collection): List<Track> {
        synchronized(cache) { cache[collection.id] }?.let { return it }
        val tracks = sources.forItem(collection.id).collectionTracks(collection)
        if (tracks.isNotEmpty()) synchronized(cache) { cache[collection.id] = tracks }
        // Albums are opened to play them: they gather on the Albums page.
        if (tracks.isNotEmpty() && collection.kind == CollectionKind.Album) albums.save(collection)
        return tracks
    }
}
