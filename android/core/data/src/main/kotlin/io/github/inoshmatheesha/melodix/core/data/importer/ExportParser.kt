package io.github.inoshmatheesha.melodix.core.data.importer

import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import io.github.inoshmatheesha.melodix.core.sources.link.WantedSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull

/** A liked song, with when it was liked (if the old app knew). */
data class ImportedLike(val track: Track, val likedAt: Long?)

data class ImportedPlaylist(val name: String, val tracks: List<Track>)

/** A song from the old history, with when it was played. */
data class ImportedPlay(val track: Track, val playedAt: Long)

/** A song's Wrapped totals in the old app ([lastPlayed]: when it was last heard, wall clock). */
data class ImportedStat(val track: Track, val plays: Int, val listenedMs: Long, val lastPlayed: Long)

/**
 * What an old Melodix export holds, in the new app's terms.
 *
 * @property fileKey the same for the same file, so its plays are never added twice.
 * @property skipped songs that cannot come along (the phone's own files from the old
 * app, or, after [ExportParser.resolvePending], songs not found on YouTube Music).
 */
data class ParsedExport(
    val fileKey: String,
    val liked: List<ImportedLike>,
    val playlists: List<ImportedPlaylist>,
    val history: List<ImportedPlay>,
    val stats: List<ImportedStat>,
    val skipped: Int,
    /** Songs [ExportParser.resolvePending] could not look up (no internet): left out, counted in [skipped] too. */
    val unreached: Int = 0,
) {
    val isEmpty: Boolean get() = liked.isEmpty() && playlists.isEmpty() && history.isEmpty() && stats.isEmpty()

    /** Every song in the file, in liked, playlist, history and stats order. */
    internal val allTracks: List<Track>
        get() = liked.map { it.track } + playlists.flatMap { it.tracks } + history.map { it.track } + stats.map { it.track }

    /** Songs the old app had no link for yet (from charts and mixes): found on YouTube Music when importing. */
    val pending: Int get() = allTracks.filter { ExportParser.isPending(it) }.distinctBy { it.id }.size
}

/** The file is not a Melodix export. */
class NotAnExportException(message: String) : IllegalArgumentException(message)

/**
 * Reads the file Melodix on a computer makes with "Export for Android":
 *
 * ```
 * { "format": "melodix-export", "version": 1, "exportedAt": 1765000000000,
 *   "liked": [track], "playlists": [{ "name": "...", "tracks": [track] }],
 *   "history": [track + "playedAt"],
 *   "stats": [{ "title", "artist", "thumbnail", "platform", "plays", "seconds", "lastPlayed" }] }
 * ```
 * where a track is the old app's own song object (id, title, artist, album, duration
 * in seconds, thumbnail, platform, url, addedAt). Unknown fields are ignored, and a
 * song that cannot be matched to YouTube or SoundCloud is counted in [ParsedExport.skipped].
 */
