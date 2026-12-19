package io.github.inoshmatheesha.melodix.core.model

/** The fixed accent colours to pick from (Settings > Theme). [hue] is 0..360. */
enum class Accent(val hue: Float) {
    Blue(209f),
    Purple(262f),
    Pink(330f),
    Red(4f),
    Orange(28f),
    Green(128f),
    Teal(174f),
}

/**
 * Everything the user can change in Settings. The defaults are what a new install gets.
 *
 * @property accentFromCover the app's accent follows the playing song's cover.
 * @property accent the fixed accent, used when [accentFromCover] is off (or the cover is grey).
 * @property audioQuality the streaming quality.
 * @property dataSaver on mobile data: stream the smallest audio and skip extra downloads.
 * @property crossfadeSeconds how long one song fades into the next; 0 = off.
 * @property songOnly skip story intros, skits and talking in music videos.
 * @property showLyrics lyrics under the controls in Now Playing; off = a bigger cover.
 * @property bassPulse the Now Playing cover pulses with the bass.
 * @property pulseStrength how strongly it pulses, 0..1.
 * @property reduceMotion no sliding or bouncing (the system setting also turns it on).
 * @property checkUpdates look for a new version on GitHub once a day.
 */
data class AppSettings(
    val accentFromCover: Boolean = false,
    val accent: Accent = Accent.Blue,
    val audioQuality: AudioQuality = AudioQuality.High,
    val dataSaver: Boolean = false,
    val crossfadeSeconds: Int = 6,
    val songOnly: Boolean = true,
    val showLyrics: Boolean = true,
    val bassPulse: Boolean = true,
    val pulseStrength: Float = 0.6f,
    val reduceMotion: Boolean = false,
    val checkUpdates: Boolean = true,
) {
    companion object {
        /** The crossfade slider's range, in seconds. */
        const val MAX_CROSSFADE_SECONDS = 12
    }
}

/** What the player needs from the settings. Read on any thread, at any time. */
interface PlaybackPrefs {
    /** The quality to stream right now (data saver on mobile data lowers it). */
    fun streamQuality(): AudioQuality

    /** How long songs overlap at a change, in ms; 0 = no crossfade. */
    fun crossfadeMs(): Long

    /** Skip the talking in music videos, so only the song is heard. */
    fun songOnly(): Boolean = true

    /** True while data saver should hold back extra downloads (getting songs ready before a tap, ...). */
    fun savingData(): Boolean = false
}
