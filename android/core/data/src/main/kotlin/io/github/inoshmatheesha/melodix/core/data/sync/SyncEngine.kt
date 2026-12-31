package io.github.inoshmatheesha.melodix.core.data.sync

import android.util.Log
import androidx.room.withTransaction
import io.github.inoshmatheesha.melodix.core.data.db.LikedEntity
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.db.OtherStatEntity
import io.github.inoshmatheesha.melodix.core.data.db.PlayEntity
import io.github.inoshmatheesha.melodix.core.data.db.PlaylistEntity
import io.github.inoshmatheesha.melodix.core.data.db.PlaylistTrackEntity
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedStats
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.link.WantedSong
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Another device deleted the synced data: this one stops syncing and keeps its music. */
class SyncedDataGone : Exception()

/** What the first sync brought together, for its little show. */
data class JoinReport(
    val likedHere: Int,
    val likedThere: Int,
    val likedNow: Int,
    val listsNow: Int,
    /** The kinds of the devices that were there already; empty when this is the first one. */
    val others: List<String>,
) {
    val likedOnBoth: Int get() = (likedHere + likedThere - likedNow).coerceAtLeast(0)
}

/**
 * One sync: read what the other devices put in the folder, join it with this phone's
 * library ([SyncRules]), and put this phone's own file back if anything changed.
 * Only one runs at a time (see CloudSync).
 */
