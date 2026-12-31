package io.github.inoshmatheesha.melodix.core.data.sync

import android.content.Intent
import android.content.IntentSender
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.inoshmatheesha.melodix.core.data.db.LikedEntity
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.db.PlayEntity
import io.github.inoshmatheesha.melodix.core.data.db.PlaylistEntity
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.data.wrapped.ListeningStats
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistLinkSource
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeSetup
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

/** Whole syncs between two phones' databases, through a Drive that lives in memory. */
@RunWith(AndroidJUnit4::class)
class SyncEngineTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val drive = MemoryDrive()
    private val phones = ArrayList<Phone>()
    private var now = LocalDate.of(2026, 12, 20).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** What "looking a song up on YouTube Music" finds, by title. */
    private val links = HashMap<String, Track>()

    private lateinit var a: Phone
    private lateinit var b: Phone

    private inner class Phone(name: String) {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, MelodixDatabase::class.java).build()
        val store = SyncStore(folder.newFolder()) { now }
        val api = DriveApi(drive.client, "http://drive.test/", MemoryDrive.Access(drive))
        val engine = SyncEngine(db, store, api, { SyncDevice(it, name, SyncDevice.PHONE) }, { links[it.title] }, { now }, { ZoneOffset.UTC })

        fun sync(): JoinReport? = runBlocking { now += 1_000; engine.sync() }
        fun like(id: String, title: String = "Song $id") = runBlocking { db.liked().addIfMissing(LikedEntity(song(id, title), ++now)) }
        fun unlike(id: String) = runBlocking { db.sync().unlike(listOf(id)) }
        fun liked() = runBlocking { db.sync().liked().map { it.song.trackId }.toSet() }
        fun list(name: String, vararg ids: String) = runBlocking {
            val id = db.playlists().create(PlaylistEntity(name = name, createdAt = now, updatedAt = now))
            ids.forEach { db.playlists().append(id, song(it), now) }
            id
        }
        fun lists() = runBlocking {
            val tracks = db.sync().playlistTracks().groupBy { it.playlistId }
            db.sync().playlists().associate { p -> p.name to tracks[p.id].orEmpty().sortedBy { it.position }.map { it.song.trackId } }
        }
        fun play(id: String, at: Long, ms: Long) = runBlocking {
            val s = song(id)
            db.plays().insert(PlayEntity(0, id, s.title, s.artists, s.album, s.durationMs, s.artworkUrl, at, ms))
            db.dailyStats().add((at / DAY).toInt(), s, 1, ms)
        }
        fun plays() = runBlocking { db.plays().recent(50).first().map { it.trackId } }
        fun heardElsewhere() = runBlocking { db.dailyStats().otherTotals(Int.MIN_VALUE, Int.MAX_VALUE).first().associate { it.song.trackId to it.listenedMs } }
        fun heardHere() = runBlocking { db.dailyStats().totals(Int.MIN_VALUE, Int.MAX_VALUE).first().associate { it.song.trackId to it.listenedMs } }
    }

    private fun song(id: String, title: String = "Song $id") = SongColumns.of(Track(id, title, listOf("Singer"), null, 200_000, "art"))

    @Before
    fun open() {
        a = Phone("A").also(phones::add)
        b = Phone("B").also(phones::add)
    }

    @After
    fun close() = phones.forEach { it.db.close() }

    @Test
    fun twoPhonesBecomeOneLibrary() {
        listOf("yt:1", "yt:2", "local:9").forEach { a.like(it) }
        listOf("yt:2", "yt:3").forEach { b.like(it) }
        a.list("Gym", "yt:1", "local:9", "yt:2")
        b.list("gym", "yt:3", "yt:1")
        val first = a.sync()!!
        assertTrue(first.others.isEmpty())
        val report = b.sync()!!
        assertEquals(listOf(2, 2, 3, 1), listOf(report.likedHere, report.likedThere, report.likedNow, report.likedOnBoth))
        assertEquals(1, report.listsNow)
        assertNull(a.sync())
        assertEquals(setOf("yt:1", "yt:2", "yt:3", "local:9"), a.liked())
        assertEquals(setOf("yt:1", "yt:2", "yt:3"), b.liked())
        assertEquals(listOf("yt:1", "local:9", "yt:2", "yt:3"), a.lists()["Gym"])
        assertEquals(listOf("yt:1", "yt:2", "yt:3"), b.lists()["Gym"])

        // From now on removals travel, both ways.
        b.unlike("yt:2")
        b.sync(); a.sync()
        assertEquals(setOf("yt:1", "yt:3", "local:9"), a.liked())
    }

    @Test
    fun nothingNewMeansNothingIsUploaded() {
        a.like("yt:1"); a.play("yt:1", now, 60_000)
        a.sync(); b.sync(); a.sync(); b.sync()
        val writes = drive.writes
        repeat(3) { a.sync(); b.sync() }
        assertEquals(writes, drive.writes)
    }

    @Test
    fun listeningAddsUpAndIsNeverCountedTwice() {
        a.play("yt:1", now - 40 * DAY, 60_000)
        a.play("yt:1", now - 41 * DAY, 30_000)
        b.play("yt:1", now - 5_000, 10_000)
        repeat(3) { a.sync(); b.sync() }
        assertEquals(mapOf("yt:1" to 10_000L), a.heardElsewhere())
        assertEquals(mapOf("yt:1" to 90_000L), b.heardElsewhere())
        assertEquals(mapOf("yt:1" to 90_000L), a.heardHere())
        assertEquals(3, a.plays().size)
        assertEquals(3, b.plays().size)
        // Signed out: this phone only.
        runBlocking { b.engine.forgetOthers() }
        assertTrue(b.heardElsewhere().isEmpty())
        assertEquals(mapOf("yt:1" to 10_000L), b.heardHere())
    }

    @Test
    fun aRestoredBackupIsNotCountedTwice() {
        // B was set up from A's backup: the same listening is in both databases.
        for (p in listOf(a, b)) { p.play("yt:1", now - 40 * DAY, 61_234); p.play("yt:2", now - DAY, 12_345) }
        b.play("yt:3", now, 5_000)
        a.sync(); b.sync(); a.sync()
        assertEquals(mapOf("yt:3" to 5_000L), b.heardHere())
        assertEquals(mapOf("yt:1" to 61_234L, "yt:2" to 12_345L), b.heardElsewhere())
        assertEquals(mapOf("yt:3" to 5_000L), a.heardElsewhere())
    }

    @Test
    fun clearingAndResettingTravel() {
        a.play("yt:1", now, 60_000); b.play("yt:2", now, 60_000)
        // Reset counts only for someone who is signed in.
        runBlocking { for (p in listOf(a, b)) p.store.update { it.copy(account = SyncAccount("N", "n@example.com")) } }
        a.sync(); b.sync(); a.sync()
        now += 10_000
        runBlocking { a.db.sync().clearPlays(now); a.db.dailyStats().clear(); a.store.historyCleared(); a.store.statsReset() }
        a.sync(); b.sync(); a.sync()
        for (p in listOf(a, b)) {
            assertTrue(p.plays().isEmpty())
            assertTrue(p.heardHere().isEmpty() && p.heardElsewhere().isEmpty())
        }
    }

    @Test
    fun aSongKnownByNameIsLookedUp() {
        val pc = DeviceFile(
            SyncDevice("pc1", "PC", SyncDevice.PC),
            library = Replica(
                songs = mapOf("name:rain|nadee" to SyncSong("Rain", listOf("Nadee")), "name:lost|x" to SyncSong("Lost", listOf("X"))),
                liked = mapOf("name:rain|nadee" to Mark(true, 5, 2), "name:lost|x" to Mark(true, 5, 1)),
            ),
        )
        drive.put("device-pc1.json.gz", SyncJson.write(pc))
        links["Rain"] = Track("yt:rain", "Rain", listOf("Nadee"))
        a.sync()
        assertEquals(setOf("yt:rain"), a.liked())
        // The one that wasn't found is still in the shared library, and unliking works through the link.
        assertEquals(setOf("name:rain|nadee", "name:lost|x"), drive.file(a).library.likedOn)
        a.unlike("yt:rain")
        a.sync()
        assertEquals(setOf("name:lost|x"), drive.file(a).library.likedOn)
    }

    @Test
    fun aLostDatabaseIsFilledAgainInsteadOfEmptyingTheOthers() {
        repeat(25) { a.like("yt:$it") }
        a.sync(); b.sync()
        runBlocking { a.db.sync().unlike(List(25) { "yt:$it" }) }
        a.sync(); b.sync()
        assertEquals(25, a.liked().size)
        assertEquals(25, b.liked().size)
    }

    @Test
    fun deletedSyncedDataStopsSyncing() {
        a.like("yt:1"); a.sync(); b.sync()
        drive.files.clear()
        val stopped = runCatching { a.sync() }.exceptionOrNull()
        assertTrue("$stopped", stopped is SyncedDataGone)
        assertEquals(setOf("yt:1"), a.liked())
        assertTrue(drive.files.isEmpty())
    }

    @Test
    fun aBuildWithoutSignInLeavesThePhoneOnItsOwn() {
        a.like("yt:1"); a.play("yt:1", now, 60_000)
        b.like("yt:2"); b.play("yt:2", now, 30_000)
        a.sync(); b.sync(); a.sync()
        runBlocking { a.store.update { it.copy(account = SyncAccount("A", "a@example.com")) } }
        assertEquals(mapOf("yt:2" to 30_000L), a.heardElsewhere())
        val shared = drive.files.keys.toSet()

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stats = ListeningStats(a.db.dailyStats(), a.store)
        CloudSync(
            context, CloudSetup(false, "http://drive.test/", MemoryDrive.Access(drive)), a.store, a.db, stats, drive.client,
            PlaylistLinkSource(NewPipeSetup(drive.client), drive.client),
        )
        runBlocking { withTimeout(10_000) { while (a.store.get().account != null || a.heardElsewhere().isNotEmpty()) delay(50) } }

        // Signed out, counting this phone only; the music and the user's Drive are as they were.
        assertEquals(setOf("yt:1", "yt:2"), a.liked())
        assertEquals(mapOf("yt:1" to 60_000L), a.heardHere())
        assertEquals(shared, drive.files.keys.toSet())
    }

    @Test
    fun problemsAreNamedAndLoseNothing() {
        a.like("yt:1")
        for ((code, body, problem) in listOf(
            Triple(403, "storageQuotaExceeded", SyncProblem.DriveFull),
            Triple(403, "insufficientPermissions", SyncProblem.NotAllowed),
            Triple(503, "busy", SyncProblem.Other),
            Triple(200, "<html>Log in to this Wi-Fi</html>", SyncProblem.Offline),
        )) {
            drive.fail = code to body
            assertEquals(problem, (runCatching { a.sync() }.exceptionOrNull() as? SyncException)?.problem)
        }
        drive.fail = null
        // An expired key is renewed without a word.
        drive.refuse = 1
        assertNotNull(a.sync())
        assertEquals(setOf("yt:1"), a.liked())
        // A file from a newer Melodix: everything else still syncs, and it says so.
        drive.put("device-x.json.gz", """{"format":"melodix-sync","v":2}""")
        a.like("yt:2")
        assertEquals(SyncProblem.NewerApp, (runCatching { a.sync() }.exceptionOrNull() as? SyncException)?.problem)
        assertEquals(setOf("yt:1", "yt:2"), drive.file(a).library.likedOn)
    }

    private fun MemoryDrive.file(phone: Phone) = SyncJson.read(text("device-${runBlocking { phone.store.get() }.deviceId}.json.gz"))

    private companion object {
        const val DAY = 24 * 3600_000L
    }
}

