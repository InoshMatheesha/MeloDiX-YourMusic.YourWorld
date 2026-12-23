package io.github.inoshmatheesha.melodix.core.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** What the effects do to the sound, measured. */
class SoundFxTest {
    private val rate = 48_000

    private fun tone(hz: Double, level: Double = 0.1, seconds: Double = 1.0) =
        FloatArray((rate * seconds).toInt()) { (level * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun play(mix: SoundMix, left: FloatArray, right: FloatArray = left): Pair<FloatArray, FloatArray> {
        val l = left.copyOf()
        val r = right.copyOf()
        SoundFx(rate).apply { set(mix, atOnce = true) }.run(l, r, l.size)
        return l to r
    }

    private fun loudness(x: FloatArray, from: Int = x.size / 2, to: Int = x.size): Double {
        var sum = 0.0
        for (i in from until to) sum += x[i].toDouble() * x[i]
        return sqrt(sum / (to - from))
    }

    /** How much louder a tone gets, in dB. */
    private fun gain(mix: SoundMix, hz: Double): Double {
        val x = tone(hz)
        return 20 * log10(loudness(play(mix, x).first) / loudness(x))
    }

    @Test
    fun theOriginalIsNotTouched() {
        val x = tone(440.0, level = 0.99)
        assertArrayEquals(x, play(SoundMix.Original, x).first, 0f)
    }

    @Test
    fun bassLiftsTheLowsOnly() {
        val mix = SoundPreset.DeepBass.mix
        assertTrue("lows against the middle", gain(mix, 50.0) - gain(mix, 1_000.0) > 7)
    }

    @Test
    fun clearVoiceLiftsTheVoice() {
        val mix = SoundPreset.ClearVoice.mix
        assertTrue(gain(mix, 2_600.0) - gain(mix, 300.0) > 3.5)
        assertTrue(gain(mix, 60.0) < gain(mix, 300.0) - 1.5)
    }

    @Test
    fun theNextRoomKeepsTheHighsOut() {
        val mix = SoundPreset.NextRoom.mix.copy(reverb = 0f)
        assertTrue(gain(mix, 6_000.0) < gain(mix, 200.0) - 25)
    }

    @Test
    fun theReverbRingsOnAndDiesAway() {
        val clap = FloatArray(rate * 5).also { x -> val r = Random(1); for (i in 0 until 400) x[i] = r.nextFloat() - 0.5f }
        val out = play(SoundPreset.ConcertHall.mix, clap).first
        val soon = loudness(out, rate * 2 / 10, rate * 4 / 10)
        val late = loudness(out, rate * 4, rate * 5)
        assertTrue("rings: $soon", soon > 0.001)
        assertTrue("dies away: $late", late < soon / 100)
    }

    @Test
    fun karaokeTakesOutTheMiddleButNotTheBass() {
        val sides = tone(700.0, seconds = 3.0)
        fun voiceLeft(hz: Double): Double {
            val voice = tone(hz, seconds = 3.0)
            val left = FloatArray(voice.size) { voice[it] + sides[it] }
            val right = FloatArray(voice.size) { voice[it] - sides[it] }
            val (l, r) = play(SoundMix(lessVocals = 1f), left, right)
            return loudness(FloatArray(l.size) { (l[it] + r[it]) / 2 }) / loudness(voice)
        }
        assertTrue("voice: ${voiceLeft(1_500.0)}", voiceLeft(1_500.0) < 0.25)
        assertTrue("bass: ${voiceLeft(50.0)}", voiceLeft(50.0) > 0.7)
    }

    @Test
    fun karaokeLeavesAMonoSongAudible() {
        assertTrue(gain(SoundMix(lessVocals = 1f), 1_500.0) > -3)
    }

    @Test
    fun theOrbitGoesFromEarToEar() {
        val (l, r) = play(SoundMix(orbit = 1f), tone(500.0, seconds = 9.0))
        fun lean(s: Double) = loudness(r, (rate * s).toInt(), (rate * (s + 0.5)).toInt()) / loudness(l, (rate * s).toInt(), (rate * (s + 0.5)).toInt())
        assertTrue("right first: ${lean(2.0)}", lean(2.0) > 2.5)
        assertTrue("then left: ${lean(6.5)}", lean(6.5) < 0.4)
    }

    @Test
    fun nothingEverClips() {
        val r = Random(2)
        val loud = FloatArray(rate * 2) { (0.95 * sin(2 * PI * 60 * it / rate)).toFloat() * (0.7f + 0.3f * r.nextFloat()) }
        for (preset in SoundPreset.entries) {
            val (l, _) = play(preset.mix, loud)
            assertTrue("$preset: ${l.maxOf { abs(it) }}", l.all { it.isFinite() && abs(it) <= 0.97f })
        }
    }

    @Test
    fun aChangeWhileItPlaysDoesNotClick() {
        val x = tone(200.0, level = 0.3, seconds = 3.0)
        val steepest = (1 until x.size).maxOf { abs(x[it] - x[it - 1]) }
        for (preset in SoundPreset.entries.filter { it.mix.echo == 0f }) {
            val l = x.copyOf()
            val r = x.copyOf()
            val fx = SoundFx(rate)
            val third = rate
            fun part(from: Int) {
                val pl = l.copyOfRange(from, from + third)
                val pr = r.copyOfRange(from, from + third)
                fx.run(pl, pr, third)
                pl.copyInto(l, from)
            }
            part(0)
            fx.set(preset.mix)
            part(third)
            fx.set(SoundMix.Original)
            part(third * 2)
            val step = (1 until l.size).maxOf { abs(l[it] - l[it - 1]) }
            assertTrue("$preset: $step, before $steepest", step < steepest * 4)
            // And the original is back.
            assertArrayEquals("$preset", x.copyOfRange(x.size - 4_800, x.size), l.copyOfRange(l.size - 4_800, l.size), 0.001f)
        }
    }

    @Test
    fun presetsKeepTheLoudnessOfTheSong() {
        val r = Random(3)
        // Roughly music: more lows than highs.
        var low = 0f
        val music = FloatArray(rate * 4) { low += (r.nextFloat() - 0.5f - low) * 0.15f; low * 0.9f }
        for (preset in SoundPreset.entries) {
            val (l, rr) = play(preset.mix, music)
            val db = 20 * log10(sqrt((loudness(l).let { it * it } + loudness(rr).let { it * it }) / 2) / loudness(music))
            println("DSP $preset ${"%.1f".format(db)} dB")
            assertTrue("$preset: $db dB", db in -6.0..4.0)
        }
    }

    @Test
    fun strengthGoesFromTheOriginalToThePreset() {
        val mix = SoundPreset.SlowedReverb.mix
        assertEquals(SoundMix.Original, mix.scaled(0f))
        assertEquals(mix, mix.scaled(1f))
        assertEquals(0.91f, mix.scaled(0.5f).speed, 0.001f)
    }

    @Test
    fun aMixSurvivesBeingSaved() {
        for (preset in SoundPreset.entries) assertEquals(preset.mix, SoundMix.of(preset.mix.values()).normalized())
        assertEquals(SoundMix.Original, SoundMix.of(floatArrayOf(1f, Float.NaN)))
    }
}
