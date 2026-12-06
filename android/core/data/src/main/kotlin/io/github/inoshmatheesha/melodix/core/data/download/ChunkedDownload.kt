package io.github.inoshmatheesha.melodix.core.data.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Downloads a file in pieces ("Range" requests of [chunkBytes]), the way the old app
 * and NewPipe do: music hosts slow down one long request, but not several short ones.
 * If the server ignores Range and sends the whole file, that works too.
 */
internal class ChunkedDownload(
    private val client: OkHttpClient,
    private val chunkBytes: Long = DEFAULT_CHUNK,
) {
    /**
     * Saves [url] into [into] (overwritten) and returns its size in bytes.
     * [onProgress] gets 0..1 after each piece (or -1 while the size is unknown).
     */
    suspend fun fetch(
        url: String,
        headers: Map<String, String>,
        into: File,
        onProgress: suspend (Float) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        into.parentFile?.mkdirs()
        var written = 0L
        var total = -1L
        into.outputStream().buffered(BUFFER).use { out ->
            while (true) {
                coroutineContext.ensureActive()
                val end = written + chunkBytes - 1
                val request = Request.Builder()
                    .url(url)
                    .apply { headers.forEach { (name, value) -> header(name, value) } }
                    .header("Range", "bytes=$written-$end")
                    .build()
                val wholeFile = client.newCall(request).execute().use { response ->
                    when (response.code) {
                        206 -> {
                            if (total < 0) total = totalOf(response.header("Content-Range")) ?: -1
                            written += response.body.byteStream().copyTo(out, BUFFER)
                            false
                        }
                        // Range not supported: this one answer is the whole file.
                        200 -> {
                            written += response.body.byteStream().copyTo(out, BUFFER)
                            true
                        }
                        // Asked past the end (the size was a multiple of a piece): done.
                        416 -> true
                        else -> throw IOException("HTTP ${response.code} while downloading")
                    }
                }
                val done = wholeFile || (total in 0..written) || (total < 0 && written % chunkBytes != 0L)
                onProgress(if (total > 0) (written.toFloat() / total).coerceIn(0f, 1f) else -1f)
                if (done) break
            }
        }
        if (written == 0L) throw IOException("Empty download")
        written
    }

    companion object {
        const val DEFAULT_CHUNK = 2L * 1024 * 1024
        private const val BUFFER = 64 * 1024

        /** The full size from "bytes 0-1023/4567", or null when it is "*" or missing. */
        fun totalOf(contentRange: String?): Long? =
            contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
    }
}
