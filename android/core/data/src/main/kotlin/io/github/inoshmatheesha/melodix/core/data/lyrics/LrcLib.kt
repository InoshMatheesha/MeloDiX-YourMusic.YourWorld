package io.github.inoshmatheesha.melodix.core.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** One song on LRCLIB. */
@Serializable
internal data class LrcLibSong(
    val trackName: String? = null,
    val artistName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
)

/**
 * LRCLIB (lrclib.net), a free and open lyrics library: the only place lyrics come
 * from. First an exact look-up by title, artist and length; if that finds nothing,
 * a search, from which the best match is picked.
 */
internal class LrcLib(
    client: OkHttpClient,
    private val base: HttpUrl = "https://lrclib.net/".toHttpUrl(),
) {
    // Lyrics are not worth a long wait: give up after a few seconds.
    private val client = client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    /** The best lyrics for the song, or null when LRCLIB has none. Throws IOException when offline. */
    suspend fun find(title: String, artist: String, durationMs: Long): LrcLibSong? = withContext(Dispatchers.IO) {
        val cleanTitle = LyricsQuery.title(title, artist)
        val cleanArtist = LyricsQuery.artist(artist)
        val seconds = (durationMs / 1000).takeIf { it > 0 }

        get(cleanTitle, cleanArtist, seconds)?.takeIf { it.hasSomething() }?.let { return@withContext it }
        val found = search(cleanTitle, cleanArtist) +
            LyricsQuery.bareTitle(title, artist).takeIf { it != cleanTitle }?.let { search(it, cleanArtist) }.orEmpty()
        pick(found, durationMs)
    }

    private fun get(title: String, artist: String, seconds: Long?): LrcLibSong? {
        val url = base.newBuilder().addPathSegments("api/get")
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
            .apply { if (seconds != null) addQueryParameter("duration", seconds.toString()) }
            .build()
        val body = call(url) ?: return null
        return json.decodeFromString(LrcLibSong.serializer(), body)
    }

    private fun search(title: String, artist: String): List<LrcLibSong> {
        val url = base.newBuilder().addPathSegments("api/search")
            .addQueryParameter("track_name", title)
            .apply { if (artist.isNotEmpty()) addQueryParameter("artist_name", artist) }
            .build()
        val body = call(url) ?: return emptyList()
        return json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(LrcLibSong.serializer()), body)
    }

    /** The body of a 200 answer, null for "not found". Other answers are errors. */
    private fun call(url: HttpUrl): String? {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            return when {
                response.isSuccessful -> response.body.string()
                response.code == 404 || response.code == 400 -> null
                else -> throw IOException("LRCLIB answered ${response.code}")
            }
        }
    }

    companion object {
        /** LRCLIB asks apps to say who they are. */
        const val USER_AGENT = "Melodix (https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld)"

        /** Songs further than this from the song's length are a different version. */
        const val MAX_LENGTH_GAP_MS = 8_000L

        /**
         * The best of [found]: about the same length as the song (when it is known),
         * with synced lyrics if any has them, then the closest in length.
         */
        internal fun pick(found: List<LrcLibSong>, durationMs: Long): LrcLibSong? {
            fun gap(song: LrcLibSong): Long =
                if (durationMs <= 0 || song.duration == null) 0 else abs((song.duration * 1000).toLong() - durationMs)
            return found
                .filter { it.hasSomething() && gap(it) <= MAX_LENGTH_GAP_MS }
                .sortedWith(compareBy<LrcLibSong> { if (it.syncedLyrics.isNullOrBlank()) 1 else 0 }.thenBy { gap(it) })
                .firstOrNull()
        }

        private fun LrcLibSong.hasSomething() = instrumental || !syncedLyrics.isNullOrBlank() || !plainLyrics.isNullOrBlank()
    }
}
