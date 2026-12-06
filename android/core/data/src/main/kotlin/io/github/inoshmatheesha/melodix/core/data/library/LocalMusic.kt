package io.github.inoshmatheesha.melodix.core.data.library

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.model.LOCAL_PREFIX
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Music saved on the phone, read from Android's media library (MediaStore). Nothing
 * is copied: the songs play straight from their files.
 */
@Singleton
class LocalMusic @Inject constructor(@ApplicationContext private val context: Context) {

    /** The permission that lets the app see the phone's music. */
    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Every song on the phone (no ringtones or voice notes), sorted by title. Empty without the permission. */
    suspend fun scan(): List<Track> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
        )
        val where = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        val tracks = ArrayList<Track>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            columns,
            where,
            arrayOf(MIN_LENGTH_MS.toString()),
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        )?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val title = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artist = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val album = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val duration = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (cursor.moveToNext()) {
                tracks += Track(
                    id = LOCAL_PREFIX + cursor.getLong(id),
                    title = cursor.getString(title).orEmpty().ifBlank { "Unknown song" },
                    artists = listOfNotNull(cleanTag(cursor.getString(artist))),
                    album = cleanTag(cursor.getString(album)),
                    durationMs = cursor.getLong(duration),
                    // The song's own address: its cover is read from inside the file.
                    artworkUrl = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(id)).toString(),
                )
            }
        }
        tracks
    }

    private companion object {
        /** Shorter files are sounds, not songs. */
        const val MIN_LENGTH_MS = 30_000L

        /** MediaStore writes "<unknown>" when a file has no tag. */
        fun cleanTag(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" }
    }
}
