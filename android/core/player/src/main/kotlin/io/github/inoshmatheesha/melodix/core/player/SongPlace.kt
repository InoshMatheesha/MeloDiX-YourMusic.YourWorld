package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.nio.ByteBuffer

/**
 * What a player is sounding right now, to the sample, for the [Crossfader].
 *
 * The player's own position is an estimate that can be 0.2 s off (and more after a jump in
 * some formats), which is enough to hear a syllable twice when one player takes over from
 * another. This counts the samples the speaker track really played instead, and keeps the
 * last seconds of sound, so two players can be compared by what they sound ([SongMatch]).
 *
 * It can also move the player's sound by some samples ([shiftBy]). That is heard as a
 * jump, so it is only for a muted player.
 */
@UnstableApi
internal class SongPlace {
    @Volatile private var output: CountingOutput? = null

    /** Keeps the sound for [heard]. Only on while a crossfade is near. */
    @Volatile var listening = false

    /** Changes when the player starts anew (another song, a jump): counts then start over. */
    val run: Any? get() = output

    /** The sample that is sounding now, counted from the start of this [run]. */
    fun now(): Long? = output?.now()

    /** False while the sound still has to get to where [shiftBy] moved it. */
    val settled: Boolean get() = output?.settled ?: false

    /** Moves the sound [samples] further into the song (below 0: back, by a short silence). */
    fun shiftBy(samples: Long) {
        output?.shiftBy(samples)
    }

    /** The sound since [listening], up to a bit ahead of [now]. */
    fun heard(): Heard? = output?.heard()

    /** Sound (one channel) that starts at sample [from] of its [run]. */
    class Heard(val run: Any, val rate: Int, val from: Long, val sound: ShortArray)

    /** Makes the speaker tracks as usual, and keeps this up to date. */
    fun tracks(context: Context): AudioOutputProvider =
        object : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val track = super.getAudioOutput(config)
                // Plain samples, which all songs are played as. Anything else goes without a crossfade.
                if (track !is AudioTrackAudioOutput || config.encoding != C.ENCODING_PCM_16BIT) return track
                return CountingOutput(track, config).also { output = it }
            }
        }

    /** Written to by the playback thread, read by others. */
    private inner class CountingOutput(
        private val track: AudioTrackAudioOutput,
        config: AudioOutputProvider.OutputConfig,
    ) : ForwardingAudioOutput(track) {
        private val rate = config.sampleRate
        private val channels = Integer.bitCount(config.channelMask)
        private val frameBytes = channels * Short.SIZE_BYTES

        /** Samples given to the track so far. */
        private var written = 0L

        private val lock = Any()
        /** Samples still to leave out (above 0) or to hold back with silence (below 0). */
        private var toShift = 0L
        /** The moved sound starts at this sample of the track. */
        @Volatile private var shiftedFrom = 0L
        /** Samples left out minus silence added. */
        @Volatile private var shifted = 0L
        private var silence: ByteBuffer? = null

        /** The last sound, as a ring: sample n is at n % size. */
        private var ring = ShortArray(0)
        private var ringFrom = 0L
        private var ringTo = 0L

        val settled: Boolean get() = synchronized(lock) { toShift == 0L } && played() >= shiftedFrom

        fun now(): Long = played() + shifted

        fun shiftBy(samples: Long) = synchronized(lock) { toShift += samples }

        fun heard(): Heard? = synchronized(lock) {
            if (ringTo == ringFrom) return null
            Heard(this, rate, ringFrom, ShortArray((ringTo - ringFrom).toInt()) { ring[((ringFrom + it) % ring.size).toInt()] })
        }

        /** Samples the track played (Android counts in 32 bits without a sign). */
        private fun played(): Long = track.audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            if (!shift(buffer, encodedAccessUnitCount, presentationTimeUs)) return false
            if (!buffer.hasRemaining()) return true
            val sound = buffer.duplicate().order(buffer.order())
            val done = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
            sound.limit(buffer.position())
            keep(sound)
            written += sound.remaining() / frameBytes
            return done
        }

        private fun keep(sound: ByteBuffer) = synchronized(lock) {
            if (!listening) {
                ring = ShortArray(0)
                ringFrom = 0
                ringTo = 0
                return
            }
            if (ring.isEmpty()) ring = ShortArray(rate * KEEP_S)
            val at = written + shifted
            // Not the sample after the last one: the sound was moved in between.
            if (at != ringTo) ringFrom = at
            val frames = sound.remaining() / frameBytes
            for (i in 0 until frames) ring[((at + i) % ring.size).toInt()] = sound.getShort(sound.position() + i * frameBytes)
            ringTo = at + frames
            ringFrom = maxOf(ringFrom, ringTo - ring.size)
        }

        /** Does what [shiftBy] asked for. False while the track has no room for the silence yet. */
        private fun shift(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            val ask = synchronized(lock) { toShift }
            if (ask == 0L) return true
            val moved: Long
            if (ask > 0) {
                moved = minOf(ask, (buffer.remaining() / frameBytes).toLong())
                buffer.position(buffer.position() + (moved * frameBytes).toInt())
            } else {
                val quiet = silence ?: ByteBuffer.allocateDirect((-ask * frameBytes).toInt()).also { silence = it }
                val before = quiet.remaining()
                super.write(quiet, encodedAccessUnitCount, presentationTimeUs)
                moved = -((before - quiet.remaining()) / frameBytes).toLong()
                written -= moved
                if (!quiet.hasRemaining()) silence = null
            }
            shifted += moved
            shiftedFrom = written
            return synchronized(lock) {
                toShift -= moved
                toShift >= 0
            }
        }

        // The player does not know that its sound was moved.
        override fun getPositionUs(): Long = super.getPositionUs() + shifted * C.MICROS_PER_SECOND / rate

        override fun flush() {
            // The track counts from 0 again: a new run, so a new output.
            output = null
            super.flush()
        }

        override fun release() {
            if (output === this) output = null
            super.release()
        }
    }

    private companion object {
        /** Seconds of sound kept. */
        const val KEEP_S = 6
    }
}

/** The player's usual parts, with [SongPlace], the effects of [sound] and [last] a look at what comes out. */
@UnstableApi
internal open class SongPlaceRenderers(
    context: Context,
    private val place: SongPlace,
    private val sound: () -> SoundMix = { SoundMix.Original },
    private vararg val last: AudioProcessor,
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessorChain(SoundChain(sound, *last))
        .setAudioOutputProvider(place.tracks(context))
        .build()
}
