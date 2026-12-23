package io.github.inoshmatheesha.melodix.core.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The effects of a [SoundMix] on stereo sound (-1..1), without its speed and pitch, which
 * the player does. Nothing here delays the music. A change is glided to, so it never
 * clicks, and the original sound goes through untouched.
 */
internal class SoundFx(private val rate: Int) {
    private val target = FloatArray(PARTS)
    private val now = FloatArray(PARTS)
    private val glide = 1f - exp(-BLOCK / (rate * GLIDE_S))

    private val bass = Shelf(low = true)
    private val treble = Shelf(low = false)
    private val voice = Peak()
    private val muffleOne = LowPass()
    private val muffleTwo = LowPass()
    private var muffled = false

    private val rooms = arrayOf(Room(rate, 0), Room(rate, 23))
    private var roomLow = 0f
    private val echoLeft = FloatArray((rate * ECHO_S).toInt())
    private val echoRight = FloatArray(echoLeft.size)
    private var echoAt = 0
    private var echoLowLeft = 0f
    private var echoLowRight = 0f

    private val middleLow = 1f - exp(-2f * PI.toFloat() * KEEP_MIDDLE_BELOW_HZ / rate)
    private var middle1 = 0f
    private var middle2 = 0f
    private var middleEnergy = 0f
    private var sideEnergy = 0f

    /** Seconds of the song that go by in a second of sound. */
    var pace = 1f

    /** Where the orbit is, in turns. It follows the song, so two players agree on it. */
    private var turn = 0.0
    private var limit = 1f

    /** True when the sound goes through as it is. */
    var idle = true
        private set

    /** Sets the sound to glide to. With [atOnce] it is there right away (nothing plays yet). */
    fun set(mix: SoundMix, atOnce: Boolean = false) {
        target[BASS] = mix.bass
        target[TREBLE] = mix.treble
        target[VOICE] = mix.voice
        target[REVERB] = mix.reverb
        target[ECHO] = mix.echo
        target[ORBIT] = mix.orbit
        target[MUFFLE] = mix.muffle
        target[LESS_VOCALS] = mix.lessVocals
        target[TAPE] = mix.tape
        // Room for what gets louder, so the limiter has little to do.
        target[ROOM_DB] = -(max(0f, mix.bass) * 0.3f + max(0f, mix.voice) * 0.3f + max(0f, mix.treble) * 0.2f + mix.reverb * 5f)
        if (atOnce) target.copyInto(now)
        if (target.any { it != 0f }) idle = false
        if (atOnce) {
            idle = target.all { it == 0f }
            tune()
        }
    }

    /** Tells where in the song (seconds) the next sound is. */
    fun placeAt(seconds: Double) {
        turn = seconds / ORBIT_S
    }

    /** Forgets the sound so far (a jump in the song). */
    fun clear() {
        emptyRooms()
        emptyEcho()
        muffled = false
        listOf(bass, treble, voice).forEach { it.clear() }
        middle1 = 0f
        middle2 = 0f
        middleEnergy = 0f
        sideEnergy = 0f
        limit = 1f
    }

    private fun emptyRooms() {
        rooms.forEach { it.clear() }
        roomLow = 0f
    }

    private fun emptyEcho() {
        echoLeft.fill(0f)
        echoRight.fill(0f)
        echoLowLeft = 0f
        echoLowRight = 0f
    }

    /** Changes [frames] of [left] and [right] in place. */
    fun run(left: FloatArray, right: FloatArray, frames: Int) {
        var from = 0
        while (from < frames) {
            val to = minOf(from + BLOCK, frames)
            if (!idle) {
                step()
                if (!idle) block(left, right, from, to)
            }
            turn += (to - from) * pace / (rate * ORBIT_S)
            from = to
        }
    }

