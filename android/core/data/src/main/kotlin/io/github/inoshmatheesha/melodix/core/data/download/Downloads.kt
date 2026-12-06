package io.github.inoshmatheesha.melodix.core.data.download

import io.github.inoshmatheesha.melodix.core.data.lyrics.LyricsRepository
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.db.DownloadDao
import io.github.inoshmatheesha.melodix.core.data.db.DownloadEntity
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.Download
import io.github.inoshmatheesha.melodix.core.model.DownloadState
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.model.isLocal
import io.github.inoshmatheesha.melodix.core.sources.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Downloads: songs saved on the phone to play without internet.
 *
 * Each download is a WorkManager job, so it carries on when the app is closed and
 * waits for a connection. The audio is saved in the app's Music folder with its cover
 * next to it; the song's details stay in the database.
 */
@Singleton
class Downloads @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DownloadDao,
    private val resolver: StreamResolver,
    private val client: OkHttpClient,
    private val lyrics: LyricsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Every download, the latest first. */
    val all: Flow<List<Download>> = dao.all().map { rows -> rows.map(::toDownload) }

    /** Downloads by song id: to show a song's download state anywhere. */
    val byTrack: StateFlow<Map<String, Download>> = all
        .map { list -> list.associateBy { it.track.id } }
        .stateIn(scope, SharingStarted.Lazily, emptyMap())

    /** Starts downloading [track] (nothing happens when it is already downloaded). */
    fun download(track: Track) {
        if (track.isLocal) return
        scope.launch {
            val existing = dao.get(track.id)
            if (existing?.state == DownloadState.Done.name && existing.filePath?.let { File(it).exists() } == true) return@launch
            dao.save(
                DownloadEntity(
                    song = SongColumns.of(track),
                    state = DownloadState.Queued.name,
                    progress = 0f,
                    filePath = null,
                    coverPath = null,
                    sizeBytes = 0,
                    savedAt = System.currentTimeMillis(),
                ),
            )
            enqueue(track.id)
        }
    }

    /** Stops [trackId]'s download if it is running, and deletes its files. */
    fun remove(trackId: String) {
        scope.launch {
            WorkManager.getInstance(context).cancelUniqueWork(workName(trackId))
            dao.get(trackId)?.let { row ->
                row.filePath?.let { File(it).delete() }
                row.coverPath?.let { File(it).delete() }
            }
            partFile(trackId).delete()
            dao.remove(trackId)
        }
    }

    private fun enqueue(trackId: String) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_TRACK to trackId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(trackId), ExistingWorkPolicy.KEEP, request)
    }

    /** The download job's work: fetch the link, save the audio and the cover. */
    internal suspend fun run(trackId: String, attempt: Int): ListenableWorker.Result {
        val row = dao.get(trackId) ?: return ListenableWorker.Result.success()
        dao.setProgress(trackId, DownloadState.Running.name, 0f)
        return try {
            val stream = resolver.resolve(trackId, AudioQuality.High)
            val part = partFile(trackId)
            var lastShown = 0f
            val size = ChunkedDownload(client).fetch(stream.url, stream.headers, part) { progress ->
                // A database write per few percent is plenty for the progress ring.
                if (progress >= 0f && progress - lastShown >= 0.03f) {
                    lastShown = progress
                    dao.setProgress(trackId, DownloadState.Running.name, progress)
                }
            }
            val file = File(musicDir(), "${fileName(trackId)}.${extensionFor(stream.mimeType)}")
            file.delete()
            if (!part.renameTo(file)) throw java.io.IOException("Could not save ${file.name}")
            val cover = saveCover(row.song.artworkUrl, trackId)
            dao.finish(trackId, file.path, cover?.path, size)
            // The words too, so the song has its lyrics offline.
            lyrics.prefetch(row.song.toTrack())
            ListenableWorker.Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Download of $trackId failed (attempt ${attempt + 1})", e)
            // The link may have expired: fetch a fresh one next time.
            resolver.invalidate(trackId)
            if (attempt < MAX_RETRIES) {
                dao.setProgress(trackId, DownloadState.Queued.name, 0f)
                ListenableWorker.Result.retry()
            } else {
                dao.setProgress(trackId, DownloadState.Failed.name, 0f)
                ListenableWorker.Result.failure()
            }
        }
    }

    /** The cover, saved for offline use. Best effort: a song without it still plays. */
    private suspend fun saveCover(url: String?, trackId: String): File? = withContext(Dispatchers.IO) {
        if (url == null || !url.startsWith("http")) return@withContext null
        runCatching {
            val file = File(musicDir(), "covers/${fileName(trackId)}.jpg")
            file.parentFile?.mkdirs()
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                file.outputStream().use { response.body.byteStream().copyTo(it) }
            }
            file
        }.getOrNull()
    }

    private fun toDownload(row: DownloadEntity): Download {
        val cover = row.coverPath?.let(::File)?.takeIf { it.exists() }?.let { Uri.fromFile(it).toString() }
        val track = row.song.toTrack().let { if (cover != null) it.copy(artworkUrl = cover) else it }
        return Download(
            track = track,
            state = runCatching { DownloadState.valueOf(row.state) }.getOrDefault(DownloadState.Failed),
            progress = row.progress,
            sizeBytes = row.sizeBytes,
            filePath = row.filePath,
        )
    }

    private fun musicDir(): File =
        (context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "music")).apply { mkdirs() }

    private fun partFile(trackId: String) = File(musicDir(), "${fileName(trackId)}.part")

    companion object {
        private const val TAG = "MelodixDownloads"
        const val WORK_TAG = "melodix-download"
        private const val MAX_RETRIES = 2

        private fun workName(trackId: String) = "download:$trackId"

        /** A safe file name for a song id ("yt:abc" → "yt_abc"). */
        internal fun fileName(trackId: String): String = trackId.replace(Regex("[^A-Za-z0-9._-]"), "_")

        /** The file extension for an audio type. */
        internal fun extensionFor(mimeType: String?): String = when {
            mimeType == null -> "audio"
            "mp4" in mimeType || "m4a" in mimeType || "aac" in mimeType -> "m4a"
            "webm" in mimeType -> "webm"
            "mpeg" in mimeType || "mp3" in mimeType -> "mp3"
            "ogg" in mimeType || "opus" in mimeType -> "opus"
            else -> "audio"
        }
    }
}
