package io.github.inoshmatheesha.melodix.core.data.importer

import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** A song's Wrapped totals, for the export. [lastPlayed] is wall-clock ms. */
data class ExportStat(val track: Track, val plays: Int, val listenedMs: Long, val lastPlayed: Long)

/**
 * "Export your music": liked songs, playlists, history and Wrapped stats in one file.
 * It is the same kind of file Melodix on a computer exports, so "Import from a file"
 * reads it back (on a new phone, or after a reset).
 */
@Singleton
class LibraryExport @Inject constructor(private val db: MelodixDatabase) {

    /** The export file's text. */
    suspend fun json(zone: ZoneId = ZoneId.systemDefault()): String = withContext(Dispatchers.IO) {
        val liked = db.liked().all().first().map { it.song.toTrack() to it.likedAt }
        val playlists = db.playlists().rows().first().map { row ->
            row.name to db.playlists().tracks(row.id).first().map { it.song.toTrack() }
        }
        val history = db.plays().recent(MAX_HISTORY).first().map { play ->
            Track(
                id = play.trackId,
                title = play.title,
                artists = play.artists.split(io.github.inoshmatheesha.melodix.core.data.db.ARTIST_SEPARATOR).filter { it.isNotBlank() },
                album = play.album,
                durationMs = play.durationMs,
                artworkUrl = play.artworkUrl,
            ) to play.playedAt
        }
        val stats = db.dailyStats().totals(Int.MIN_VALUE, Int.MAX_VALUE).first().map { total ->
            // Stats are kept per day: the export says noon of the last day the song was heard.
            val last = LocalDate.ofEpochDay(total.lastDay.toLong()).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            ExportStat(total.song.toTrack(), total.plays, total.listenedMs, last)
        }
        ExportWriter.write(liked, playlists, history, stats, System.currentTimeMillis()).toString()
    }

    private companion object {
        const val MAX_HISTORY = 100_000
    }
}

/** Writes the export in the format [ExportParser] reads (the old app's song objects). */
object ExportWriter {

    fun write(
        liked: List<Pair<Track, Long>>,
        playlists: List<Pair<String, List<Track>>>,
        history: List<Pair<Track, Long>>,
        stats: List<ExportStat>,
        now: Long,
    ): JsonObject = buildJsonObject {
        put("format", ExportParser.FORMAT)
        put("version", 1)
        put("exportedAt", now)
        put("app", "Melodix for Android")
        putJsonArray("liked") { liked.forEach { (track, at) -> add(song(track) { put("addedAt", at) }) } }
        putJsonArray("playlists") {
            playlists.forEach { (name, tracks) ->
                addJsonObject {
                    put("name", name)
                    put("tracks", buildJsonArray { tracks.forEach { add(song(it)) } })
                }
            }
        }
        putJsonArray("history") { history.forEach { (track, at) -> add(song(track) { put("playedAt", at) }) } }
        putJsonArray("stats") {
            stats.forEach { stat ->
                addJsonObject {
                    put("title", stat.track.title)
                    put("artist", stat.track.artists.joinToString(", "))
                    put("thumbnail", stat.track.artworkUrl.orEmpty())
                    put("platform", platform(stat.track))
                    put("id", sourceId(stat.track))
                    put("url", url(stat.track))
                    put("plays", stat.plays)
                    put("seconds", stat.listenedMs / 1000.0)
                    put("lastPlayed", stat.lastPlayed)
                }
            }
        }
    }

    /** A song as the old app wrote it. The phone's own files are marked "local", without their path. */
    private fun song(track: Track, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("id", sourceId(track))
        put("title", track.title)
        put("artist", track.artists.joinToString(", "))
        put("album", track.album.orEmpty())
        put("duration", track.durationMs / 1000)
        put("thumbnail", track.artworkUrl?.takeIf { it.startsWith("https://") }.orEmpty())
        put("platform", platform(track))
        put("url", url(track))
        extra()
    }

    private fun platform(track: Track): String = when (track.id.substringBefore(':')) {
        "yt" -> "youtube"
        "sc" -> "soundcloud"
        else -> "local"
    }

    private fun sourceId(track: Track): String = when (platform(track)) {
        "youtube" -> track.id.removePrefix("yt:")
        "soundcloud" -> track.id
        else -> ""
    }

    private fun url(track: Track): String = when (platform(track)) {
        "youtube" -> "https://www.youtube.com/watch?v=" + track.id.removePrefix("yt:")
        "soundcloud" -> "https://soundcloud.com/" + track.id.removePrefix("sc:")
        else -> ""
    }
}
