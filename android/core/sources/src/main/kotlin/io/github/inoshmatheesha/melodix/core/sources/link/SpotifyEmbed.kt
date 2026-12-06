package io.github.inoshmatheesha.melodix.core.sources.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** A Spotify playlist as its public page shows it. */
data class SpotifyPage(val name: String, val coverUrl: String?, val songs: List<WantedSong>)

/**
 * Reads Spotify's public playlist page (open.spotify.com/embed/playlist/ID, the small
 * player websites show). Its data sits in a "__NEXT_DATA__" script as JSON. Only that
 * public page is read, with no account; it lists the first 50 to 100 songs.
 */
object SpotifyEmbed {

    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    private val nextData = Regex("""<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)</script>""")

    /** The page's playlist, or null when the page has none (private, removed, or changed). */
    fun parse(html: String): SpotifyPage? {
        val data = nextData.find(html)?.groupValues?.get(1) ?: return null
        val root = runCatching { JSON.parseToJsonElement(data) }.getOrNull() as? JsonObject ?: return null
        val entity = root.at("props", "pageProps", "state", "data", "entity") as? JsonObject ?: return null
        val songs = (entity["trackList"] as? JsonArray).orEmpty().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val title = obj.text("title")?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            WantedSong(
                title = title,
                // "Artist A, Artist B"
                artists = obj.text("subtitle").orEmpty().split(',').map { it.replace(' ', ' ').trim() }.filter { it.isNotEmpty() },
                durationMs = (obj["duration"] as? JsonPrimitive)?.longOrNull ?: 0L,
            )
        }
        val name = entity.text("name") ?: entity.text("title") ?: return null
        val cover = (entity.at("coverArt", "sources") as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.text("url") }
        return SpotifyPage(name.trim(), cover, songs)
    }

    private fun JsonElement.at(vararg path: String): JsonElement? =
        path.fold(this as JsonElement?) { node, key -> (node as? JsonObject)?.get(key) }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
