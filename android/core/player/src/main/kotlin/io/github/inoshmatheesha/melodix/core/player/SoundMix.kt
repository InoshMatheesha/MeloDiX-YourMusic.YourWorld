package io.github.inoshmatheesha.melodix.core.player

import kotlin.math.pow

/**
 * How the music is made to sound. The defaults change nothing.
 *
 * @property speed tempo and pitch together, like a record that turns slower or faster.
 * @property tempo faster or slower, the pitch stays.
 * @property pitch higher or lower in semitones, the tempo stays.
 * @property bass louder or softer lows, in dB.
 * @property treble louder or softer highs, in dB.
 * @property voice louder or softer voices (around 2.5 kHz), in dB.
 * @property reverb the sound of a room, 0..1.
 * @property echo repeats that fade away, 0..1.
 * @property orbit the music circles around the head (headphones), 0..1.
 * @property muffle as if heard through a wall, 0..1.
 * @property lessVocals takes out what is in the middle, usually the singer, 0..1.
 * @property tape the warmth of an old tape, 0..1.
 */
data class SoundMix(
    val speed: Float = 1f,
    val tempo: Float = 1f,
    val pitch: Float = 0f,
    val bass: Float = 0f,
    val treble: Float = 0f,
    val voice: Float = 0f,
    val reverb: Float = 0f,
    val echo: Float = 0f,
    val orbit: Float = 0f,
    val muffle: Float = 0f,
    val lessVocals: Float = 0f,
    val tape: Float = 0f,
) {
    /** How fast the song goes by (what the player calls speed). */
    val playbackSpeed: Float get() = speed * tempo

    /** How high it sounds (what the player calls pitch; 1 = as it is). */
    val playbackPitch: Float get() = speed * 2f.pow(pitch / 12f)

    /** [amount] of the way from the original sound (0) to this one (1). */
    fun scaled(amount: Float): SoundMix = Original.towards(this, amount)

    fun towards(other: SoundMix, amount: Float): SoundMix {
        if (amount >= 1f) return other
        val from = values()
        val to = other.values()
        return of(FloatArray(from.size) { from[it] + (to[it] - from[it]) * amount })
    }

    /** Kept in the range of the sliders. */
    fun normalized() = SoundMix(
        speed = speed.coerceIn(SPEEDS),
        tempo = tempo.coerceIn(SPEEDS),
        pitch = pitch.coerceIn(PITCHES),
        bass = bass.coerceIn(DECIBELS),
        treble = treble.coerceIn(DECIBELS),
        voice = voice.coerceIn(DECIBELS),
        reverb = reverb.coerceIn(0f, 1f),
        echo = echo.coerceIn(0f, 1f),
        orbit = orbit.coerceIn(0f, 1f),
        muffle = muffle.coerceIn(0f, 1f),
        lessVocals = lessVocals.coerceIn(0f, 1f),
        tape = tape.coerceIn(0f, 1f),
    )

    /** All of it as numbers, in the order of the properties (see [of]). */
    fun values() = floatArrayOf(speed, tempo, pitch, bass, treble, voice, reverb, echo, orbit, muffle, lessVocals, tape)

    companion object {
        val Original = SoundMix()
        val SPEEDS = 0.5f..1.5f
        val PITCHES = -6f..6f
        val DECIBELS = -12f..12f

        /** From [values], or [Original] when they are not complete. */
        fun of(v: FloatArray): SoundMix {
            if (v.size != 12 || v.any { !it.isFinite() }) return Original
            return SoundMix(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[11])
        }
    }
}

/** The four pages of presets. */
enum class SoundGroup { Vibe, Space, Tone, Tempo }

/** The ready-made sounds, four in each group. The names are saved: do not rename them. */
enum class SoundPreset(val group: SoundGroup, val mix: SoundMix) {
    Slowed(SoundGroup.Vibe, SoundMix(speed = 0.85f, bass = 2f)),
    SlowedReverb(SoundGroup.Vibe, SoundMix(speed = 0.82f, bass = 3f, treble = -1.5f, reverb = 0.5f)),
    SpedUp(SoundGroup.Vibe, SoundMix(speed = 1.15f)),
    Nightcore(SoundGroup.Vibe, SoundMix(speed = 1.27f, bass = 2f, treble = 2f)),

    Orbit(SoundGroup.Space, SoundMix(orbit = 1f, reverb = 0.22f)),
    ConcertHall(SoundGroup.Space, SoundMix(reverb = 0.65f, treble = 1.5f)),
    Dreamy(SoundGroup.Space, SoundMix(speed = 0.94f, treble = 2f, reverb = 0.5f, echo = 0.35f)),
    NextRoom(SoundGroup.Space, SoundMix(bass = 3f, reverb = 0.2f, muffle = 0.85f)),

    DeepBass(SoundGroup.Tone, SoundMix(bass = 9f, treble = 1f)),
    ClearVoice(SoundGroup.Tone, SoundMix(bass = -3f, treble = 1.5f, voice = 5f)),
    LoFi(SoundGroup.Tone, SoundMix(speed = 0.96f, bass = 2f, reverb = 0.12f, muffle = 0.4f, tape = 0.7f)),
    Karaoke(SoundGroup.Tone, SoundMix(reverb = 0.1f, lessVocals = 1f)),

    Practice(SoundGroup.Tempo, SoundMix(tempo = 0.75f)),
    Chill(SoundGroup.Tempo, SoundMix(tempo = 0.9f)),
    Upbeat(SoundGroup.Tempo, SoundMix(tempo = 1.1f)),
    Workout(SoundGroup.Tempo, SoundMix(tempo = 1.25f, bass = 4f)),
}

/**
 * The sound that is chosen.
 *
 * @property preset the preset, or null for the user's [own] mix.
 * @property strength how much of the preset, 0..1.
 */
data class SoundChoice(
    val preset: SoundPreset? = null,
    val strength: Float = 1f,
    val own: SoundMix = SoundMix.Original,
) {
    /** Worked out once: the player asks for it all the time. */
    val mix: SoundMix = preset?.mix?.scaled(strength) ?: own

    /** Whether the music sounds any different from the original. */
    val active: Boolean = mix != SoundMix.Original
}