class SyncEngine(
    private val db: MelodixDatabase,
    private val store: SyncStore,
    private val drive: DriveApi,
    private val device: (id: String) -> SyncDevice,
    /** Finds a song without a link on YouTube Music (null: no good match; throws without a connection). */
    private val find: suspend (WantedSong) -> Track?,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val dao = db.sync()

    /** Returns what the first sync joined; null for every later one. */
    suspend fun sync(): JoinReport? {
        val state = store.get()
        val joining = !state.joined
        val entries = drive.list().filter { NAME.matches(it.name) }
        val ownName = "device-${state.deviceId}.json.gz"
        val own = entries.filter { it.name == ownName }.maxByOrNull { it.modifiedAt }
        if (!joining && state.ownFile != null && own == null) throw SyncedDataGone()

        // The others' files that changed since last time (all of them, and an old one of ours, the first time).
        var newer = false
        val files = LinkedHashMap<DriveEntry, DeviceFile>()
        for (entry in entries) {
            if (entry.name == ownName) {
                if (!joining || entry.id != own?.id) continue
            } else if (state.seen.values.any { it.fileId == entry.id && it.md5 == entry.md5 && entry.md5.isNotEmpty() }) {
                continue
            }
            try {
                files[entry] = SyncJson.read(drive.read(entry.id))
            } catch (e: NewerSyncFile) {
                newer = true
            } catch (e: SyncException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A broken file: that device will write a good one.
                Log.w(TAG, "Skipped ${entry.name}", e)
            }
        }
        val others = files.filterValues { it.device.id != state.deviceId }
        val remote = files.values.map { it.library }.fold(Replica(), SyncRules::merge)
        val base = if (joining) remote else store.library()

        val (found, missing) = findLinks(SyncRules.merge(base, remote), others.values, state)
        val clearedAt = maxOf(state.clearedAt, files.values.maxOfOrNull { it.clearedAt } ?: 0)
        val resetAt = maxOf(state.resetAt, files.values.maxOfOrNull { it.resetAt } ?: 0)

        var report: JoinReport? = null
        lateinit var library: Replica
        lateinit var aliases: Map<String, String>
        db.withTransaction {
            val local = read()
            // A big library that is suddenly all gone was lost (a damaged database), not taken out
            // song by song: it comes back from the others instead of being removed everywhere.
            val lost = !joining && local.liked.isEmpty() && local.lists.isEmpty() && base.likedOn.size + base.lists.values.count { it.alive } >= LOST
            // What was hidden until now can't have been removed here; links found just now come after.
            val was = hidden(state.aliases)
            val mine = SyncRules.absorb(base, local, state.aliases, was, joining || lost, now()) { UUID.randomUUID().toString().take(13).replace("-", "") }
            for ((id, uid) in mine.uids) dao.setUid(id.toLong(), uid)
            library = SyncRules.merge(mine.library, remote)
            aliases = mine.aliases + found.filterKeys { it !in mine.aliases }
            show(library, aliases)
            history(others.values, state.clearedAt, clearedAt, aliases)
            stats(others.values, entries, state, resetAt, joining, aliases)
            if (joining) {
                report = JoinReport(
                    likedHere = local.liked.size,
                    likedThere = remote.likedOn.size,
                    likedNow = library.likedOn.size,
                    listsNow = library.lists.values.count { it.alive },
                    others = others.values.map { it.device.kind },
                )
            }
        }
        store.saveLibrary(library)
        val fileIds = entries.mapTo(HashSet()) { it.id }
        val after = store.update { s ->
            s.copy(
                joined = true,
                aliases = aliases,
                missing = missing,
                clearedAt = maxOf(s.clearedAt, clearedAt),
                resetAt = maxOf(s.resetAt, resetAt),
                seen = s.seen.filterValues { it.fileId in fileIds } +
                    others.map { (e, f) -> f.device.id to SeenDevice(e.id, e.md5, f.device.name, f.device.kind, f.savedAt) },
            )
        }

        put(after, library, own, ownName)
        for (extra in entries) if (extra.name == ownName && extra.id != own?.id) drive.delete(extra.id)
        if (newer) throw SyncException(SyncProblem.NewerApp)
        return report
    }

    /** Uploads this phone's file, if it is different from the last one. */
    private suspend fun put(state: SyncState, library: Replica, own: DriveEntry?, name: String) {
        val songs = LinkedHashMap<String, SyncSong>()
        val used = HashSet(library.liked.keys).apply { library.lists.values.forEach { addAll(it.songs.keys) } }
        library.songs.filterTo(songs) { it.key in used }
        fun shared(song: SongColumns): String? = key(song.trackId)?.let { state.aliases[it] ?: it }?.also { songs.putIfAbsent(it, details(song)) }
        val plays = dao.ownPlays(PLAYS_SHARED).mapNotNull { p ->
            shared(SongColumns(p.trackId, p.title, p.artists, p.album, p.durationMs, p.artworkUrl))?.let { SyncPlay(it, p.playedAt, p.listenedMs) }
        }
        val file = DeviceFile(
            device = device(state.deviceId), clearedAt = state.clearedAt, resetAt = state.resetAt,
            library = library, plays = plays, days = ownDays(::shared),
        )
        val hash = sha256(SyncJson.write(file, songs))
        if (own != null && hash == state.uploaded) {
            store.update { it.copy(ownFile = own.id, lastSync = now()) }
            return
        }
        val id = drive.write(own?.id, name, SyncJson.write(file.copy(savedAt = now()), songs))
        store.update { it.copy(ownFile = id, uploaded = hash, lastSync = now()) }
    }

    /** Signed out: Wrapped counts this phone only again. */
    suspend fun forgetOthers() = dao.keepOthers(emptyList())

    // ---------- this phone's library ----------

    private suspend fun read(): LocalLibrary {
        val songs = HashMap<String, SyncSong>()
        fun take(song: SongColumns) = key(song.trackId)?.also { songs.putIfAbsent(it, details(song)) }
        val liked = dao.liked().mapNotNull { row -> take(row.song)?.let { LocalLike(it, row.likedAt) } }
        val tracks = dao.playlistTracks().groupBy { it.playlistId }
        val lists = dao.playlists().map { p ->
            LocalList(p.id.toString(), p.uid, p.name, p.createdAt, tracks[p.id].orEmpty().mapNotNull { take(it.song) })
        }
        return LocalLibrary(songs, liked, lists)
    }

    /** Changes only what is different, so nothing on screen flickers. */
    private suspend fun show(library: Replica, aliases: Map<String, String>) {
        val hidden = hidden(aliases)
        fun columns(id: String): SongColumns? = (library.songs[id] ?: aliases[id]?.let(library.songs::get))?.let { columns(id, it) }

        val liked = dao.liked().mapNotNull { row -> key(row.song.trackId)?.let { LocalLike(it, row.likedAt) } }
        val changes = SyncRules.likedChanges(library, liked, aliases, hidden)
        changes.remove.chunked(CHUNK).forEach { dao.unlike(it) }
        dao.like(changes.add.mapNotNull { like -> columns(like.key)?.let { LikedEntity(it, like.added) } })

        val tracks = dao.playlistTracks().groupBy { it.playlistId }
        val rows = dao.playlists()
        for (row in rows) if (row.uid != null && library.lists[row.uid]?.alive != true) {
            dao.clearPlaylist(row.id)
            dao.deletePlaylist(row.id)
        }
        val byUid = rows.filter { it.uid != null }.associateBy { it.uid }
        for ((uid, list) in library.lists) {
            if (!list.alive) continue
            val row = byUid[uid]
            val id = row?.id ?: dao.create(PlaylistEntity(name = list.name, createdAt = list.made, updatedAt = list.lastEdit, uid = uid))
            val current = tracks[id].orEmpty()
            val want = SyncRules.listChange(list, current.mapNotNull { key(it.song.trackId) }, aliases, hidden)
            if (row != null && (want != null || row.name != list.name)) dao.update(id, list.name, maxOf(row.updatedAt, list.lastEdit))
            if (want == null) continue
            val here = current.associateBy { it.song.trackId }
            val order = SyncRules.keepOthers(want, current.map { it.song.trackId }) { key(it) == null }
            dao.clearPlaylist(id)
            dao.fill(
                order.mapNotNull { track -> here[track] ?: columns(track)?.let { PlaylistTrackEntity(id, it, 0, list.songs[track]?.at ?: list.lastEdit) } }
                    .mapIndexed { i, track -> track.copy(position = i) },
            )
        }
    }

    private suspend fun history(others: Collection<DeviceFile>, knew: Long, clearedAt: Long, aliases: Map<String, String>) {
        if (clearedAt > knew) dao.clearPlays(clearedAt)
        val back = aliases.entries.associate { it.value to it.key }
        val new = ArrayList<PlayEntity>()
        for (file in others) for (play in file.plays) {
            val id = back[play.key] ?: play.key.takeIf { key(it) != null } ?: continue
            if (play.at <= clearedAt || dao.hasPlay(id, play.at)) continue
            val song = file.library.songs[play.key] ?: continue
            val c = columns(id, song)
            new += PlayEntity(0, id, c.title, c.artists, c.album, c.durationMs, c.artworkUrl, play.at, play.listenedMs, file.device.id)
        }
        dao.addPlays(new)
    }

    private suspend fun stats(
        others: Collection<DeviceFile>,
        entries: List<DriveEntry>,
        state: SyncState,
        resetAt: Long,
        joining: Boolean,
        aliases: Map<String, String>,
    ) {
        if (resetAt > state.resetAt) {
            dao.clearOwnStats(day(resetAt))
            dao.clearOtherStats(day(resetAt))
        }
        if (joining) dropCopies(others)
        // A device whose file is gone from the folder no longer counts.
        val ids = entries.mapTo(HashSet()) { it.id }
        dao.keepOthers(others.map { it.device.id } + state.seen.filterValues { it.fileId in ids }.keys)
        val back = aliases.entries.associate { it.value to it.key }
        for (file in others) {
            dao.clearOther(file.device.id)
            val rows = SyncRules.daysAfterReset(file, resetAt, ::day).flatMap { (day, stats) ->
                stats.mapNotNull { (key, stat) ->
                    val song = file.library.songs[key] ?: return@mapNotNull null
                    OtherStatEntity(file.device.id, day, columns(back[key] ?: key, song), stat.plays, stat.listenedMs)
                }
            }
            rows.chunked(CHUNK).forEach { dao.addOther(it) }
        }
    }

    /**
     * A phone set up from another one's backup starts with that phone's listening in its
     * database. Totals that are the same to the millisecond are that phone's, not ours:
     * they are dropped here, or they would count twice.
     */
    private suspend fun dropCopies(others: Collection<DeviceFile>) {
        val mine = ownDays { key(it.trackId) }
        for (file in others) for ((day, stats) in file.days) for ((key, stat) in stats) {
            if (stat.listenedMs > 0 && mine[day]?.get(key) == stat) {
                val month = LocalDate.ofEpochDay(day.toLong())
                val whole = month.dayOfMonth == 1 && month.withDayOfMonth(1) != today().withDayOfMonth(1)
                dao.dropOwnStat(key, day, if (whole) month.plusMonths(1).toEpochDay().toInt() - 1 else day)
            }
        }
    }

    /** This phone's listening: this month day by day, and each month before it as one day (its first). */
    private suspend fun ownDays(key: (SongColumns) -> String?): Map<Int, Map<String, SyncStat>> {
        val month = today().withDayOfMonth(1).toEpochDay().toInt()
        val out = HashMap<Int, HashMap<String, SyncStat>>()
        for (row in dao.ownStats()) {
            val song = key(row.song) ?: continue
            val day = if (row.day >= month) row.day else LocalDate.ofEpochDay(row.day.toLong()).withDayOfMonth(1).toEpochDay().toInt()
            out.getOrPut(day) { HashMap() }.merge(song, SyncStat(row.plays, row.listenedMs)) { a, b ->
                SyncStat(a.plays + b.plays, a.listenedMs + b.listenedMs)
            }
        }
        return out
    }

    // ---------- songs without a link ----------

    /**
     * The PC can keep a song it only knows by name. Here a song needs a link, so it is
     * looked up on YouTube Music. A few at a time; the rest follow with the next syncs.
     */
    private suspend fun findLinks(library: Replica, others: Collection<DeviceFile>, state: SyncState): Pair<Map<String, String>, Map<String, Long>> {
        val known = state.aliases.values.toHashSet()
        val again = now() - LOOK_AGAIN_MS
        val songs = HashMap<String, SyncSong>()
        fun want(key: String, song: SyncSong?) {
            if (key.startsWith(BY_NAME) && key !in known && (state.missing[key] ?: 0) < again && song != null) songs.putIfAbsent(key, song)
        }
        library.likedOn.forEach { want(it, library.songs[it]) }
        library.lists.values.filter { it.alive }.forEach { l -> l.ordered.forEach { want(it, library.songs[it]) } }
        others.forEach { f ->
            f.days.values.flatMap { it.entries }.groupBy({ it.key }, { it.value.plays }).mapValues { it.value.sum() }
                .entries.sortedByDescending { it.value }.take(TOP_SONGS).forEach { want(it.key, f.library.songs[it.key]) }
        }
        val found = LinkedHashMap<String, String>()
        val missing = LinkedHashMap(state.missing)
        for ((key, song) in songs.entries.take(LOOKUPS)) {
            val track = try {
                find(WantedSong(song.title, song.artists, song.durationMs))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                break
            }
            // One link stands for one song: a second name for it stays by name.
            if (track != null && key(track.id) != null && track.id !in state.aliases && track.id !in found) found[track.id] = key else missing[key] = now()
        }
        return found to missing
    }

    private fun hidden(aliases: Map<String, String>): (String) -> Boolean {
        val linked = aliases.values.toHashSet()
        return { key -> key(key) == null && key !in linked }
    }

    private fun today() = java.time.Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate()
    private fun day(ms: Long) = WrappedStats.dayOf(ms, zone())

    private fun details(song: SongColumns) = song.toTrack().let { SyncSong(it.title, it.artists, it.album, it.durationMs, it.artworkUrl) }
    private fun columns(id: String, song: SyncSong) = SongColumns.of(Track(id, song.title, song.artists, song.album, song.durationMs, song.cover))

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "MelodixSync"
        private val NAME = Regex("""device-[\w-]+\.json\.gz""")
        private const val BY_NAME = "name:"
        private const val PLAYS_SHARED = 300
        private const val CHUNK = 500
        private const val LOOKUPS = 25
        private const val LOST = 20
        private const val TOP_SONGS = 20
        private const val LOOK_AGAIN_MS = 14L * 24 * 3600 * 1000

        /** The shared key of a song here; null for the phone's own files. */
        fun key(trackId: String): String? = trackId.takeIf { it.startsWith("yt:") || it.startsWith("sc:") }
    }
}
