package io.github.inoshmatheesha.melodix.core.model

/**
 * One song, wherever it comes from (YouTube Music, SoundCloud, a local file).
 *
 * @property id unique across sources, prefixed with the source: "yt:dQw4w9WgXcQ", "sc:...", "local:42".
 * @property durationMs length in milliseconds, or 0 when unknown.
 * @property artworkUrl cover image (URL or content Uri), or null.
 */
data class Track(
    val id: String,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Long = 0,
    val artworkUrl: String? = null,
) {
    /** Artists joined for display: "Artist A, Artist B". */
    val artistLine: String get() = artists.joinToString(", ")

    /** The source part of [id] ("yt", "sc", ...). */
    val sourceId: String get() = id.substringBefore(':')
}

/** An artist, as found in search results. */
data class Artist(
    val id: String,
    val name: String,
    val artworkUrl: String? = null,
)

/** What kind of [Collection] it is. */
enum class CollectionKind { Album, Playlist }

/**
 * An album or playlist. Its songs are fetched when it is opened or played.
 *
 * @property subtitle artist (albums) or owner (playlists).
 */
data class Collection(
    val id: String,
    val kind: CollectionKind,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val trackCount: Int? = null,
)

/** Search results, grouped like the old app: songs first. */
data class SearchResults(
    val songs: List<Track> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val albums: List<Collection> = emptyList(),
    val playlists: List<Collection> = emptyList(),
) {
    val isEmpty: Boolean get() = songs.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty()
}

/** Streaming quality. High = best audio; DataSaver = smallest that still sounds fine. */
enum class AudioQuality { High, Normal, DataSaver }

/**
 * A playable audio-only stream.
 *
 * @property expiresAtMs when the link stops working (wall clock), or [Long.MAX_VALUE].
 * @property headers HTTP headers the player must send with it (some hosts check the User-Agent).
 */
data class AudioStream(
    val url: String,
    val mimeType: String?,
    val bitrateKbps: Int,
    val expiresAtMs: Long,
    val headers: Map<String, String> = emptyMap(),
)
