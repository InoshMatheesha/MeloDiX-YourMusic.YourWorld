package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer

/**
 * The main player's parts, with one addition: a tap on the decoded audio that feeds
 * the [BassMeter]. The tap only reads the audio; the sound is not changed.
 */
@UnstableApi
internal class BassTapRenderers(context: Context, meter: BassMeter, place: SongPlace) : SongPlaceRenderers(
    context,
    place,
    TeeAudioProcessor(
        object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) =
                meter.flush(sampleRateHz, channelCount, encoding)

            override fun handleBuffer(buffer: ByteBuffer) = meter.handleBuffer(buffer)
        },
    ),
)
