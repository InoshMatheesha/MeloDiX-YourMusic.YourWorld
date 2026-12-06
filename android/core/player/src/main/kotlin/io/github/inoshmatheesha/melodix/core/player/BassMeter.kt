package io.github.inoshmatheesha.melodix.core.player

import android.os.SystemClock
import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Listens to the bass of what is playing, for Now Playing's pulsing cover.
 *
 * The player hands every piece of decoded audio to handleBuffer (on its playback
 * thread) just before it goes to the speaker. No microphone and no permission: this is
 * the app's own audio. For every 10 ms it keeps:
 * - the bass level, 0..1: a low-pass filter (~120 Hz) and the loudness of what is left,
 *   divided by the recent loudest so quiet and loud songs pulse alike;
 * - how many kicks (sudden bass hits) there have been so far.
 *
 * Audio is handed over a little before it is heard (it waits in the speaker's buffer),
 * so [level] and [kicks] look back by that delay: the cover moves with the sound.
 * Written on the playback thread, read on the main thread; a stale read only means a
 * pulse one frame late, so plain volatile fields are enough.
 */
@Singleton
class BassMeter @Inject constructor() {

    /** The time in ms (a test sets its own clock). */
    internal var clock: () -> Long = { SystemClock.uptimeMillis() }

    // Format of the audio (set on flush).
    @Volatile private var sampleRate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var windowFrames = 0
    private var filterA = 0f

    // Filter and window state (playback thread only).
    private var low1 = 0f
    private var low2 = 0f
    private var sum = 0.0
    private var inWindow = 0
    private var reference = MIN_REFERENCE
    private var average = 0f
    private var lastKickWindow = -1000L
    private var kickTotal = 0L

    // What was measured, one entry per window, in a ring.
    private val levels = FloatArray(RING)
    private val kickCounts = LongArray(RING)
    @Volatile private var windows = 0L
    @Volatile private var framesIn = 0L
    @Volatile private var lastAudioAt = 0L

    /** Audio waiting in the speaker's buffer, in frames (from the player, see [onOutputBuffer]). */
    @Volatile private var bufferedFrames = 0L

    /** New audio format, or a seek: start counting again. (From [BassTapRenderers].) */
    internal fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        // A seek or a new format: start counting again.
        this.channels = channelCount
        this.encoding = encoding
        windowFrames = (sampleRateHz / WINDOWS_PER_SECOND).coerceAtLeast(1)
        filterA = (1 - exp(-2.0 * Math.PI * CUTOFF_HZ / sampleRateHz.coerceAtLeast(1))).toFloat()
        low1 = 0f
        low2 = 0f
        sum = 0.0
        inWindow = 0
        average = 0f
        framesIn = 0
        windows = 0
        lastKickWindow = -1000
        sampleRate = sampleRateHz
    }

    /** A piece of decoded audio about to be played. (From [BassTapRenderers].) */
    internal fun handleBuffer(buffer: ByteBuffer) {
        val ch = channels
        if (ch <= 0 || sampleRate <= 0) return
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val frames = data.remaining() / (bytesPerSample * ch)
        for (f in 0 until frames) {
            // Both speakers mixed into one.
            var mono = 0f
            for (c in 0 until ch) {
                mono += if (bytesPerSample == 2) data.getShort() / 32768f else data.getFloat()
            }
            mono /= ch
            // Two gentle low-pass steps: only the bass and the kick drum get through.
            low1 += filterA * (mono - low1)
            low2 += filterA * (low1 - low2)
            sum += low2 * low2
            if (++inWindow == windowFrames) closeWindow()
        }
        framesIn += frames
        lastAudioAt = clock()
    }

    private fun closeWindow() {
        val rms = sqrt(sum / inWindow).toFloat()
        sum = 0.0
        inWindow = 0
        // The loudest bass lately: rises at once, falls slowly (about 4 s).
        reference = max(rms, max(MIN_REFERENCE, reference * REFERENCE_FALL))
        val level = (rms / reference).coerceIn(0f, 1f)
        // A kick: well above the bass of the last ~150 ms, and not right after another.
        val window = windows
        if (level > KICK_FLOOR && level > average * KICK_RISE && window - lastKickWindow >= KICK_GAP_WINDOWS) {
            kickTotal++
            lastKickWindow = window
        }
        average += (level - average) * AVERAGE_SPEED
        val slot = (window % RING).toInt()
        levels[slot] = level
        kickCounts[slot] = kickTotal
        windows = window + 1
    }

    /**
     * The player made its speaker buffer: [bytes] long for this format. Audio waits
     * there before it is heard, so the meter looks back by that much.
     */
    fun onOutputBuffer(bytes: Int, sampleRateHz: Int, channelConfig: Int, encoding: Int) {
        val channelCount = Integer.bitCount(channelConfig).coerceAtLeast(1)
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        if (sampleRateHz > 0) bufferedFrames = bytes.toLong() / (channelCount * bytesPerSample)
    }

    /** The window being heard right now, or -1 when there is none. */
    private fun heardWindow(): Long {
        val rate = sampleRate
        val count = windows
        val frames = windowFrames
        if (rate <= 0 || count == 0L || frames <= 0) return -1
        val delay = (if (bufferedFrames > 0) bufferedFrames else rate * DEFAULT_BUFFER_MS / 1000) +
            rate * EXTRA_DELAY_MS / 1000
        val heard = ((framesIn - delay) / frames).coerceAtMost(count - 1)
        return if (heard < 0 || count - heard > RING) -1 else heard
    }

    /** The bass being heard now, 0..1. Cheap: meant for every frame. */
    fun level(): Float {
        val window = heardWindow()
        return if (window < 0) 0f else levels[(window % RING).toInt()]
    }

    /** How many kicks have been heard so far: when it goes up, the bass just hit. */
    fun kicks(): Long {
        val window = heardWindow()
        return if (window < 0) 0 else kickCounts[(window % RING).toInt()]
    }

    /** Whether audio came through lately. When not (a stream the meter cannot read), the cover breathes instead. */
    fun hasSignal(): Boolean = windows > 0 && clock() - lastAudioAt < SIGNAL_TIMEOUT_MS

    private companion object {
        const val WINDOWS_PER_SECOND = 100
        const val CUTOFF_HZ = 120.0
        /** About 10 s of windows. */
        const val RING = 1024
        const val MIN_REFERENCE = 0.02f
        const val REFERENCE_FALL = 0.9975f
        const val AVERAGE_SPEED = 0.07f
        const val KICK_FLOOR = 0.42f
        const val KICK_RISE = 1.45f
        /** At most about four kicks a second. */
        const val KICK_GAP_WINDOWS = 24L
        /** The speaker buffer when the player has not said (Android's usual size). */
        const val DEFAULT_BUFFER_MS = 250L
        /** The phone's own output delay after the buffer, roughly. */
        const val EXTRA_DELAY_MS = 40L
        const val SIGNAL_TIMEOUT_MS = 1_500L
    }
}
