package io.github.inoshmatheesha.melodix.core.data.storage

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.db.LyricsDao
import io.github.inoshmatheesha.melodix.core.sources.StreamResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings' "Clear cache": the things the app keeps only to be faster, which it can
 * fetch again. Your library, downloads, history and stats are never touched.
 */
@Singleton
class CacheCleaner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val resolver: StreamResolver,
    private val lyrics: LyricsDao,
) {
    /** Bytes the cache takes now: covers, web answers and downloaded updates. */
    suspend fun size(): Long = withContext(Dispatchers.IO) {
        CACHE_DIRS.sumOf { sizeOf(File(context.cacheDir, it)) }
    }

    /**
     * Clears the web cache, saved stream links, downloaded updates and saved lyrics
     * (except those of downloaded songs, which must work offline). Covers are cleared
     * by the caller through the image loader, which owns that folder.
     */
    suspend fun clear() = withContext(Dispatchers.IO) {
        runCatching { client.cache?.evictAll() }
        resolver.clear()
        File(context.cacheDir, UPDATES).listFiles()?.forEach { it.delete() }
        lyrics.clearAllButDownloaded()
    }

    private fun sizeOf(file: File): Long = when {
        !file.exists() -> 0
        file.isFile -> file.length()
        else -> file.listFiles()?.sumOf(::sizeOf) ?: 0
    }

    private companion object {
        const val UPDATES = "updates"
        /** Covers (Coil), web answers (OkHttp), downloaded updates. */
        val CACHE_DIRS = listOf("covers", "http", UPDATES)
    }
}
