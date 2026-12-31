package io.github.inoshmatheesha.melodix.core.data.sync

/** A song's details, as the sync file carries them. */
data class SyncSong(
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Long = 0,
    val cover: String? = null,
) {
    /** "title|artist", lower case: how the same song is recognised when the two apps have different links for it. */
    val nameKey: String get() = "${title.trim().lowercase()}|${artists.joinToString(", ").trim().lowercase()}"
}

/** A song is in a list ([on]) or was taken out of it, since [at]. [added] orders the liked songs. */
data class Mark(val on: Boolean, val at: Long, val added: Long = at)

/** A playlist. Its name, its order, each song and "deleted" each carry their own time. */
data class SyncList(
    val name: String,
    val nameAt: Long,
    val made: Long,
    val gone: Boolean = false,
    val goneAt: Long = 0,
    val order: List<String> = emptyList(),
    val orderAt: Long = 0,
    val songs: Map<String, Mark> = emptyMap(),
) {
    val lastEdit: Long get() = maxOf(nameAt, orderAt, songs.values.maxOfOrNull { it.at } ?: 0)

    /** A playlist changed on one device after another deleted it comes back: music is never lost to a race. */
    val alive: Boolean get() = !gone || lastEdit > goneAt

    /** The songs in it, in order. Songs added elsewhere that the order doesn't know yet go last. */
    val ordered: List<String>
        get() {
            val known = order.filter { songs[it]?.on == true }.distinct()
            val seen = known.toHashSet()
            return known + songs.filter { (key, mark) -> mark.on && key !in seen }.entries
                .sortedWith(compareBy({ it.value.at }, { it.key })).map { it.key }
        }
}

/** The library every device agrees on: song details by key, liked songs, playlists by their shared id. */
data class Replica(
    val songs: Map<String, SyncSong> = emptyMap(),
    val liked: Map<String, Mark> = emptyMap(),
    val lists: Map<String, SyncList> = emptyMap(),
) {
    val likedOn: Set<String> get() = liked.filterValues { it.on }.keys
}

data class SyncDevice(val id: String, val name: String, val kind: String, val app: String = "") {
    companion object {
        const val PHONE = "phone"
        const val PC = "pc"
    }
}

/** One listen on one device. */
data class SyncPlay(val key: String, val at: Long, val listenedMs: Long)

/** Plays and time heard of a song on one day. */
data class SyncStat(val plays: Int, val listenedMs: Long)

/**
 * What one device keeps in the shared folder. Only that device ever writes it, so two
 * devices can never overwrite each other; everybody reads all of them and gets the same result.
 */
data class DeviceFile(
    val device: SyncDevice,
    val savedAt: Long = 0,
    /** When the history was last cleared, and the stats last reset (by any device this one heard from). */
    val clearedAt: Long = 0,
    val resetAt: Long = 0,
    /** This device's copy of the shared library. */
    val library: Replica = Replica(),
    /** This device's own latest listens, newest first. */
    val plays: List<SyncPlay> = emptyList(),
    /** This device's own listening: day (since 1970) to song to totals. */
    val days: Map<Int, Map<String, SyncStat>> = emptyMap(),
)

/** The library on this device, in the sync file's terms. Files that only exist here are left out. */
data class LocalLibrary(
    val songs: Map<String, SyncSong> = emptyMap(),
    val liked: List<LocalLike> = emptyList(),
    val lists: List<LocalList> = emptyList(),
)

data class LocalLike(val key: String, val added: Long)

/** @param id the playlist's id in this app; [uid] is its shared id, once it has one. */
data class LocalList(val id: String, val uid: String?, val name: String, val made: Long, val keys: List<String>)