    /** One step closer to the sound that is set. */
    private fun step() {
        var moving = false
        for (i in 0 until PARTS) {
            val left = target[i] - now[i]
            if (left == 0f) continue
            moving = true
            now[i] = if (abs(left) < 0.0005f) target[i] else now[i] + left * glide
            // Turned off: nothing old may be heard when it is turned on again.
            if (now[i] == 0f && i == REVERB) emptyRooms()
            if (now[i] == 0f && i == ECHO) emptyEcho()
        }
        if (moving) tune() else if (target.all { it == 0f } && limit > 0.999f) idle = true
    }

    private fun tune() {
        bass.set(BASS_HZ, now[BASS], rate)
        treble.set(TREBLE_HZ, now[TREBLE], rate)
        voice.set(VOICE_HZ, now[VOICE], rate)
        val open = MUFFLE_OPEN_HZ * (MUFFLE_CLOSED_HZ / MUFFLE_OPEN_HZ).pow(now[MUFFLE])
        muffleOne.set(open, 0.54f, rate)
        muffleTwo.set(open, 1.3f, rate)
    }

    private fun block(left: FloatArray, right: FloatArray, from: Int, to: Int) {
        val gain = 10f.pow(now[ROOM_DB] / 20f)
        val muffle = (now[MUFFLE] * 20f).coerceAtMost(1f)
        val reverb = now[REVERB]
        val echo = now[ECHO]
        val tape = now[TAPE]
        val orbit = now[ORBIT]
        val vocals = now[LESS_VOCALS]

        // The orbit moves slowly: its place is worked out once per block and glided through.
        val start = 2 * PI * turn
        val end = 2 * PI * (turn + (to - from) * pace / (rate * ORBIT_S))
        val panFrom = sin(start).toFloat() * orbit * ORBIT_WIDTH
        val panTo = sin(end).toFloat() * orbit * ORBIT_WIDTH
        // Behind the head it is a little softer.
        val behind = 1f - 0.18f * orbit * (0.5f - 0.5f * cos(start).toFloat())

        for (i in from until to) {
            var l = left[i] * gain
            var r = right[i] * gain

            if (vocals > 0f) {
                val mid = (l + r) * 0.5f
                val side = (l - r) * 0.5f
                middleEnergy += (mid * mid - middleEnergy) * 0.0002f
                sideEnergy += (side * side - sideEnergy) * 0.0002f
                // A mono song is all middle: taking it out would leave silence.
                val stereo = ((sideEnergy / (middleEnergy + 1e-9f) - 0.003f) * 80f).coerceIn(0f, 1f)
                middle1 += (mid - middle1) * middleLow
                middle2 += (middle1 - middle2) * middleLow
                val out = (mid - middle2) * vocals * stereo * 0.92f
                val lift = 1f + 0.5f * vocals * stereo
                l = (l - out) * lift
                r = (r - out) * lift
            }
            if (bass.on) {
                l = bass.run(l, 0)
                r = bass.run(r, 1)
            }
            if (voice.on) {
                l = voice.run(l, 0)
                r = voice.run(r, 1)
            }
            if (treble.on) {
                l = treble.run(l, 0)
                r = treble.run(r, 1)
            }
            if (tape > 0f) {
                // Soft rounding of the loud parts, as loud as before for the quiet ones.
                val drive = 1f + 1.5f * tape
                l += (round(l * drive) / drive - l) * tape
                r += (round(r * drive) / drive - r) * tape
            }
            if (muffle > 0f) {
                if (!muffled) {
                    // The filters start as if this sound had been there all along: no click.
                    muffled = true
                    muffleOne.settle(l, r)
                    muffleTwo.settle(l, r)
                }
                l += (muffleTwo.run(muffleOne.run(l, 0), 0) - l) * muffle
                r += (muffleTwo.run(muffleOne.run(r, 1), 1) - r) * muffle
            }
            if (muffle == 0f) muffled = false
            if (orbit > 0f) {
                val pan = panFrom + (panTo - panFrom) * (i - from) / (to - from)
                val mid = (l + r) * 0.5f
                val side = (l - r) * 0.5f * (1f - 0.5f * orbit)
                l = (mid + side) * sqrt(1f - pan) * behind
                r = (mid - side) * sqrt(1f + pan) * behind
            }
            val dryL = l
            val dryR = r
            if (echo > 0f) {
                val eL = echoLeft[echoAt]
                val eR = echoRight[echoAt]
                // Every repeat is a bit darker and comes back on the other side.
                echoLowLeft += (eL - echoLowLeft) * 0.45f
                echoLowRight += (eR - echoLowRight) * 0.45f
                echoLeft[echoAt] = dryL * 0.75f + echoLowRight * 0.42f
                echoRight[echoAt] = dryR * 0.75f + echoLowLeft * 0.42f
                l += eL * echo * 0.8f
                r += eR * echo * 0.8f
                if (++echoAt == echoLeft.size) echoAt = 0
            }
            if (reverb > 0f) {
                val into = (l + r) * 0.5f
                // Deep bass stays out of the room: it would only rumble.
                roomLow += (into - roomLow) * 0.022f
                // (The tiny offset, far below hearing, keeps the fading tail cheap to compute.)
                val wet = into - roomLow + 1e-10f
                l += rooms[0].run(wet) * reverb
                r += rooms[1].run(wet) * reverb
            }

            // The loudest peaks are turned down, so nothing ever crackles.
            val peak = max(abs(l), abs(r)) * limit
            if (peak > CEILING) limit *= CEILING / peak else limit += (1f - limit) / (LIMIT_BACK_S * rate)
            left[i] = l * limit
            right[i] = r * limit
        }
    }

