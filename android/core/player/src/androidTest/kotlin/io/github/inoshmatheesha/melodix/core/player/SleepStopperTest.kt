package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The sleep timer with a real player and the crossfade on, as in the playback service. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SleepStopperTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val timer = SleepTimer()
    private lateinit var player: ExoPlayer
    private lateinit var crossfader: Crossfader

    @Before
    fun play() {
        val song = quietSong()
        onMain {
            val place = SongPlace()
            player = player(place)
            val sleep = SleepStopper(player, timer, scope, setLoudness = { if (::crossfader.isInitialized) crossfader.loudness = it })
            crossfader = Crossfader(player, SixSeconds, scope, place, makeTail = ::player, endsHere = sleep::atEndOfSong)
            player.setMediaItems(listOf("one", "two").map { MediaItem.Builder().setMediaId(it).setUri(Uri.fromFile(song)).build() })
            player.prepare()
            player.play()
        }
        waitFor("The song did not start", 10_000) { player.isPlaying }
    }

    @After
    fun tearDown() = onMain {
        crossfader.release()
        player.release()
        scope.cancel()
    }

    @Test
    fun fadesOutAndStops() {
        onMain { timer.startMs(4_000) }
        waitFor("It did not get quieter", 3_000) { player.isPlaying && player.volume < 0.05f }
        waitFor("It did not stop", 4_000) { !player.playWhenReady }
        waitFor("The next play would be silent", 500) { player.volume == 1f && timer.state.value == Sleep.Off }
    }

    @Test
    fun cancelledWhileFadingIsLoudAgain() {
        onMain { timer.startMs(3_000) }
        waitFor("It did not get quieter", 2_000) { player.volume < 0.05f }
        onMain { timer.cancel() }
        waitFor("It stayed quiet", 500) { player.volume == 1f }
        Thread.sleep(3_000)
        onMain { assertTrue(player.isPlaying) }
    }

    @Test
    fun stopsAtTheEndOfTheSong() {
        onMain {
            timer.startEndOfSong()
            player.seekTo(SONG_MS - 9_000)
        }
        waitFor("It did not stop", 14_000) { !player.playWhenReady }
        onMain {
            assertEquals("one", player.currentMediaItem?.mediaId)
            assertTrue("Stopped at ${player.currentPosition}", player.currentPosition > SONG_MS - 500)
            assertEquals(Sleep.Off, timer.state.value)
            player.play()
        }
        waitFor("Play did not go on with the next song", 3_000) { player.isPlaying && player.currentMediaItem?.mediaId == "two" }
    }

    @Test
    fun playingAfterTheTimeRanOutIsNotCutOff() {
        onMain {
            player.pause()
            timer.startMs(300)
        }
        Thread.sleep(700)
        onMain { player.play() }
        Thread.sleep(1_000)
        onMain { assertTrue(player.isPlaying && player.volume == 1f) }
    }

    private fun player(place: SongPlace): ExoPlayer =
        ExoPlayer.Builder(context, SongPlaceRenderers(context, place, { SoundMix.Original })).build()

    private fun onMain(what: () -> Unit) = instrumentation.runOnMainSync(what)

    private fun waitFor(otherwise: String, ms: Long, isSo: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        var so = false
        while (true) {
            onMain { so = isSo() }
            if (so) return
            assertTrue(otherwise, System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    private fun quietSong(): File = File(instrumentation.targetContext.cacheDir, "sleep.wav").apply {
        val bytes = RATE * 2 * (SONG_MS / 1_000).toInt()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        writeBytes(header.array() + ByteArray(bytes))
    }

    private object SixSeconds : PlaybackPrefs {
        override fun streamQuality() = AudioQuality.entries.first()
        override fun crossfadeMs() = 6_000L
    }

    private companion object {
        const val RATE = 48_000
        const val SONG_MS = 40_000L
    }
}
