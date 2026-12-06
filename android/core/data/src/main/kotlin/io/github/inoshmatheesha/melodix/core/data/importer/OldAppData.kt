package io.github.inoshmatheesha.melodix.core.data.importer

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistLinkSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Moving up from the old Melodix on the same phone.
 *
 * This app has the old app's id and signing key, so Android installs it as an update
 * and keeps the old app's files. On the first start after that update this:
 *  1. reads the old app's saved data (files/Data/storage.json) and imports the liked
 *     songs, playlists, history and Wrapped stats, like "Import from a file" does
 *     (songs the old app had no link for yet are found on YouTube Music);
 *  2. keeps that small file as old-melodix-storage.json, just in case;
 *  3. deletes what only the old app used: its Node, Python and ffmpeg runtime, its
 *     WebView data and its song cache. That is often hundreds of MB.
 *
 * Songs the old app copied into its own folder (Data/imported) are left where they are.
 * Nothing happens on a phone that never had the old app.
 */
@Singleton
class OldAppData @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: OldMelodixImport,
    private val songs: PlaylistLinkSource,
) {
    /** What was brought over, or null when there was no old app data (or it had nothing). */
    suspend fun bringOver(): ImportResult? = withContext(Dispatchers.IO) {
        val store = File(context.filesDir, "Data/storage.json")
        if (!store.exists()) return@withContext null
        val parsed = runCatching { ExportParser.parseOldStorage(store.readText(), store.lastModified()) }
            .onFailure { Log.w(TAG, "The old app's data could not be read", it) }
            .getOrNull()
        // If the import itself fails (a full disk, say), the file stays and the next start tries again.
        val result = if (parsed != null && !parsed.isEmpty) {
            // Chart and mix songs had no link yet: find them on YouTube Music first.
            val found = ExportParser.resolvePending(parsed, songs::find)
            if (parsed.pending > 0 && found.unreached == parsed.pending) {
                // Not one could be looked up: the phone is offline. Try again on the next start
                // rather than leave those songs behind.
                cleanUp()
                return@withContext null
            }
            importer.import(found)
        } else {
            null
        }
        store.renameTo(File(context.filesDir, KEPT_COPY))
        cleanUp()
        result
    }

    private fun cleanUp() {
        val files = context.filesDir
        val oldOnly = listOf(
            File(files, "node"), // the Node.js backend
            File(files, "config"), // its settings file
            File(files, "Data/bin"), // yt-dlp
            File(files, "Data/tracks"), // its song cache
            File(files, "Data/thumbnails"),
            File(files, "Data/lyrics"),
            File(context.noBackupFilesDir, "packages"), // Python and ffmpeg
            File(context.dataDir, "app_webview"), // the WebView's own data
        )
        for (dir in oldOnly) {
            if (dir.exists() && !dir.deleteRecursively()) Log.w(TAG, "Could not remove ${dir.name}")
        }
        File(files, "Data").takeIf { it.list().isNullOrEmpty() }?.delete()
    }

    private companion object {
        const val TAG = "MelodixOldApp"
        const val KEPT_COPY = "old-melodix-storage.json"
    }
}
