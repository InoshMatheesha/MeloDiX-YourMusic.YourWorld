package io.github.inoshmatheesha.melodix.core.sources.skip

import android.util.Log
import io.github.inoshmatheesha.melodix.core.sources.youtube.YouTubeMusicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A part of a music video that is not the song: a story intro, a skit, talking at the end.
 * Times in ms. [videoMs] is the video's length when the part was marked (0 = unknown).
 */
data class NonMusicPart(val startMs: Long, val endMs: Long, val videoMs: Long = 0)

/**
 * The non-music parts of YouTube music videos, as SponsorBlock's users marked them
 * (category "music_offtopic"), so "Song only" can skip them. The same lookup as the
 * desktop app: only the first 4 characters of the video id's SHA-256 leave the phone,
 * and the answer lists every video with that prefix.
 *
 * Never throws: no answer (offline, server down) means nothing gets skipped.
 * Answers, including "none", are kept in memory, so each song is asked about once.
 */
@Singleton
class NonMusicParts @Inject constructor(client: OkHttpClient) {

    // Short connect and read limits: an address that hangs (an IPv6 route that connects but
    // never finishes the TLS handshake, seen on Android 9) fails fast, so the next address
    // is tried within the call's own limit.
    private val http = client.newBuilder()
        .connectTimeout(STEP_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(STEP_TIMEOUT_S, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    private val known = object : LinkedHashMap<String, List<NonMusicPart>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<NonMusicPart>>?) = size > MAX_KNOWN
    }

    /** True for the songs this can know about (YouTube videos). */
    fun covers(trackId: String): Boolean = trackId.startsWith("${YouTubeMusicSource.ID}:")

    /** The parts already known for [trackId], or null when it was not looked up yet. */
    fun cached(trackId: String): List<NonMusicPart>? = synchronized(known) { known[trackId] }

    /** The non-music parts of [trackId] (empty when there are none, or no answer). */
    suspend fun lookUp(trackId: String): List<NonMusicPart> {
        if (!covers(trackId)) return emptyList()
        cached(trackId)?.let { return it }
        val videoId = trackId.removePrefix("${YouTubeMusicSource.ID}:")
        val parts = try {
            withContext(Dispatchers.IO) { fetch(videoId) } ?: return emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "No answer for $videoId: ${e.message}")
            return emptyList()
        }
        synchronized(known) { known[trackId] = parts }
        return parts
    }

    /** Null when the server gave no usable answer (not cached, so it is asked again later). */
    private fun fetch(videoId: String): List<NonMusicPart>? {
        val url = "$API/${hashPrefix(videoId)}".toHttpUrl().newBuilder()
            .addQueryParameter("categories", """["music_offtopic"]""")
            .addQueryParameter("actionTypes", """["skip"]""")
            .build()
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            // 404: no video with this prefix has any marked part.
            if (response.code == 404) return emptyList()
            if (!response.isSuccessful) return null
            return parse(response.body.string(), videoId)
        }
    }

    companion object {
        private const val TAG = "MelodixSongOnly"
        private const val API = "https://sponsor.ajay.app/api/skipSegments"
        private const val STEP_TIMEOUT_S = 2L
        private const val CALL_TIMEOUT_S = 8L
        private const val MAX_KNOWN = 300

        /** Parts shorter than this are noise. */
        private const val MIN_PART_MS = 1_000L

        /** Parts closer than this are joined into one. */
        private const val JOIN_GAP_MS = 500L

        /** Parts voted down this far are not trusted (the desktop app uses the same line). */
        private const val MIN_VOTES = -1

        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** The first 4 hex characters of the SHA-256 of [videoId]. */
        fun hashPrefix(videoId: String): String =
            MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(4)

        /**
         * [videoId]'s parts in a SponsorBlock answer: trusted ones only, sorted, and
         * overlapping or touching parts joined.
         */
        fun parse(body: String, videoId: String): List<NonMusicPart> {
            val videos = JSON.parseToJsonElement(body) as? JsonArray ?: return emptyList()
            val raw = videos
                .mapNotNull { it as? JsonObject }
                .filter { it["videoID"]?.jsonPrimitive?.contentOrNull == videoId }
                .flatMap { it["segments"]?.jsonArray.orEmpty() }
                .mapNotNull { element ->
                    val segment = element as? JsonObject ?: return@mapNotNull null
                    val votes = segment["votes"]?.jsonPrimitive?.intOrNull ?: 0
                    if (votes < MIN_VOTES) return@mapNotNull null
                    val times = segment["segment"]?.jsonArray ?: return@mapNotNull null
                    val start = times.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    val end = times.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    val video = segment["videoDuration"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    NonMusicPart((start * 1000).toLong(), (end * 1000).toLong(), (video * 1000).toLong())
                }
                .filter { it.endMs - it.startMs >= MIN_PART_MS }
                .sortedBy { it.startMs }
            val joined = ArrayList<NonMusicPart>()
            for (part in raw) {
                val last = joined.lastOrNull()
                if (last != null && part.startMs <= last.endMs + JOIN_GAP_MS) {
                    joined[joined.size - 1] = last.copy(endMs = maxOf(last.endMs, part.endMs))
                } else {
                    joined += part
                }
            }
            return joined
        }
    }
}