    /** x for quiet sound, gently bending towards 1 for loud sound. */
    private fun round(x: Float) = x / (1f + abs(x) * 0.6f)

    /** Second-order filters (Audio EQ Cookbook), for two channels. */
    private abstract class Filter {
        protected var b0 = 1f
        protected var b1 = 0f
        protected var b2 = 0f
        protected var a1 = 0f
        protected var a2 = 0f
        private val z1 = FloatArray(2)
        private val z2 = FloatArray(2)
        var on = false
            protected set

        fun clear() {
            z1.fill(0f)
            z2.fill(0f)
        }

        fun run(x: Float, channel: Int): Float {
            val y = b0 * x + z1[channel]
            z1[channel] = b1 * x - a1 * y + z2[channel]
            z2[channel] = b2 * x - a2 * y
            return y
        }

        protected fun use(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
            this.b0 = (b0 / a0).toFloat()
            this.b1 = (b1 / a0).toFloat()
            this.b2 = (b2 / a0).toFloat()
            this.a1 = (a1 / a0).toFloat()
            this.a2 = (a2 / a0).toFloat()
        }

        protected fun angle(hz: Float, rate: Int) = 2 * PI * (hz / rate).coerceAtMost(0.45f)
    }

    private class Shelf(private val low: Boolean) : Filter() {
        fun set(hz: Float, db: Float, rate: Int) {
            on = db != 0f
            val a = 10.0.pow(db / 40.0)
            val w = angle(hz, rate)
            val c = cos(w)
            val g = if (low) 1 else -1
            val k = 2 * sqrt(a) * (sin(w) / 2 * sqrt(2.0))
            use(
                a * ((a + 1) - g * (a - 1) * c + k),
                g * 2 * a * ((a - 1) - g * (a + 1) * c),
                a * ((a + 1) - g * (a - 1) * c - k),
                (a + 1) + g * (a - 1) * c + k,
                -g * 2 * ((a - 1) + g * (a + 1) * c),
                (a + 1) + g * (a - 1) * c - k,
            )
        }
    }

    private class Peak : Filter() {
        fun set(hz: Float, db: Float, rate: Int) {
            on = db != 0f
            val a = 10.0.pow(db / 40.0)
            val w = angle(hz, rate)
            val alpha = sin(w) / 1.6
            use(1 + alpha * a, -2 * cos(w), 1 - alpha * a, 1 + alpha / a, -2 * cos(w), 1 - alpha / a)
        }
    }