object ExportParser {

    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): ParsedExport {
        val root = runCatching { JSON.parseToJsonElement(text.trim().removePrefix("﻿")) }.getOrNull() as? JsonObject
            ?: throw NotAnExportException("Not JSON")
        return parse(root)
    }

    /**
     * Reads the old Melodix app's own saved data on this phone (files/Data/storage.json)
     * as if it were an export. That file is the old app's settings store: each key holds
     * a JSON text, and the keys below are the ones its export used. [savedAt] is when the
     * file was last written (it stands in for the export time).
     */
    fun parseOldStorage(text: String, savedAt: Long): ParsedExport {
        val store = runCatching { JSON.parseToJsonElement(text.trim()) }.getOrNull() as? JsonObject
            ?: throw NotAnExportException("Not JSON")
        fun value(key: String): JsonElement? = (store[key] as? JsonPrimitive)?.contentOrNull
            ?.let { runCatching { JSON.parseToJsonElement(it) }.getOrNull() }
        val root = buildJsonObject {
            put("format", FORMAT)
            put("exportedAt", savedAt)
            put("liked", value(OLD_LIKED) as? JsonArray ?: JsonArray(emptyList()))
            put("playlists", value(OLD_PLAYLISTS) as? JsonArray ?: JsonArray(emptyList()))
            put("history", value(OLD_HISTORY) as? JsonArray ?: JsonArray(emptyList()))
            // The stats are kept by song ("title|artist" -> totals); only the totals matter.
            put("stats", JsonArray((value(OLD_STATS) as? JsonObject)?.values?.toList().orEmpty()))
        }
        return parse(root)
    }

    private fun parse(root: JsonObject): ParsedExport {
        val format = root.string("format")
        val looksRight = format == FORMAT || root.containsKey("liked") || root.containsKey("playlists") ||
            root.containsKey("favorites") || root.containsKey("history")
        if (!looksRight) throw NotAnExportException("Not a Melodix export")

        var skipped = 0
        fun track(element: JsonElement?): Track? = (element as? JsonObject)?.let(::toTrack).also { if (it == null) skipped++ }

        val likedArray = root.array("liked") ?: root.array("favorites")
        val liked = likedArray.orEmpty().mapNotNull { e -> track(e)?.let { ImportedLike(it, (e as JsonObject).long("addedAt")) } }
            .distinctBy { it.track.id }

        val playlists = root.array("playlists").orEmpty().mapNotNull { e ->
            val obj = e as? JsonObject ?: return@mapNotNull null
            val name = obj.string("name")?.trim().orEmpty().ifEmpty { "Playlist" }
            ImportedPlaylist(name, obj.array("tracks").orEmpty().mapNotNull(::track).distinctBy { it.id })
        }

        val history = root.array("history").orEmpty().mapNotNull { e ->
            val t = track(e) ?: return@mapNotNull null
            val at = (e as JsonObject).long("playedAt") ?: return@mapNotNull null
            ImportedPlay(t, at)
        }

        // Stats only have a title and artist: find the song among the others first.
        val known = HashMap<String, Track>()
        (liked.map { it.track } + playlists.flatMap { it.tracks } + history.map { it.track }).forEach {
            known.putIfAbsent(nameKey(it.title, it.artists.joinToString(", ")), it)
        }
        val exportedAt = root.long("exportedAt") ?: 0L
        val stats = root.array("stats").orEmpty().mapNotNull { e ->
            val obj = e as? JsonObject ?: return@mapNotNull null
            val title = obj.string("title")?.trim().orEmpty()
            val artist = cleanArtist(obj.string("artist").orEmpty())
            val t = known[nameKey(title, artist)] ?: toTrack(obj)
            if (t == null) {
                skipped++
                return@mapNotNull null
            }
            val plays = (obj.long("plays") ?: obj.long("count") ?: 0L).toInt()
            val seconds = obj.double("seconds") ?: 0.0
            if (plays <= 0 && seconds <= 0) return@mapNotNull null
            val last = obj.long("lastPlayed") ?: obj.long("firstPlayed") ?: exportedAt
            ImportedStat(t, plays.coerceAtLeast(0), (seconds * 1000).toLong().coerceAtLeast(0), last)
        }

        return ParsedExport(
            fileKey = "melodix-export:$exportedAt:${liked.size}:${playlists.size}:${history.size}:${stats.size}",
            liked = liked,
            playlists = playlists,
            history = history,
            stats = stats,
            skipped = skipped,
        )
    }

    /** An old app song as a new app [Track], or null when it cannot be played here. */
    internal fun toTrack(obj: JsonObject): Track? {
        val title = obj.string("title")?.trim().orEmpty()
        if (title.isEmpty()) return null
        val platform = obj.string("platform")?.lowercase().orEmpty()
        val url = obj.string("url") ?: obj.string("permalink_url") ?: obj.string("webpage_url")
        val thumb = obj.string("thumbnail") ?: obj.string("cover")
        // The phone's own files stay on the phone they were on.
        if (platform == "local" || platform == "file" || obj.string("path") != null || obj.string("filePath") != null) return null
        val artistText = obj.string("artist") ?: obj.string("uploader").orEmpty()
        val id = when {
            platform.contains("soundcloud") || url?.contains("soundcloud.com/") == true ->
                url?.let(::soundCloudPath)?.let { "sc:$it" }
            else -> youTubeId(obj, url, thumb)?.let { "yt:$it" }
        }
            // Chart and mix songs had no link yet (the old app looked them up when played):
            // they are found on YouTube Music when importing, see resolvePending.
            ?: (PENDING + nameKey(title, cleanArtist(artistText)))
        val artworkUrl = thumb?.takeIf { it.startsWith("https://") }
            ?: id.takeIf { it.startsWith("yt:") }?.let { "https://i.ytimg.com/vi/${it.removePrefix("yt:")}/hqdefault.jpg" }
        val artist = cleanArtist(obj.string("artist") ?: obj.string("uploader").orEmpty())
        return Track(
            id = id,
            title = title,
            artists = artist.split(", ").map { it.trim() }.filter { it.isNotEmpty() },
            album = obj.string("album")?.takeIf { it.isNotBlank() },
            durationMs = durationMs(obj["duration"]),
            artworkUrl = artworkUrl,
        )
    }

    private fun youTubeId(obj: JsonObject, url: String?, thumb: String?): String? {
        // "it-12345678" (a chart song) is 11 characters too, but it is not a YouTube id.
        obj.string("id")?.takeIf { VIDEO_ID.matches(it) && !NOT_YOUTUBE.containsMatchIn(it) }?.let { return it }
        obj.string("videoId")?.takeIf { VIDEO_ID.matches(it) }?.let { return it }
        url?.let { u -> URL_ID.find(u)?.groupValues?.get(1) }?.let { return it }
        thumb?.let { t -> THUMB_ID.find(t)?.groupValues?.get(1) }?.let { return it }
        return null
    }

    /** "https://soundcloud.com/user/track?x" -> "user/track". */
    private fun soundCloudPath(url: String): String? {
        val path = url.substringAfter("soundcloud.com/", "").substringBefore('?').substringBefore('#').trim('/')
        return path.takeIf { it.count { c -> c == '/' } == 1 && !it.contains("/sets") }
    }

    /** Seconds as a number, "215", or "3:35". */
    private fun durationMs(element: JsonElement?): Long {
        val text = (element as? JsonPrimitive)?.contentOrNull?.trim() ?: return 0
        if (text.contains(':')) {
            return text.split(':').fold(0L) { acc, part -> acc * 60 + (part.toLongOrNull() ?: 0) } * 1000
        }
        return ((text.toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(0)
    }

    private fun cleanArtist(artist: String) = artist.trim().removeSuffix(" - Topic").trim()

    private fun nameKey(title: String, artist: String) = "${title.trim().lowercase()}|${artist.trim().lowercase()}"

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

    private fun JsonObject.long(key: String): Long? {
        val p = this[key] as? JsonPrimitive ?: return null
        return p.contentOrNull?.toDoubleOrNull()?.toLong()
            // ISO dates ("2026-12-01T10:00:00.000Z") from older exports.
            ?: p.contentOrNull?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
    }

    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()

    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

    const val FORMAT = "melodix-export"

    /** The id of a song still to be found on YouTube Music ("want:title|artist"). */
    private const val PENDING = "want:"

    /** Ids the old app made up for chart, import and mix songs. */
    private val NOT_YOUTUBE = Regex("""^(?:cand|dz|it|sp|ym)[_-]""", RegexOption.IGNORE_CASE)

    /** True for a song that still has to be found on YouTube Music. */
    fun isPending(track: Track): Boolean = track.id.startsWith(PENDING)

    /**
     * Finds the songs the old app had no link for on YouTube Music, with [find]
     * (originals only). Songs not found are left out and counted in skipped;
     * songs whose lookup failed are also counted in unreached.
     * [onProgress] gets (looked up, to look up).
     */
    suspend fun resolvePending(
        parsed: ParsedExport,
        find: suspend (WantedSong) -> Track?,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ParsedExport {
        val pending = parsed.allTracks.filter(::isPending).distinctBy { it.id }
        if (pending.isEmpty()) return parsed
        val found = HashMap<String, Track?>()
        var failed = 0
        var done = 0
        coroutineScope {
            pending.chunked(LOOKUPS_AT_ONCE).forEach { batch ->
                batch.map { t -> async { t.id to runCatching { find(WantedSong(t.title, t.artists, t.durationMs)) } } }
                    .awaitAll()
                    .forEach { (id, lookup) ->
                        lookup.exceptionOrNull()?.let { if (it is CancellationException) throw it else failed++ }
                        found[id] = lookup.getOrNull()
                    }
                done += batch.size
                onProgress(done, pending.size)
            }
        }
        fun swap(t: Track): Track? = if (isPending(t)) found[t.id] else t
        return parsed.copy(
            liked = parsed.liked.mapNotNull { like -> swap(like.track)?.let { like.copy(track = it) } }.distinctBy { it.track.id },
            playlists = parsed.playlists.map { p -> p.copy(tracks = p.tracks.mapNotNull(::swap).distinctBy { it.id }) },
            history = parsed.history.mapNotNull { play -> swap(play.track)?.let { play.copy(track = it) } },
            stats = parsed.stats.mapNotNull { stat -> swap(stat.track)?.let { stat.copy(track = it) } },
            skipped = parsed.skipped + found.count { it.value == null },
            unreached = failed,
        )
    }

    private const val LOOKUPS_AT_ONCE = 4

    // Where the old app kept each list in its settings store.
    private const val OLD_LIKED = "devsize_favorites"
    private const val OLD_PLAYLISTS = "devsize_playlists"
    private const val OLD_HISTORY = "devsize_history"
    private const val OLD_STATS = "moodex_play_stats"
    private val VIDEO_ID = Regex("""^[\w-]{11}$""")
    private val URL_ID = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/embed/)([\w-]{11})""")
    private val THUMB_ID = Regex("""/vi(?:_webp)?/([\w-]{11})/""")
}
