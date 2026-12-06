package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore

/**
 * Covers of the phone's own songs. Each local song's cover is its address in
 * MediaStore (content://media/external/audio/media/<id>), and the picture comes from
 * inside the file. Android's per-album cover is not used: songs that share an album
 * name (all the old app's downloads are in "Melodix") would all get the same one.
 */
object LocalCover {

    private val AUDIO = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    /** Whether [uri] is a phone song (so its cover is inside the file). */
    fun isLocalSong(uri: Uri): Boolean =
        uri.scheme == AUDIO.scheme && uri.authority == AUDIO.authority &&
            uri.path.orEmpty().startsWith(AUDIO.path.orEmpty() + "/")

    /** The picture stored in the song file, or null when it has none. Slow: not on the main thread. */
    fun embeddedPicture(context: Context, uri: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.embeddedPicture
        } catch (_: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }
}
