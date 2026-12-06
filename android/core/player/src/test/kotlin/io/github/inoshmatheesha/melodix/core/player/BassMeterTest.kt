package io.github.inoshmatheesha.melodix.core.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** The bass meter on made-up audio: 16-bit stereo at 44.1 kHz. */
class BassMeterTest {

    private var now = 10_000L
    private val meter = BassMeter().apply {
        clock = { now }
        flush(RATE, 2, C.ENCODING_PCM_16BIT)
    }

    /** Feeds [seconds] of audio; [sample] gives the sound (-1..1) at a time in seconds. */
    private fun feed(seconds: Double, startS: Double = 0.0, sample: (Double) -> Double) {
        val frames = (seconds * RATE).toInt()
        // In pieces of ~23 ms, like the player.
        var done = 0
        while (done < frames) {
            val n = minOf(1024, frames - done)
            val buffer = ByteBuffer.allocate(n * 4).order(ByteOrder.nativeOrder())
            repeat(n) { i ->
                val v = (sample(startS + (done + i).toDouble() / RATE) * 32767).toInt().toShort()
                buffer.putShort(v).putShort(v)
            }
            buffer.flip()
            meter.handleBuffer(buffer)
            done += n
        }
    }

    private fun tone(hz: Double, amplitude: Double = 0.8) = { t: Double -> amplitude * sin(2 * PI * hz * t) }

    @Test
    fun silenceBeforeAnyAudio() {
        assertEquals(0f, meter.level())
        assertEquals(0L, meter.kicks())
        assertFalse(meter.hasSignal())
    }

    @Test
    fun aLowToneIsLoudBass() {
        feed(2.0, sample = tone(55.0))
        assertTrue("level ${meter.level()}", meter.level() > 0.8f)
        assertTrue(meter.hasSignal())
    }

    @Test
    fun aHighToneIsNoBass() {
        // Quiet bass first, so the meter has a real "loudest" to compare with.
        feed(1.0, sample = tone(55.0))
        feed(2.0, startS = 1.0, sample = tone(5_000.0))
        assertTrue("level ${meter.level()}", meter.level() < 0.1f)
    }

    @Test
    fun countsKickDrumHits() {
        // A short 55 Hz thump every half second, silence in between: 8 hits in 4 s.
        feed(4.0) { t -> if (t % 0.5 < 0.06) sin(2 * PI * 55 * t) * 0.9 else 0.0 }
        // What is heard lags what was fed by the speaker buffer (~0.3 s): 7 or 8 heard.
        assertTrue("kicks ${meter.kicks()}", meter.kicks() in 6L..8L)
    }

    @Test
    fun noAudioForAWhileMeansNoSignal() {
        feed(0.5, sample = tone(55.0))
        assertTrue(meter.hasSignal())
        now += 2_000
        assertFalse(meter.hasSignal())
    }

    @Test
    fun aSeekStartsAgain() {
        feed(2.0, sample = tone(55.0))
        meter.flush(RATE, 2, C.ENCODING_PCM_16BIT)
        assertEquals(0f, meter.level())
    }

    private companion object {
        const val RATE = 44_100
    }
}
