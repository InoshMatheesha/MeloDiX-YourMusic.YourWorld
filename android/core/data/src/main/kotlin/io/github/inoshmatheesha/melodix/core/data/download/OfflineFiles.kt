package io.github.inoshmatheesha.melodix.core.data.download

import android.net.Uri
import io.github.inoshmatheesha.melodix.core.data.db.DownloadDao
import io.github.inoshmatheesha.melodix.core.model.LOCAL_PREFIX
import io.github.inoshmatheesha.melodix.core.model.OfflineAudio
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells the player which songs are on the phone: the phone's own music (by its
 * MediaStore id) and finished downloads. Those play from the file, with no internet.
 */
@Singleton
class OfflineFiles @Inject constructor(private val dao: DownloadDao) : OfflineAudio {

    /** Called by the player on its loading thread (never the main thread): a database read is fine. */
    override fun uriFor(trackId: String): String? {
        if (trackId.startsWith(LOCAL_PREFIX)) {
            return "content://media/external/audio/media/" + trackId.removePrefix(LOCAL_PREFIX)
        }
        val file = dao.doneFile(trackId)?.let(::File)?.takeIf { it.exists() } ?: return null
        return Uri.fromFile(file).toString()
    }
}
