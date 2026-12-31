package io.github.inoshmatheesha.melodix.core.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Who is signed in, as Google Drive names them. */
@Serializable
data class SyncAccount(val name: String, val email: String, val photo: String? = null)

/** Another of the user's devices, as last seen in the shared folder. */
@Serializable
data class SeenDevice(val fileId: String, val md5: String, val name: String, val kind: String, val at: Long)

/** What this phone remembers about syncing. Everything but the last known library, which is its own file. */
@Serializable
data class SyncState(
    val deviceId: String,
    /** Null: not signed in (the app works the same, on its own). */
    val account: SyncAccount? = null,
    /** The first sync is done: from now on, what disappears here was removed here. */
    val joined: Boolean = false,
    val aliases: Map<String, String> = emptyMap(),
    /** Songs without a link that were not found on YouTube Music, and when they were looked for. */
    val missing: Map<String, Long> = emptyMap(),
    /** This phone's file in the shared folder, and a hash of what was last put in it. */
    val ownFile: String? = null,
    val uploaded: String? = null,
    val seen: Map<String, SeenDevice> = emptyMap(),
    val clearedAt: Long = 0,
    val resetAt: Long = 0,
    val lastSync: Long = 0,
    val wifiOnly: Boolean = true,
    /** The invite in Wrapped was answered; it never comes back. */
    val inviteAnswered: Boolean = false,
)

/** Keeps [SyncState] and the last synced library in [dir]. */
class SyncStore(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val file = dir.resolve("state.json")
    private val libraryFile = dir.resolve("library.json")
    private val current = MutableStateFlow<SyncState?>(null)

    /** Null until it has been read (a moment after the app starts). */
    val state: StateFlow<SyncState?> = current.asStateFlow()

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { get() }
    }

    suspend fun get(): SyncState = current.value ?: lock.withLock { load() }

    private suspend fun load(): SyncState = current.value ?: withContext(Dispatchers.IO) {
        val read = runCatching { json.decodeFromString<SyncState>(file.readText()) }.getOrNull()
        (read ?: SyncState(deviceId = UUID.randomUUID().toString().take(13).replace("-", ""))).also { current.value = it }
    }

    suspend fun update(change: (SyncState) -> SyncState): SyncState = lock.withLock {
        val before = load()
        val after = change(before)
        if (after != before || !file.exists()) {
            withContext(Dispatchers.IO) { write(file, json.encodeToString(after)) }
            current.value = after
        }
        after
    }

    /** The library as it was after the last sync. */
    suspend fun library(): Replica = withContext(Dispatchers.IO) {
        runCatching { SyncJson.read(libraryFile.readText()).library }.getOrNull() ?: Replica()
    }

    suspend fun saveLibrary(library: Replica) = withContext(Dispatchers.IO) {
        write(libraryFile, SyncJson.write(DeviceFile(SyncDevice("this", "", SyncDevice.PHONE), library = library)))
    }

    /** Back to "not signed in". What the app is called in the folder and the user's choices stay. */
    suspend fun leave() {
        update {
            it.copy(account = null, joined = false, ownFile = null, uploaded = null, seen = emptyMap(), clearedAt = 0, resetAt = 0, lastSync = 0)
        }
        withContext(Dispatchers.IO) { libraryFile.delete() }
    }

    suspend fun historyCleared() {
        if (get().account != null) update { it.copy(clearedAt = now()) }
    }

    suspend fun statsReset() {
        if (get().account != null) update { it.copy(resetAt = now()) }
    }

    /** Writes next to the file first, so a crash never leaves half of one. */
    private fun write(to: File, text: String) {
        dir.mkdirs()
        val part = File(dir, to.name + ".part")
        part.writeText(text)
        if (!part.renameTo(to)) {
            to.delete()
            part.renameTo(to)
        }
    }
}
