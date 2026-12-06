package io.github.inoshmatheesha.melodix.core.data.library

import io.github.inoshmatheesha.melodix.core.data.db.AlbumDao
import io.github.inoshmatheesha.melodix.core.data.db.AlbumEntity
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.CollectionKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** The Albums page: albums you played gather here (the latest first) until you remove them. */
@Singleton
class SavedAlbums @Inject constructor(private val dao: AlbumDao) {

    val all: Flow<List<Collection>> = dao.all().map { rows ->
        rows.map { Collection(it.id, CollectionKind.Album, it.title, it.subtitle, it.artworkUrl, it.trackCount) }
    }

    /** Keeps [album] (or moves it to the top when it is already there). */
    suspend fun save(album: Collection) {
        if (album.kind != CollectionKind.Album) return
        dao.save(AlbumEntity(album.id, album.title, album.subtitle, album.artworkUrl, album.trackCount, System.currentTimeMillis()))
    }

    suspend fun remove(id: String) = dao.remove(id)
}
