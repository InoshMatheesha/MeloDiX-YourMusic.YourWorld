package io.github.inoshmatheesha.melodix.core.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * What the decoded sound goes through on its way to the speaker: first speed and pitch,
 * then the effects (so a slowed song gets a room of normal size), then [last].
 */
@UnstableApi
internal class SoundChain(sound: () -> SoundMix, private vararg val last: AudioProcessor) : AudioProcessorChain {
    private val speed = SonicAudioProcessor()
    private val effects = SoundEffects(sound)

    override fun getAudioProcessors(): Array<AudioProcessor> = arrayOf(speed, effects, *last)

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        speed.setSpeed(playbackParameters.speed)
        speed.setPitch(playbackParameters.pitch)
        effects.speed = playbackParameters.speed
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = false

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (speed.isActive) speed.getMediaDuration(playoutDuration) else playoutDuration

    override fun getSkippedOutputFrameCount() = 0L
}

/** Runs the sound through [SoundFx]. Always in the chain, so an effect starts without a gap. */
@UnstableApi
private class SoundEffects(private val sound: () -> SoundMix) : BaseAudioProcessor() {
    var speed = 1f
    private var fx: SoundFx? = null
    private var fxRate = 0
    private var mix: SoundMix? = null
    private var ended = false
    private var left = FloatArray(0)
    private var right = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        // Plain mono or stereo, which all songs are. Anything else plays without effects.
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount <= 2) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val rate = inputAudioFormat.sampleRate
        if (rate <= 0) return
        // After its end was played, the music goes on (at another speed, or the next song):
        // the reverb rings on. Otherwise it is a jump, or the start.
        val goesOn = ended && rate == fxRate
        ended = false
        val fx = fx?.takeIf { rate == fxRate } ?: SoundFx(rate).also {
            fx = it
            fxRate = rate
        }
        fx.pace = speed
        fx.placeAt(streamMetadata.positionOffsetUs / 1e6)
        if (!goesOn) {
            fx.clear()
            mix = sound().also { fx.set(it, atOnce = true) }
        }
    }

    override fun onQueueEndOfStream() {
        ended = true
    }

    override fun onReset() {
        fx = null
        fxRate = 0
        ended = false
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Players send empty buffers too, and those are one shared object: nothing to write to.
        if (!inputBuffer.hasRemaining()) return
        val out = replaceOutputBuffer(inputBuffer.remaining())
        val fx = fx
        if (fx == null) {
            out.put(inputBuffer).flip()
            return
        }
        val wanted = sound()
        if (wanted != mix) {
            mix = wanted
            fx.set(wanted)
        }
        val stereo = inputAudioFormat.channelCount == 2
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (fx.idle) {
            // Only keeps the time.
            fx.run(left, right, frames)
            out.put(inputBuffer).flip()
            return
        }
        if (left.size < frames) {
            left = FloatArray(frames)
            right = FloatArray(frames)
        }
        for (i in 0 until frames) {
            left[i] = inputBuffer.getShort() / 32768f
            right[i] = if (stereo) inputBuffer.getShort() / 32768f else left[i]
        }
        fx.run(left, right, frames)
        for (i in 0 until frames) {
            if (stereo) {
                out.putShort(sample(left[i]))
                out.putShort(sample(right[i]))
            } else {
                out.putShort(sample((left[i] + right[i]) / 2))
            }
        }
        out.flip()
    }

    private fun sample(x: Float): Short = Math.round(x * 32768f).coerceIn(-32768, 32767).toShort()
}
