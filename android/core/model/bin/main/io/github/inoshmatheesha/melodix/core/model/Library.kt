package io.github.inoshmatheesha.melodix.core.model

/**
 * One of your playlists, as the Playlists page lists it.
 *
 * @property covers up to four covers of its first songs (for the 2×2 collage).
 */
data class Playlist(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val covers: List<String>,
    val updatedAt: Long,
)

/** Where a download is. */
enum class DownloadState { Queued, Running, Done, Failed }

/**
 * A song saved (or being saved) on the phone, to play without internet.
 *
 * @property progress 0..1 while [DownloadState.Running].
 * @property filePath the audio file, once [DownloadState.Done].
 */
data class Download(
    val track: Track,
    val state: DownloadState,
    val progress: Float = 0f,
    val sizeBytes: Long = 0,
    val filePath: String? = null,
)

/**
 * Songs the phone can play without the music sources: downloads and local files.
 * The player asks it first; null means "stream it".
 */
fun interface OfflineAudio {
    /** A file:// or content:// URI for [trackId], or null. Fast: no disk or network. */
    fun uriFor(trackId: String): String?
}

/** Ids of songs that live on the phone (MediaStore) start with this. */
const val LOCAL_PREFIX = "local:"

/** Whether [Track.id] is a song from the phone's own music. */
val Track.isLocal: Boolean get() = id.startsWith(LOCAL_PREFIX)
