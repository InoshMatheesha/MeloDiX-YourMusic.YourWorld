package io.github.inoshmatheesha.melodix.core.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * The phone and the Windows app must join libraries in exactly the same way. This test and
 * src/sync.rs both read src/test/resources/sync/examples.json: what goes in, and what has to
 * come out. After a wanted change of the rules, MELODIX_WRITE_EXAMPLES=1 writes it again.
 */
class SharedExamplesTest {

    private val file = File("src/test/resources/sync/examples.json")

    @Test fun `both apps join libraries the same way`() {
        val made = JsonArray(List(60, ::example))
        if (System.getenv("MELODIX_WRITE_EXAMPLES") != null) {
            file.parentFile.mkdirs()
            file.writeText(made.joinToString(",\n", "[\n", "\n]\n"))
        }
        val kept = Json.parseToJsonElement(file.readText()).jsonArray
        assertEquals(made.size, kept.size)
        kept.zip(made).forEachIndexed { i, (a, b) -> assertEquals("example $i", a, b) }
    }

    /** One made-up sync: three libraries in, everything the rules say about them out. */
    private fun example(seed: Int): JsonObject {
        val r = Random(seed)
        val joining = seed % 3 == 0
        val hides = seed % 2 == 0
        val a = replica(r)
        val b = replica(r)
        val songs = (0..9).associate { "yt:$it" to song(r.nextInt(8)) }
        val aliases = if (seed % 4 == 1) mapOf("yt:8" to "name:n1|x", "yt:9" to "yt:2") else emptyMap()
        fun hidden(names: Map<String, String>) = { key: String -> hides && key.startsWith("name:") && key !in names.values }
        val liked = keys(r).mapIndexed { i, key -> LocalLike(key, 500L - i) }
        val uids = a.lists.keys.toList()
        val lists = List(r.nextInt(4)) { i ->
            LocalList("$i", uids.getOrNull(i).takeIf { !joining || r.nextBoolean() }, "L${r.nextInt(3)}", 7L + i, keys(r))
        }
        var next = 0
        val local = LocalLibrary(songs, liked, lists)
        val got = SyncRules.absorb(a, local, aliases, hidden(aliases), joining, 60) { "new${next++}" }
        val all = SyncRules.merge(got.library, b)
        val change = SyncRules.likedChanges(all, liked, got.aliases, hidden(got.aliases))
        val shown = all.lists.filterValues { it.alive }.toSortedMap().mapValues { (uid, l) ->
            val current = lists.firstOrNull { (got.uids[it.id] ?: it.uid) == uid }?.keys.orEmpty()
            SyncRules.listChange(l, current, got.aliases, hidden(got.aliases)) ?: current
        }
        fun texts(list: List<String>) = JsonArray(list.map(::JsonPrimitive))
        fun texts(map: Map<String, String>) = JsonObject(map.toSortedMap().mapValues { JsonPrimitive(it.value) })
        return JsonObject(
            linkedMapOf(
                "joining" to JsonPrimitive(joining), "hides" to JsonPrimitive(hides),
                "a" to json(a), "b" to json(b), "aliases" to texts(aliases),
                "songs" to json(Replica(songs = songs)).jsonObject.getValue("songs"),
                "liked" to JsonArray(liked.map { JsonArray(listOf(JsonPrimitive(it.key), JsonPrimitive(it.added))) }),
                "lists" to JsonArray(
                    lists.map {
                        JsonObject(linkedMapOf("id" to JsonPrimitive(it.id), "uid" to JsonPrimitive(it.uid.orEmpty()), "name" to JsonPrimitive(it.name), "made" to JsonPrimitive(it.made), "keys" to texts(it.keys)))
                    },
                ),
                "absorbed" to json(got.library), "absorbedAliases" to texts(got.aliases), "uids" to texts(got.uids),
                "merged" to json(all),
                "like" to JsonArray(change.add.map { JsonArray(listOf(JsonPrimitive(it.key), JsonPrimitive(it.added))) }),
                "unlike" to texts(change.remove),
                "shown" to JsonObject(shown.mapValues { texts(it.value) }),
            ),
        )
    }

    private fun json(library: Replica): JsonElement {
        val all = Json.parseToJsonElement(SyncJson.write(DeviceFile(SyncDevice("x", "", "pc"), library = library))).jsonObject
        return JsonObject(listOf("songs", "liked", "lists").associateWith(all::getValue))
    }

    private fun song(n: Int) = SyncSong("N$n", listOf("X"), "Album".takeIf { n % 2 == 0 }, n * 1000L, null)

    private fun keys(r: Random) = List(r.nextInt(6)) { "yt:${r.nextInt(10)}" }.distinct()

    private fun replica(r: Random): Replica {
        val known = (0..7).associate { "yt:$it" to song(it) } + mapOf("name:n1|x" to song(1), "name:n9|x" to song(9))
        fun mark() = Mark(r.nextInt(3) > 0, r.nextLong(1, 100), r.nextLong(1, 100))
        fun some() = known.keys.filter { r.nextBoolean() }
        return Replica(
            songs = known,
            liked = some().associateWith { mark() },
            lists = listOf("u1", "u2", "u3").filter { r.nextInt(3) > 0 }.associateWith {
                val inside = some().associateWith { mark().let { m -> m.copy(added = m.at) } }
                val gone = r.nextInt(4) == 0
                SyncList(
                    "L${r.nextInt(3)}", r.nextLong(1, 100), r.nextLong(1, 50), gone, if (gone || r.nextInt(5) == 0) r.nextLong(1, 100) else 0,
                    inside.keys.shuffled(r).dropLast(r.nextInt(2)), r.nextLong(1, 100), inside,
                )
            },
        )
    }
}
