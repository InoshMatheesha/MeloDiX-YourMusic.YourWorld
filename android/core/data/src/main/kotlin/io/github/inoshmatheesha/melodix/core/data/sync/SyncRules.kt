package io.github.inoshmatheesha.melodix.core.data.sync

/** The library after taking in this device's own changes. */
data class Absorbed(
    val library: Replica,
    /** This app's key of a song to the shared key it stands for, where the two differ. */
    val aliases: Map<String, String>,
    /** Playlists that got (or found) their shared id: id in this app to shared id. */
    val uids: Map<String, String>,
)

/** What to change in this app's liked songs to match the shared library. */
data class LikedChanges(val add: List<LocalLike>, val remove: List<String>) {
    val isEmpty get() = add.isEmpty() && remove.isEmpty()
}

/**
 * How libraries join. The Windows app has the same rules (src/sync.rs), and both are
 * checked against the same example files, so every device ends up with the same library.
 *
 * - Every entry carries the time it last changed, and the latest change wins.
 * - Joining (the first sync) only ever adds.
 * - After that, what disappeared here since the last sync was removed here, and that is shared.
 */
object SyncRules {

    // ---------- joining what two devices have ----------

    fun merge(a: Replica, b: Replica) = Replica(
        songs = b.songs + a.songs,
        liked = join(a.liked, b.liked, ::newer),
        lists = join(a.lists, b.lists, ::merge),
    )

    private fun newer(a: Mark, b: Mark): Mark = when {
        a.at != b.at -> if (a.at > b.at) a else b
        a.on != b.on -> if (a.on) a else b
        else -> if (a.added >= b.added) a else b
    }

    private fun merge(a: SyncList, b: SyncList): SyncList {
        val name = if (a.nameAt != b.nameAt) (if (a.nameAt > b.nameAt) a else b) else (if (a.name >= b.name) a else b)
        val gone = if (a.goneAt != b.goneAt) (if (a.goneAt > b.goneAt) a else b) else (if (!a.gone) a else b)
        val order = when {
            a.orderAt != b.orderAt -> if (a.orderAt > b.orderAt) a else b
            else -> if (a.order.joinToString("\n") >= b.order.joinToString("\n")) a else b
        }
        return SyncList(
            name = name.name, nameAt = name.nameAt, made = minOf(a.made, b.made),
            gone = gone.gone, goneAt = gone.goneAt,
            order = order.order, orderAt = order.orderAt,
            songs = join(a.songs, b.songs, ::newer),
        )
    }

    private fun <T> join(a: Map<String, T>, b: Map<String, T>, pick: (T, T) -> T): Map<String, T> {
        val out = LinkedHashMap(a)
        for ((key, theirs) in b) out[key] = out[key]?.let { pick(it, theirs) } ?: theirs
        return out
    }

    // ---------- this device's own changes ----------

    /**
     * Takes this device's changes into [base] (what it had after its last sync, or, when
     * [joining], what the other devices have). [hidden] keys are songs this app could not
     * show, so their absence here means nothing.
     */
    fun absorb(
        base: Replica,
        local: LocalLibrary,
        aliases: Map<String, String>,
        hidden: (String) -> Boolean,
        joining: Boolean,
        now: Long,
        newUid: () -> String,
    ): Absorbed {
        val names = LinkedHashMap(aliases)
        val uids = LinkedHashMap<String, String>()
        val songs = LinkedHashMap(base.songs)

        fun take(marks: Map<String, Mark>, keys: List<LocalLike>): Map<String, Mark> {
            val out = LinkedHashMap(marks)
            val here = keys.mapTo(HashSet()) { it.key }
            val on = marks.filterValues { it.on }.keys
            val byName = if (joining) on.filter { it !in here }.sortedDescending().associateBy { songs[it]?.nameKey } else emptyMap()
            for (like in keys) {
                if (like.key in on || names[like.key] in on) continue
                // The same song under another link: it counts once.
                val twin = local.songs[like.key]?.let { byName[it.nameKey] }
                if (twin != null && like.key !in names) {
                    names[like.key] = twin
                    continue
                }
                val key = names[like.key] ?: like.key
                out[key] = Mark(true, stamp(now, out[key]?.at), like.added)
            }
            if (!joining) {
                val back = reverse(names)
                for (key in on) {
                    if (hidden(key) || key in here || back[key].orEmpty().any { it in here }) continue
                    out[key] = Mark(false, stamp(now, marks.getValue(key).at), marks.getValue(key).added)
                }
            }
            return out
        }

        val liked = take(base.liked, local.liked)

        val lists = LinkedHashMap(base.lists)
        val taken = local.lists.mapNotNullTo(HashSet()) { it.uid }
        for (mine in local.lists) {
            val linked = mine.uid?.takeIf { lists[it]?.alive == true }
            val uid = linked ?: if (joining) {
                lists.entries.filter { (id, l) -> l.alive && id !in taken && sameName(l.name, mine.name) }.minOfOrNull { it.key }
            } else {
                null
            }
            val shared = uid?.let(lists::get)
            val keys = mine.keys.distinct().map { LocalLike(it, now) }
            if (shared == null) {
                // A playlist the others don't know (or one they deleted, brought back by joining).
                val id = mine.uid?.takeIf { it !in lists } ?: newUid()
                val order = mine.keys.map { names[it] ?: it }.distinct()
                lists[id] = SyncList(mine.name, now, mine.made, order = order, orderAt = now, songs = order.associateWith { Mark(true, now) })
                uids[mine.id] = id
                taken += id
                continue
            }
            taken += uid
            if (uid != mine.uid) uids[mine.id] = uid
            val marks = take(shared.songs, keys)
            var next = shared.copy(songs = marks)
            if (joining) {
                val added = marks.keys.filter { marks.getValue(it).on && shared.songs[it]?.on != true }.toSet()
                if (added.isNotEmpty()) {
                    val extra = mine.keys.map { names[it] ?: it }.filter { it in added }.distinct()
                    next = next.copy(order = shared.ordered + extra, orderAt = stamp(now, shared.orderAt))
                }
            } else {
                if (mine.name != shared.name) next = next.copy(name = mine.name, nameAt = stamp(now, shared.nameAt))
                if (canon(mine.keys, names) != shown(shared, mine.keys, names, hidden)) {
                    next = next.copy(order = reorder(next, mine.keys, names, hidden), orderAt = stamp(now, shared.orderAt))
                }
            }
            lists[uid] = next
        }
        if (!joining) {
            for ((uid, list) in base.lists) {
                if (list.alive && uid !in taken) {
                    lists[uid] = list.copy(gone = true, goneAt = stamp(now, maxOf(list.lastEdit, list.goneAt)))
                }
            }
        }
        val used = HashSet(liked.keys).apply { lists.values.forEach { addAll(it.songs.keys) } }
        for ((key, song) in local.songs) (names[key] ?: key).let { if (it in used && it !in songs) songs[it] = song }
        return Absorbed(Replica(songs, liked, lists), names, uids)
    }

