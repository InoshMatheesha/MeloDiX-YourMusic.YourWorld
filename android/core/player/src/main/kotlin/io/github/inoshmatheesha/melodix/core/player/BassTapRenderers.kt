package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor

/**
 * The player's usual parts, with one addition: a tap on the decoded audio that feeds
 * the [BassMeter]. The tap only reads the audio; the sound is not changed.
 */
@UnstableApi
internal class BassTapRenderers(context: Context, private val meter: BassMeter) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(
            arrayOf(
                TeeAudioProcessor(
                    object : TeeAudioProcessor.AudioBufferSink {
                        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) =
                            meter.flush(sampleRateHz, channelCount, encoding)

                        override fun handleBuffer(buffer: java.nio.ByteBuffer) = meter.handleBuffer(buffer)
                    },
                ),
            ),
        )
        .build()
}