/** Google Drive's few answers that Melodix needs, out of memory. */
private class MemoryDrive {
    class File(val name: String, var bytes: ByteArray, var version: Int = 1)

    class Access(private val drive: MemoryDrive) : GoogleAccess {
        override suspend fun signIn(ask: suspend (IntentSender) -> Intent?) = Unit
        override fun use(email: String?) = Unit
        override suspend fun token() = "key"
        override suspend fun refused(token: String) { drive.refuse = 0 }
    }

    val files = LinkedHashMap<String, File>()
    var writes = 0
    var fail: Pair<Int, String>? = null
    var refuse = 0
    private var next = 1

    fun put(name: String, text: String) {
        files["f${next++}"] = File(name, zip(text))
    }

    fun text(name: String): String = java.util.zip.GZIPInputStream(files.values.single { it.name == name }.bytes.inputStream()).readBytes().decodeToString()
    private fun zip(text: String) = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()

    val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val id = path.substringAfterLast('/')
        fun answer(code: Int, body: ByteArray) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("-")
            .body(body.toResponseBody("application/json".toMediaType())).build()
        fun answer(text: String) = answer(200, text.toByteArray())
        fail?.let { (code, body) -> return@Interceptor answer(code, body.toByteArray()) }
        if (refuse > 0 || request.header("Authorization") != "Bearer key") return@Interceptor answer(401, ByteArray(0))
        val body = Buffer().also { request.body?.writeTo(it) }.readByteArray()
        when {
            request.method == "GET" && path == "/drive/v3/files" -> {
                check(request.url.queryParameter("spaces") == "appDataFolder")
                answer(
                    files.entries.joinToString(",", """{"files":[""", "]}") { (id, f) ->
                        """{"id":"$id","name":"${f.name}","md5Checksum":"$id-${f.version}","modifiedTime":"2026-12-20T10:00:00.000Z"}"""
                    },
                )
            }
            request.method == "GET" -> files[id]?.let { answer(200, it.bytes) } ?: answer(404, ByteArray(0))
            request.method == "DELETE" -> answer(if (files.remove(id) != null) 204 else 404, ByteArray(0))
            request.method == "PATCH" -> {
                writes++
                files.getValue(id).let { it.bytes = body; it.version++ }
                answer("""{"id":"$id"}""")
            }
            else -> {
                writes++
                val text = body.toString(Charsets.ISO_8859_1)
                val boundary = "\r\n--" + request.body!!.contentType()!!.parameter("boundary")
                val start = text.indexOf("\r\n\r\n", text.indexOf("application/gzip")) + 4
                val name = Regex("\"name\":\"([^\"]+)\"").find(text)!!.groupValues[1]
                val new = "f${next++}"
                files[new] = File(name, text.substring(start, text.lastIndexOf(boundary)).toByteArray(Charsets.ISO_8859_1))
                answer("""{"id":"$new"}""")
            }
        }
    }).build()
}