    /** Later than what it replaces, even if this device's clock is behind. */
    private fun stamp(now: Long, before: Long?): Long = maxOf(now, (before ?: 0) + 1)

    private fun sameName(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    private fun reverse(aliases: Map<String, String>): Map<String, List<String>> =
        aliases.entries.sortedBy { it.key }.groupBy({ it.value }, { it.key })

    // ---------- what this app should show ----------

    /** What to add and remove so this app's liked songs match [library]. */
    fun likedChanges(library: Replica, local: List<LocalLike>, aliases: Map<String, String>, hidden: (String) -> Boolean): LikedChanges {
        val back = reverse(aliases)
        val here = local.mapTo(HashSet()) { it.key }
        val add = library.liked.filter { (key, mark) ->
            mark.on && !hidden(key) && key !in here && back[key].orEmpty().none { it in here }
        }.map { (key, mark) -> LocalLike(back[key]?.first() ?: key, mark.added) }.distinctBy { it.key }.sortedWith(compareByDescending<LocalLike> { it.added }.thenBy { it.key })
        val remove = local.map { it.key }.filter { library.liked[it]?.on != true && aliases[it]?.let { k -> library.liked[k]?.on } != true }
        return LikedChanges(add, remove)
    }

    /**
     * The songs playlist [list] should have here, in order, in this app's own keys; null
     * when the playlist is already right ([current] is what it has now).
     */
    fun listChange(list: SyncList, current: List<String>, aliases: Map<String, String>, hidden: (String) -> Boolean): List<String>? {
        val want = shown(list, current, aliases, hidden)
        return want.takeIf { it != canon(current, aliases) }
    }

    /** Puts items only this device has ([isOther]) back next to the song they were after. */
    fun <T> keepOthers(want: List<T>, current: List<T>, isOther: (T) -> Boolean): List<T> {
        val out = want.toMutableList()
        current.forEachIndexed { i, item ->
            if (isOther(item)) {
                val after = current.subList(0, i).lastOrNull { it in out }
                out.add(if (after == null) 0 else out.lastIndexOf(after) + 1, item)
            }
        }
        return out
    }

    /** [keys] with a song that is here under two links counted once. */
    private fun canon(keys: List<String>, aliases: Map<String, String>): List<String> {
        val here = keys.toHashSet()
        return keys.map { key -> aliases[key]?.takeIf { it in here } ?: key }.distinct()
    }

    private fun shown(list: SyncList, current: List<String>, aliases: Map<String, String>, hidden: (String) -> Boolean): List<String> {
        val back = reverse(aliases)
        val here = current.toHashSet()
        return list.ordered.filterNot(hidden).map { key ->
            if (key in here) key else back[key]?.let { mine -> mine.firstOrNull { it in here } ?: mine.first() } ?: key
        }.distinct()
    }

    /** This device's order in shared keys, with the songs it could not show kept in their places. */
    private fun reorder(list: SyncList, keys: List<String>, aliases: Map<String, String>, hidden: (String) -> Boolean): List<String> {
        val back = reverse(aliases)
        val before = list.ordered
        val here = keys.toHashSet()
        val slot = before.filterNot(hidden).groupBy { key -> if (key in here) key else back[key]?.firstOrNull { it in here } ?: key }
        val mine = canon(keys, aliases).flatMap { slot[it].orEmpty() }.distinct()
        return keepOthers(mine, before, hidden)
    }

    // ---------- listening ----------

    /** Another device's days that still count: a reset forgets every day up to and including its own. */
    fun daysAfterReset(file: DeviceFile, resetAt: Long, dayOf: (Long) -> Int): Map<Int, Map<String, SyncStat>> =
        if (file.resetAt >= resetAt) file.days else dayOf(resetAt).let { reset -> file.days.filterKeys { it > reset } }
}
