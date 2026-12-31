package io.github.inoshmatheesha.melodix.core.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SyncRulesTest {

    private val none: (String) -> Boolean = { false }
    private var uid = 0
    private fun song(title: String, artist: String = "A") = SyncSong(title, listOf(artist))

    /** A pretend device: a library the test edits, synced through the real rules. */
    private inner class Device(val name: String, val hides: (String) -> Boolean = none) {
        var base = Replica()
        var aliases = emptyMap<String, String>()

        /** Links the next sync finds for songs known only by name: they count from its end on. */
        var found = emptyMap<String, String>()
        var joined = false
        val songs = HashMap<String, SyncSong>()
        val liked = LinkedHashMap<String, Long>()
        val lists = LinkedHashMap<String, LocalList>()

        fun like(key: String, at: Long = 0, song: SyncSong = song(key)) { songs[key] = song; liked[key] = at }
        fun list(id: String, name: String, vararg keys: String) {
            keys.forEach { songs.putIfAbsent(it, song(it)) }
            lists[id] = LocalList(id, lists[id]?.uid, name, 1, keys.toList())
        }

        fun sync(files: MutableMap<String, Replica>, now: Long) {
            val remote = files.values.fold(Replica(), SyncRules::merge)
            val done = SyncRules.absorb(
                if (joined) base else remote, LocalLibrary(songs, liked.map { LocalLike(it.key, it.value) }, lists.values.toList()),
                aliases, { hides(it) && it !in aliases.values }, !joined, now, { "u${uid++}" },
            )
            aliases = done.aliases + found
            found = emptyMap()
            for ((id, u) in done.uids) lists[id] = lists.getValue(id).copy(uid = u)
            val all = SyncRules.merge(done.library, remote)
            show(all)
            base = all
            joined = true
            files[name] = all
        }

        fun show(all: Replica) {
            val hidden = { k: String -> hides(k) && k !in aliases.values }
            val change = SyncRules.likedChanges(all, liked.map { LocalLike(it.key, it.value) }, aliases, hidden)
            change.remove.forEach(liked::remove)
            change.add.forEach { liked[it.key] = it.added }
            lists.values.removeAll { it.uid != null && all.lists[it.uid]?.alive != true }
            for ((u, l) in all.lists.filterValues { it.alive }) {
                val mine = lists.values.firstOrNull { it.uid == u } ?: LocalList("$name$u", u, l.name, l.made, emptyList()).also { lists[it.id] = it }
                val keys = SyncRules.listChange(l, mine.keys, aliases, hidden) ?: mine.keys
                lists[mine.id] = mine.copy(name = l.name, keys = keys)
            }
        }

        fun shape() = liked.keys.toSet() to lists.values.map { it.name to it.keys }.toSet()
    }

    @Test fun `joining adds both sides and counts shared songs once`() {
        val files = HashMap<String, Replica>()
        val phone = Device("phone").apply { like("yt:a", 50); like("yt:b", 40); list("1", "Gym", "yt:a", "yt:b") }
        val pc = Device("pc").apply { like("yt:b"); like("yt:c"); list("x", "gym ", "yt:c", "yt:a"); list("y", "Rain", "yt:d") }
        phone.sync(files, 100)
        pc.sync(files, 200)
        phone.sync(files, 300)
        assertEquals(setOf("yt:a", "yt:b", "yt:c"), phone.liked.keys)
        assertEquals(phone.shape(), pc.shape())
        assertEquals(listOf("yt:a", "yt:b", "yt:c"), phone.lists.values.first { it.name == "Gym" }.keys)
        assertEquals(2, phone.lists.size)
    }

    @Test fun `joining brings nothing down with it, later removals travel`() {
        val files = HashMap<String, Replica>()
        val phone = Device("phone").apply { like("yt:a"); like("yt:b") }
        phone.sync(files, 100)
        phone.liked.remove("yt:a")
        phone.sync(files, 200)
        // The PC still likes what the phone took out before they met.
        val pc = Device("pc").apply { like("yt:a") }
        pc.sync(files, 300)
        phone.sync(files, 400)
        assertEquals(setOf("yt:a", "yt:b"), phone.liked.keys)
        pc.liked.remove("yt:b")
        pc.sync(files, 500)
        phone.sync(files, 600)
        assertEquals(setOf("yt:a"), phone.liked.keys)
    }

    @Test fun `the same song under two links is one song`() {
        val files = HashMap<String, Replica>()
        val phone = Device("phone").apply { like("yt:a", song = song("Sanda", "Nadee")) }
        val pc = Device("pc").apply { like("yt:z", song = song("sanda ", "nadee")); list("p", "Mine", "yt:z") }
        phone.sync(files, 100)
        pc.sync(files, 200)
        phone.sync(files, 300)
        assertEquals(setOf("yt:a"), phone.liked.keys)
        assertEquals(setOf("yt:z"), pc.liked.keys)
        assertEquals(listOf("yt:a"), phone.lists.values.single().keys)
        // Taking it out on the PC takes it out on the phone.
        pc.liked.clear()
        pc.sync(files, 400)
        phone.sync(files, 500)
        assertTrue(phone.liked.isEmpty())
    }

    @Test fun `songs this app cannot show are not removed`() {
        val files = HashMap<String, Replica>()
        val pc = Device("pc").apply { like("name:x|y"); like("yt:a"); list("p", "Mix", "yt:a", "name:x|y", "yt:b") }
        val phone = Device("phone") { it.startsWith("name:") }
        pc.sync(files, 100)
        phone.sync(files, 200)
        assertEquals(setOf("yt:a"), phone.liked.keys)
        phone.lists.values.single().let { phone.lists[it.id] = it.copy(keys = listOf("yt:b", "yt:a")) }
        phone.sync(files, 300)
        pc.sync(files, 400)
        assertEquals(setOf("name:x|y", "yt:a"), pc.liked.keys)
        assertEquals(listOf("yt:b", "yt:a", "name:x|y"), pc.lists.values.single().keys)
        // Found a link for it: it shows, and removing it now counts.
        phone.found = mapOf("yt:q" to "name:x|y")
        phone.sync(files, 500)
        assertTrue("yt:q" in phone.liked)
        phone.liked.remove("yt:q")
        phone.sync(files, 600)
        pc.sync(files, 700)
        assertEquals(setOf("yt:a"), pc.liked.keys)
    }

    @Test fun `playlists follow renames, order, removals and deletes`() {
        val files = HashMap<String, Replica>()
        val a = Device("a").apply { list("1", "One", "yt:a", "yt:b", "yt:c") }
        val b = Device("b")
        a.sync(files, 100); b.sync(files, 110)
        val bid = b.lists.keys.single()
        a.list("1", "Uno", "yt:c", "yt:a", "yt:b")
        b.list(bid, "One", "yt:a", "yt:b", "yt:d")
        a.sync(files, 200); b.sync(files, 300); a.sync(files, 400)
        assertEquals(a.shape(), b.shape())
        assertEquals("Uno", a.lists.values.single().name)
        assertEquals(setOf("yt:a", "yt:b", "yt:d"), a.lists.values.single().keys.toSet())
        a.lists.clear()
        a.sync(files, 500); b.sync(files, 600)
        assertTrue(b.lists.isEmpty())
    }

    @Test fun `a playlist edited after it was deleted elsewhere comes back`() {
        val files = HashMap<String, Replica>()
        val a = Device("a").apply { list("1", "One", "yt:a") }
        val b = Device("b")
        a.sync(files, 100); b.sync(files, 110)
        a.lists.clear()
        a.sync(files, 200)
        b.lists.keys.single().let { b.list(it, "One", "yt:a", "yt:b") }
        b.sync(files, 300); a.sync(files, 400)
        assertEquals(listOf("yt:a", "yt:b"), a.lists.values.single().keys)
    }

    @Test fun `only this device's own items keep their place`() {
        val got = SyncRules.keepOthers(listOf("c", "a", "d"), listOf("L1", "a", "L2", "c")) { it.startsWith("L") }
        assertEquals(listOf("L1", "c", "a", "L2", "d"), got)
        assertNull(SyncRules.listChange(SyncList("n", 1, 1, order = listOf("a"), songs = mapOf("a" to Mark(true, 1))), listOf("a"), emptyMap(), none))
    }

    /** Random edits on three devices, synced in random order, always end up the same everywhere. */
    @Test fun `devices always agree in the end`() {
        repeat(300) { seed ->
            val r = Random(seed)
            val files = HashMap<String, Replica>()
            val devices = List(3) { n -> Device("d$n") }
            devices.forEach { d ->
                repeat(r.nextInt(5)) { d.like("yt:${r.nextInt(8)}", r.nextLong(100), song("s${r.nextInt(6)}")) }
                if (r.nextBoolean()) d.list("0", "L${r.nextInt(2)}", *Array(r.nextInt(4)) { "yt:$it" })
            }
            var now = 1000L
            repeat(25) {
                now += r.nextInt(20)
                val d = devices[r.nextInt(3)]
                when (r.nextInt(6)) {
                    0 -> d.like("yt:${r.nextInt(8)}", now)
                    1 -> d.liked.keys.randomOrNull(r)?.let(d.liked::remove)
                    2 -> d.lists.keys.randomOrNull(r)?.let { d.list(it, "N${r.nextInt(3)}", *d.lists.getValue(it).keys.shuffled(r).toTypedArray()) }
                    3 -> d.lists.keys.randomOrNull(r)?.let { id -> d.list(id, d.lists.getValue(id).name, *(d.lists.getValue(id).keys + "yt:${r.nextInt(8)}").distinct().toTypedArray()) }
                    4 -> if (r.nextInt(4) == 0) d.lists.keys.randomOrNull(r)?.let(d.lists::remove)
                    else -> d.sync(files, now)
                }
            }
            repeat(2) { devices.forEach { d -> now += 10; d.sync(files, now) } }
            devices.forEach { it.sync(files, now + 10) }
            assertEquals("seed $seed", files["d0"]!!.liked, files["d1"]!!.liked)
            assertEquals("seed $seed", files["d1"]!!.lists, files["d2"]!!.lists)
            assertEquals("seed $seed", files["d0"]!!.lists, files["d1"]!!.lists)
            // And a sync with nothing new changes nothing (so nothing is uploaded again).
            val before = files.toMap()
            devices.forEach { it.sync(files, now + 1000) }
            assertEquals("seed $seed", before, files)
        }
    }

    @Test fun `a reset forgets other devices' days up to it`() {
        val file = DeviceFile(SyncDevice("pc", "PC", "pc"), resetAt = 5, days = mapOf(1 to mapOf("a" to SyncStat(1, 1)), 3 to mapOf("a" to SyncStat(1, 1))))
        assertEquals(setOf(1, 3), SyncRules.daysAfterReset(file, 5) { 2 }.keys)
        assertEquals(setOf(3), SyncRules.daysAfterReset(file, 6) { 2 }.keys)
        assertFalse(SyncList("a", 1, 1, gone = true, goneAt = 2).alive)
    }
}
