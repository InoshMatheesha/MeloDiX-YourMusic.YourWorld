package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The sound preset or own mix (the Sound sheet in Now Playing). Shared by the app and the
 * playback service (same process), and kept across restarts.
 */
@Singleton
class SoundSetting internal constructor(private val prefs: SharedPreferences) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    private val _choice = MutableStateFlow(read())
    val choice: StateFlow<SoundChoice> = _choice.asStateFlow()

    private val _comparing = MutableStateFlow(false)

    /** True while the original is played to compare. Not saved. */
    val comparing: StateFlow<Boolean> = _comparing.asStateFlow()

    fun compare(on: Boolean) {
        _comparing.value = on
    }

    /** What should be heard right now. Read on any thread. */
    fun heard(): SoundMix = if (_comparing.value) SoundMix.Original else _choice.value.mix

    fun pick(preset: SoundPreset) = change { it.copy(preset = preset, strength = 1f, original = false) }

    /** Back to the mix the user made. */
    fun pickOwn() = change { it.copy(preset = null, original = false) }

    fun setStrength(strength: Float) = change { it.copy(strength = strength.coerceIn(0f, 1f)) }

    /** Changes the sound by hand, starting from what is heard now. */
    fun tune(change: (SoundMix) -> SoundMix) =
        change { SoundChoice(own = change(it.mix).normalized()) }

    /** Back to the original sound. The user's own mix is kept for later. */
    fun reset() = change { it.copy(preset = null, original = true) }

    private fun change(to: (SoundChoice) -> SoundChoice) {
        _choice.update(to)
        val now = _choice.value
        prefs.edit()
            .putString(KEY_PRESET, now.preset?.name)
            .putFloat(KEY_STRENGTH, now.strength)
            .putString(KEY_OWN, now.own.values().joinToString(","))
            .putBoolean(KEY_ORIGINAL, now.original)
            .apply()
    }

    private fun read() = SoundChoice(
        preset = prefs.getString(KEY_PRESET, null)?.let { name -> SoundPreset.entries.firstOrNull { it.name == name } },
        strength = prefs.getFloat(KEY_STRENGTH, 1f).coerceIn(0f, 1f),
        own = prefs.getString(KEY_OWN, null)
            ?.split(",")?.map { it.toFloatOrNull() ?: Float.NaN }
            ?.let { SoundMix.of(it.toFloatArray()).normalized() }
            ?: SoundMix.Original,
        original = prefs.getBoolean(KEY_ORIGINAL, false),
    )

    private companion object {
        const val PREFS = "melodix_player"
        const val KEY_PRESET = "sound_preset"
        const val KEY_STRENGTH = "sound_strength"
        const val KEY_OWN = "sound_own"
        const val KEY_ORIGINAL = "sound_original"
    }
}
