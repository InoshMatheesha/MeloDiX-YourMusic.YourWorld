package io.github.inoshmatheesha.melodix.core.data.wrapped

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.inoshmatheesha.melodix.core.data.db.LyricsEntity
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.lyrics.LrcLib
import io.github.inoshmatheesha.melodix.core.data.lyrics.LyricsRepository
import io.github.inoshmatheesha.melodix.core.data.sync.SyncStore
import io.github.inoshmatheesha.melodix.core.model.Lyrics
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset

/** Wrapped's daily stats and the lyrics cache, on a real (in-memory) Room database. */
@RunWith(AndroidJUnit4::class)
class ListeningStatsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var db: MelodixDatabase
    private lateinit var scope: CoroutineScope
    private var today = LocalDate.of(2026, 12, 6)
    private lateinit var stats: ListeningStats

    @Before
    fun open() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, MelodixDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        stats = ListeningStats(db.dailyStats(), SyncStore(folder.newFolder()), scope, { ZoneOffset.UTC }, { today })
    }

    @After
    fun close() {
        scope.cancel()
        db.close()
    }

    private fun song(id: String, artist: String = "A") = Track("yt:$id", "Song $id", listOf(artist), durationMs = 200_000, artworkUrl = "art$id")
    private fun at(day: LocalDate, hour: Int = 12) = day.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** The writes happen in the background: wait until the summary shows them. */
    private fun waitFor(period: WrappedPeriod, check: (WrappedSummary) -> Boolean): WrappedSummary = runBlocking {
        withTimeout(5_000) {
            var summary = stats.summary(period).first()
            while (!check(summary)) {
                kotlinx.coroutines.delay(20)
                summary = stats.summary(period).first()
            }
            summary
        }
    }

    @Test
    fun playsAndTimeAddUpPerSongPerDay() {
        stats.addPlay(song("a"), at(today))
        stats.addPlay(song("a"), at(today))
        stats.addTime(song("a"), 30_000, at(today))
        stats.addTime(song("a"), 15_000, at(today))
        stats.addTime(song("b", "B"), 5_000, at(today))
        val summary = waitFor(WrappedPeriod.Today) { it.listenedMs == 50_000L && it.plays == 2 }
        assertEquals(1, summary.uniqueTracks)
        assertEquals(45_000L, summary.topTracks.single().listenedMs)
    }

    @Test
    fun eachTabCoversItsOwnDays() {
        stats.addPlay(song("today"), at(today))
        stats.addPlay(song("earlierThisMonth"), at(today.withDayOfMonth(2)))
        stats.addPlay(song("lastMonth"), at(today.minusMonths(1)))
        stats.addPlay(song("lastYear"), at(today.minusYears(1)))
        waitFor(WrappedPeriod.AllTime) { it.plays == 4 }
        assertEquals(1, waitFor(WrappedPeriod.Today) { true }.plays)
        assertEquals(2, waitFor(WrappedPeriod.Month) { true }.plays)
        assertEquals(3, waitFor(WrappedPeriod.Year) { true }.plays)
        assertEquals(today.minusYears(1), runBlocking { stats.firstDay.first() })
    }

    @Test
    fun resetForgetsEverything() = runBlocking {
        stats.addPlay(song("a"), at(today))
        waitFor(WrappedPeriod.Today) { it.plays == 1 }
        stats.reset()
        assertTrue(stats.summary(WrappedPeriod.AllTime).first().isEmpty)
    }

    @Test
    fun savedLyricsNeedNoNetwork() = runBlocking {
        // Nothing listens on this address: any network use would fail.
        val offline = LrcLib(OkHttpClient(), "http://127.0.0.1:9/".toHttpUrl())
        var now = 1_000L
        val repo = LyricsRepository(db.lyrics(), offline) { now }
        db.lyrics().save(LyricsEntity("yt:saved", "[00:01.00]Hello", null, false, savedAt = 0))
        assertEquals("Hello", (repo.lyrics(song("saved")) as Lyrics.Synced).lines.single().text)

        // "Not found" is believed for a week, then asked again (and offline that fails).
        db.lyrics().save(LyricsEntity("yt:none", null, null, false, savedAt = 0))
        assertEquals(Lyrics.None, repo.lyrics(song("none")))
        val fresh = LyricsRepository(db.lyrics(), offline) { 8L * 24 * 3_600_000 }
        assertTrue(runCatching { fresh.lyrics(song("none")) }.exceptionOrNull() is IOException)
    }
}
