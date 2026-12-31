package io.github.inoshmatheesha.melodix.core.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The file came from a newer Melodix than this one. */
class NewerSyncFile : Exception("This file was written by a newer Melodix")

/**
 * The sync file as JSON. The Windows app reads and writes the same (src/sync.rs):
 *
 *     { "format": "melodix-sync", "v": 1,
 *       "device": { "id", "name", "kind": "phone" or "pc", "app" },
 *       "savedAt", "clearedAt", "resetAt",
 *       "songs": { key: { "t": title, "a": [artists], "b": album, "d": ms, "c": cover } },
 *       "liked": { key: [on, at, added] },
 *       "lists": { uid: { "name", "nameAt", "made", "gone", "goneAt", "order": [keys], "orderAt",
 *                         "songs": { key: [on, at] } } },
 *       "plays": [ [key, at, ms] ],
 *       "days": { day: { key: [plays, ms] } } }
 *
 * Keys are "yt:VIDEO", "sc:user/track", or "name:title|artist" for a song without a link.
 */
object SyncJson {

    const val FORMAT = "melodix-sync"
    const val VERSION = 1

    /** Everything in a fixed order, so the same library always gives the same text. */
    fun write(file: DeviceFile, songs: Map<String, SyncSong> = file.library.songs): String = buildJsonObject {
        put("format", FORMAT)
        put("v", VERSION)
        putJsonObject("device") {
            put("id", file.device.id)
            put("name", file.device.name)
            put("kind", file.device.kind)
            put("app", file.device.app)
        }
        put("savedAt", file.savedAt)
        put("clearedAt", file.clearedAt)
        put("resetAt", file.resetAt)
        putJsonObject("songs") {
            for ((key, song) in songs.toSortedMap()) putJsonObject(key) {
                put("t", song.title)
                putJsonArray("a") { song.artists.forEach { add(it) } }
                song.album?.let { put("b", it) }
                if (song.durationMs > 0) put("d", song.durationMs)
                song.cover?.let { put("c", it) }
            }
        }
        putJsonObject("liked") {
            for ((key, mark) in file.library.liked.toSortedMap()) putJsonArray(key) { mark(mark); add(mark.added) }
        }
        putJsonObject("lists") {
            for ((uid, list) in file.library.lists.toSortedMap()) putJsonObject(uid) {
                put("name", list.name)
                put("nameAt", list.nameAt)
                put("made", list.made)
                if (list.goneAt > 0) {
                    put("gone", if (list.gone) 1 else 0)
                    put("goneAt", list.goneAt)
                }
                putJsonArray("order") { list.order.forEach { add(it) } }
                put("orderAt", list.orderAt)
                putJsonObject("songs") {
                    for ((key, mark) in list.songs.toSortedMap()) putJsonArray(key) { mark(mark) }
                }
            }
        }
        putJsonArray("plays") {
            file.plays.forEach { p -> addJsonArray { add(p.key); add(p.at); add(p.listenedMs) } }
        }
        putJsonObject("days") {
            for ((day, stats) in file.days.toSortedMap()) putJsonObject(day.toString()) {
                for ((key, stat) in stats.toSortedMap()) put(key, buildJsonArray { add(stat.plays); add(stat.listenedMs) })
            }
        }
    }.toString()

    private fun JsonArrayBuilder.mark(mark: Mark) {
        add(if (mark.on) 1 else 0)
        add(mark.at)
    }

    /** Reads a device's file. Entries that make no sense are left out; a file that isn't one throws. */
    fun read(text: String): DeviceFile {
        val root = Json.parseToJsonElement(text).jsonObject
        require(root.string("format") == FORMAT) { "not a Melodix sync file" }
        if (root.long("v") > VERSION) throw NewerSyncFile()
        val device = root.obj("device")
        return DeviceFile(
            device = SyncDevice(
                id = requireNotNull(device.string("id")) { "no device id" },
                name = device.string("name").orEmpty(),
                kind = device.string("kind") ?: SyncDevice.PC,
                app = device.string("app").orEmpty(),
            ),
            savedAt = root.long("savedAt"),
            clearedAt = root.long("clearedAt"),
            resetAt = root.long("resetAt"),
            library = Replica(
                songs = root.obj("songs").each { (it as? JsonObject)?.let(::song) },
                liked = root.obj("liked").each(::mark),
                lists = root.obj("lists").each { (it as? JsonObject)?.let(::list) },
            ),
            plays = root.array("plays").mapNotNull { e ->
                val row = e as? JsonArray ?: return@mapNotNull null
                val key = (row.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                SyncPlay(key, row.long(1), row.long(2)).takeIf { it.at > 0 }
            },
            days = root.obj("days").entries.mapNotNull { (day, stats) ->
                val number = day.toIntOrNull() ?: return@mapNotNull null
                number to ((stats as? JsonObject) ?: return@mapNotNull null).each { e ->
                    (e as? JsonArray)?.let { SyncStat(it.long(0).toInt().coerceAtLeast(0), it.long(1).coerceAtLeast(0)) }
                }
            }.toMap(),
        )
    }

    private fun song(o: JsonObject): SyncSong? {
        val title = o.string("t")?.takeIf { it.isNotBlank() } ?: return null
        return SyncSong(
            title = title,
            artists = o.array("a").mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) },
            album = o.string("b"),
            durationMs = o.long("d").coerceAtLeast(0),
            cover = o.string("c"),
        )
    }

    private fun mark(e: JsonElement): Mark? {
        val row = e as? JsonArray ?: return null
        if (row.size < 2) return null
        return Mark(row.long(0) == 1L, row.long(1), if (row.size > 2) row.long(2) else row.long(1))
    }

    private fun list(o: JsonObject) = SyncList(
        name = o.string("name") ?: "Playlist",
        nameAt = o.long("nameAt"),
        made = o.long("made"),
        gone = o.long("gone") == 1L,
        goneAt = o.long("goneAt"),
        order = o.array("order").mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        orderAt = o.long("orderAt"),
        songs = o.obj("songs").each(::mark),
    )

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(key: String) = number(this[key])
    private fun JsonArray.long(i: Int) = number(getOrNull(i))
    private fun number(e: JsonElement?): Long = (e as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.array(key: String) = this[key] as? JsonArray ?: JsonArray(emptyList())
    private fun <T : Any> JsonObject.each(read: (JsonElement) -> T?): Map<String, T> =
        entries.mapNotNull { (key, e) -> read(e)?.let { key to it } }.toMap()
}