    /**
     * A low-pass whose cutoff can move while it plays without a click (a state variable
     * filter: what it remembers is the sound, whatever the cutoff).
     */
    private class LowPass {
        private var a1 = 0f
        private var a2 = 0f
        private var a3 = 0f
        private val one = FloatArray(2)
        private val two = FloatArray(2)

        fun set(hz: Float, q: Float, rate: Int) {
            val g = tan(PI * (hz / rate).coerceAtMost(0.45f)).toFloat()
            a1 = 1f / (1f + g * (g + 1f / q))
            a2 = g * a1
            a3 = g * a2
        }

        /** As if [left] and [right] had been held for long. */
        fun settle(left: Float, right: Float) {
            one.fill(0f)
            two[0] = left
            two[1] = right
        }

        fun run(x: Float, channel: Int): Float {
            val v3 = x - two[channel]
            val v1 = a1 * one[channel] + a2 * v3
            val v2 = two[channel] + a2 * one[channel] + a3 * v3
            one[channel] = 2 * v1 - one[channel]
            two[channel] = 2 * v2 - two[channel]
            return v2
        }
    }

    /** A room: eight combs side by side, then four all-passes (as in Freeverb). */
    private class Room(rate: Int, spread: Int) {
        private val combs = Array(COMBS.size) { FloatArray((COMBS[it] + spread) * rate / 44_100) }
        private val combAt = IntArray(combs.size)
        private val combLow = FloatArray(combs.size)
        private val passes = Array(PASSES.size) { FloatArray((PASSES[it] + spread) * rate / 44_100) }
        private val passAt = IntArray(passes.size)

        fun clear() {
            combs.forEach { it.fill(0f) }
            combLow.fill(0f)
            passes.forEach { it.fill(0f) }
        }

        fun run(x: Float): Float {
            var out = 0f
            for (c in combs.indices) {
                val line = combs[c]
                val at = combAt[c]
                val y = line[at]
                combLow[c] = y * 0.72f + combLow[c] * 0.28f
                line[at] = x + combLow[c] * 0.875f
                combAt[c] = if (at + 1 == line.size) 0 else at + 1
                out += y
            }
            for (p in passes.indices) {
                val line = passes[p]
                val at = passAt[p]
                val y = line[at]
                line[at] = out + y * 0.5f
                passAt[p] = if (at + 1 == line.size) 0 else at + 1
                out = y - out
            }
            return out * ROOM_GAIN
        }

        private companion object {
            val COMBS = intArrayOf(1557, 1617, 1491, 1422, 1277, 1356, 1188, 1116)
            val PASSES = intArrayOf(225, 556, 441, 341)
            const val ROOM_GAIN = 0.09f
        }
    }

    companion object {
        private const val BASS = 0
        private const val TREBLE = 1
        private const val VOICE = 2
        private const val REVERB = 3
        private const val ECHO = 4
        private const val ORBIT = 5
        private const val MUFFLE = 6
        private const val LESS_VOCALS = 7
        private const val TAPE = 8
        private const val ROOM_DB = 9
        private const val PARTS = 10

        /** Frames between two steps of a change. */
        private const val BLOCK = 64
        private const val GLIDE_S = 0.05f

        private const val BASS_HZ = 105f
        private const val TREBLE_HZ = 7_000f
        private const val VOICE_HZ = 2_600f
        private const val MUFFLE_OPEN_HZ = 18_000f
        private const val MUFFLE_CLOSED_HZ = 650f
        /** The bass and the kick drum are in the middle too: they stay in Karaoke. */
        private const val KEEP_MIDDLE_BELOW_HZ = 170f
        private const val ECHO_S = 0.34f
        /** One turn around the head. */
        private const val ORBIT_S = 9.0
        private const val ORBIT_WIDTH = 0.92f
        private const val CEILING = 0.96f
        private const val LIMIT_BACK_S = 0.15f
    }
}
