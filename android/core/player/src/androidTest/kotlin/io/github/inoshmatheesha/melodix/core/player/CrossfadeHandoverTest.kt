package io.github.inoshmatheesha.melodix.core.player

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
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
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Listens to a real crossfade: records what the device plays while one song hands over
 * to the next, and checks that the old song neither repeats nor skips a piece.
 *
 * The "song" is noise, so every recorded moment matches exactly one place in it. The
 * next song is silent, so only the old song's ending is heard after the hand-over. It is
 * tried in the formats songs are streamed in, encoded on the device.
 */
@UnstableApi
@SuppressLint("MissingPermission")
@RunWith(AndroidJUnit4::class)
class CrossfadeHandoverTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.context
    private val dir: File = instrumentation.targetContext.cacheDir
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val song = Random(7).let { r -> ShortArray(RATE * SONG_S) { r.nextInt(-9000, 9000).toShort() } }

    @Before
    fun allowRecordingTheOutput() {
        assumeTrue("A test can record the output from Android 10 on", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        instrumentation.uiAutomation.adoptShellPermissionIdentity()
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { scope.cancel() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) instrumentation.uiAutomation.dropShellPermissionIdentity()
    }

    @Test
    fun plainAudio() = check(wav("song.wav", song))

    @Test
    fun aac() = check(encode("song.m4a", MediaFormat.MIMETYPE_AUDIO_AAC, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4))

    @Test
    fun opus() {
        check(encode("song.ogg", MediaFormat.MIMETYPE_AUDIO_OPUS, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG))
    }

    /** After a jump, some decoders (Opus) sound another moment than they say. */
    @Test
    fun afterAJumpInTheSong() {
        check(encode("song.ogg", MediaFormat.MIMETYPE_AUDIO_OPUS, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG), jumpFromMs = 5_000)
    }

    /**
     * Any other format, by hand: encode the song.wav a run leaves in the test app's cache,
     * put the result next to it and pass its name (`-e song song.mp3`).
     */
    @Test
    fun givenFile() {
        val name = InstrumentationRegistry.getArguments().getString("song")
        assumeTrue("No file given", name != null)
        check(File(dir, name!!))
    }

    /** The user jumps to just before the fade: little time to get the tail ready. */
    @Test
    fun startedShortlyBeforeTheFade() = check(wav("song.wav", song), startMs = 31_500, beforeS = 2, afterS = 6)

    /** With a sound preset, the two players still have to be at the same moment. */
    @Test
    fun slowedReverb() = check(SoundPreset.SlowedReverb)

    @Test
    fun nightcore() = check(SoundPreset.Nightcore)

    @Test
    fun orbit() = check(SoundPreset.Orbit)

    @Test
    fun deepBass() = check(SoundPreset.DeepBass)

    /** The tempo changes by joining pieces, which the two players cut in other places. */
    @Test
    fun workout() = check(SoundPreset.Workout)

    @Test
    fun practice() = check(SoundPreset.Practice)

    private fun check(preset: SoundPreset) {
        mix = preset.mix
        // The fade starts 8 s into the recording, as without a preset.
        check(wav("song.wav", song), startMs = (SONG_S * 1_000 - 14_000 * mix.playbackSpeed).toLong())
    }

    private var mix = SoundMix.Original

    /** The song as it sounds with the speed of [mix] (a changed tempo leaves its pieces as they are). */
    private val reference: ShortArray by lazy {
        val v = mix.playbackPitch
        ShortArray((song.size / v).toInt() - 1) {
            val at = it * v.toDouble()
            val i = at.toInt()
            (song[i] + (song[i + 1] - song[i]) * (at - i)).toInt().toShort()
        }
    }

    /** Several runs: where the hand-over lands between two position checks is chance. */
    private fun check(songFile: File, startMs: Long = 26_000, beforeS: Int = 7, afterS: Int = 10, jumpFromMs: Long? = null) {
        val silence = wav("silence.wav", ShortArray(RATE * SONG_S))
        val runs = if (mix == SoundMix.Original) RUNS else RUNS_WITH_PRESET
        val jumps = (0 until runs).map { run ->
            var heard: ShortArray
            var tries = 0
            do {
                heard = record(songFile, silence, startMs + run * 47, seconds = afterS + 1, jumpFromMs)
                val dropout = hasDropout(heard, RATE * beforeS, RATE * afterS)
                // An emulator loses a block of sound now and then. One that is always there is ours.
                if (dropout) Log.w(TAG, "The sound dropped out")
                assertTrue("The sound drops out every time", !dropout || ++tries < MAX_TRIES)
            } while (dropout)
            File(dir, "heard-${songFile.extension}-$run.pcm").writeBytes(bytes(heard))
            jumpMs(heard, RATE * beforeS, RATE * afterS)
                .also { Log.i(TAG, "${songFile.name}, run $run: the song jumped by $it ms at the hand-over") }
        }
        assertTrue("Jumps at the hand-over (ms, minus = repeated): $jumps", jumps.all { abs(it) <= if (mix.tempo == 1f) MAX_JUMP_MS else MAX_STRETCHED_JUMP_MS })
    }

    private fun record(songFile: File, next: File, startMs: Long, seconds: Int, jumpFromMs: Long?): ShortArray {
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build(),
            )
            .setBufferSizeInBytes(RATE * 4)
            .build()
        val stereo = ShortArray(RATE * seconds * 2)
        recorder.startRecording()
        val reader = thread {
            var at = 0
            while (at < stereo.size) {
                val n = recorder.read(stereo, at, minOf(4096, stereo.size - at))
                if (n <= 0) break
                at += n
            }
        }
        lateinit var main: ExoPlayer
        lateinit var crossfader: Crossfader
        instrumentation.runOnMainSync {
            val place = SongPlace()
            main = player(place)
            main.playbackParameters = PlaybackParameters(mix.playbackSpeed, mix.playbackPitch)
            crossfader = Crossfader(main, SixSeconds, scope, place, soundChanged = { mix != SoundMix.Original }, makeTail = ::player)
            main.setMediaItems(listOf(songFile, next).map { MediaItem.Builder().setMediaId(it.name).setUri(Uri.fromFile(it)).build() })
            main.seekTo(0, jumpFromMs ?: startMs)
            main.prepare()
            main.play()
        }
        if (jumpFromMs != null) {
            Thread.sleep(700)
            instrumentation.runOnMainSync { main.seekTo(startMs) }
        }
        reader.join()
        recorder.release()
        var playing: String? = null
        instrumentation.runOnMainSync { playing = main.currentMediaItem?.mediaId }
        assertEquals("The crossfade did not start in time", next.name, playing)
        instrumentation.runOnMainSync {
            crossfader.release()
            main.release()
        }
        return ShortArray(stereo.size / 2) { stereo[it * 2] }
    }

    private fun player(place: SongPlace): ExoPlayer = ExoPlayer.Builder(context, SongPlaceRenderers(context, place, { mix }))
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            false,
        ).build()

    /** A moment (5 ms) without any sound. */
    private fun hasDropout(heard: ShortArray, from: Int, to: Int): Boolean {
        var silent = 0
        for (i in from until to) {
            silent = if (heard[i].toInt() == 0) silent + 1 else 0
            if (silent >= RATE / 200) return true
        }
        return false
    }

    /** How far the song jumped at the hand-over: below 0, a piece was heard twice. */
    private fun jumpMs(heard: ShortArray, beforeAt: Int, afterAt: Int): Double {
        val before = placeInSong(heard, beforeAt) ?: error("The song was not heard before the fade")
        val after = placeInSong(heard, afterAt) ?: error("The song was not heard during the fade")
        return ((after - before) / mix.tempo - (afterAt - beforeAt)) * 1000.0 / RATE
    }

    /** Which sample of the song is heard at [at] in the recording. */
    private fun placeInSong(heard: ShortArray, at: Int): Int? {
        var best = 0.0
        var place = -1
        val song = reference
        for (from in song.size * 9 / 20 until song.size - WINDOW) {
            var dot = 0L
            for (i in 0 until WINDOW) dot += heard[at + i] * song[from + i]
            if (dot > best) {
                best = dot.toDouble()
                place = from
            }
        }
        if (place < 0) return null
        var a = 0.0
        var b = 0.0
        for (i in 0 until WINDOW) {
            a += heard[at + i].toDouble() * heard[at + i]
            b += song[place + i].toDouble() * song[place + i]
        }
        return place.takeIf { best / sqrt(a * b) > if (mix == SoundMix.Original) 0.5 else 0.2 }
    }

    private fun encode(name: String, mime: String, container: Int): File {
        val out = File(dir, name)
        val pcm = ByteBuffer.wrap(bytes(song))
        val codec = MediaCodec.createEncoderByType(mime)
        codec.configure(
            MediaFormat.createAudioFormat(mime, RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            },
            null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
        )
        codec.start()
        val muxer = MediaMuxer(out.path, container)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var allIn = false
        while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
            val input = if (allIn) -1 else codec.dequeueInputBuffer(10_000)
            if (input >= 0) {
                val buffer = codec.getInputBuffer(input)!!
                val size = minOf(buffer.remaining(), pcm.remaining())
                val timeUs = pcm.position() / 2 * 1_000_000L / RATE
                buffer.put(pcm.duplicate().apply { limit(position() + size) })
                pcm.position(pcm.position() + size)
                allIn = !pcm.hasRemaining()
                codec.queueInputBuffer(input, 0, size, timeUs, if (allIn) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            }
            val output = codec.dequeueOutputBuffer(info, 10_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (output >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    muxer.writeSampleData(track, codec.getOutputBuffer(output)!!, info)
                }
                codec.releaseOutputBuffer(output, false)
            }
        }
        codec.release()
        muxer.stop()
        muxer.release()
        return out
    }

    private fun wav(name: String, samples: ShortArray): File = File(dir, name).apply {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(samples.size * 2)
        writeBytes(header.array() + bytes(samples))
    }

    private fun bytes(samples: ShortArray): ByteArray =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(samples) }.array()

    private object SixSeconds : PlaybackPrefs {
        override fun streamQuality() = AudioQuality.entries.first()
        override fun crossfadeMs() = 6_000L
    }

    private companion object {
        const val TAG = "CrossfadeHandoverTest"
        const val RATE = 48_000
        const val SONG_S = 40
        const val RUNS = 3
        const val RUNS_WITH_PRESET = 2
        const val MAX_TRIES = 3
        const val MAX_STRETCHED_JUMP_MS = 30.0
        const val WINDOW = 1024
        const val MAX_JUMP_MS = 3.0
    }
}
