package io.github.inoshmatheesha.melodix.core.data.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.model.Accent
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app's settings, saved on the phone. They are read once, straight away (a tiny
 * file), so the first frame already has the right theme and the player the right
 * quality; every change is saved in the background.
 */
@Singleton
class SettingsRepository internal constructor(
    private val prefs: SharedPreferences,
    private val onMobileData: () -> Boolean,
) : PlaybackPrefs {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE),
        onMobileData = {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            cm?.isActiveNetworkMetered == true
        },
    )

    private val _settings = MutableStateFlow(read(prefs))

    /** The settings now, and every change. */
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** Changes some settings, e.g. `update { it.copy(showLyrics = false) }`. */
    fun update(change: (AppSettings) -> AppSettings) {
        _settings.update { old ->
            val new = change(old).normalized()
            if (new != old) write(prefs, new)
            new
        }
    }

    override fun streamQuality(): AudioQuality {
        val s = _settings.value
        return if (s.dataSaver && onMobileData()) AudioQuality.DataSaver else s.audioQuality
    }

    override fun crossfadeMs(): Long = _settings.value.crossfadeSeconds * 1000L

    override fun songOnly(): Boolean = _settings.value.songOnly

    /** True while data saver should hold back extra downloads (lyrics prefetch, ...). */
    override fun savingData(): Boolean = _settings.value.dataSaver && onMobileData()

    // --- Small things that are not settings, but live in the same file. ---

    /** When updates were last looked for (wall clock ms). */
    var lastUpdateCheck: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        set(value) = prefs.edit { putLong(KEY_LAST_UPDATE_CHECK, value) }

    /** The newest version the in-app update island has shown (it shows each version once). */
    var updateShownVersion: String
        get() = prefs.getString(KEY_UPDATE_SHOWN, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_UPDATE_SHOWN, value) }

    /** The newest version an update notification was posted for (once per version). */
    var updateNotifiedVersion: String
        get() = prefs.getString(KEY_UPDATE_NOTIFIED, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_UPDATE_NOTIFIED, value) }

    /** Remembers an imported file, so its plays are never counted twice. False if it was already imported. */
    fun markImported(fileKey: String): Boolean {
        val done = prefs.getStringSet(KEY_IMPORTS, emptySet()).orEmpty()
        if (fileKey in done) return false
        prefs.edit { putStringSet(KEY_IMPORTS, done + fileKey) }
        return true
    }

    fun wasImported(fileKey: String): Boolean = fileKey in prefs.getStringSet(KEY_IMPORTS, emptySet()).orEmpty()

    internal companion object {
        const val FILE = "melodix_settings"
        private const val KEY_LAST_UPDATE_CHECK = "last_update_check"
        private const val KEY_IMPORTS = "imported_files"
        private const val KEY_UPDATE_SHOWN = "update_shown_version"
        private const val KEY_UPDATE_NOTIFIED = "update_notified_version"

        fun read(prefs: SharedPreferences): AppSettings {
            val d = AppSettings()
            return AppSettings(
                accentFromCover = prefs.getBoolean("accent_from_cover", d.accentFromCover),
                accent = enumOr(prefs.getString("accent", null), d.accent),
                audioQuality = enumOr(prefs.getString("audio_quality", null), d.audioQuality),
                dataSaver = prefs.getBoolean("data_saver", d.dataSaver),
                crossfadeSeconds = prefs.getInt("crossfade_s", d.crossfadeSeconds),
                songOnly = prefs.getBoolean("song_only", d.songOnly),
                showLyrics = prefs.getBoolean("show_lyrics", d.showLyrics),
                bassPulse = prefs.getBoolean("bass_pulse", d.bassPulse),
                pulseStrength = prefs.getFloat("pulse_strength", d.pulseStrength),
                reduceMotion = prefs.getBoolean("reduce_motion", d.reduceMotion),
                checkUpdates = prefs.getBoolean("check_updates", d.checkUpdates),
            ).normalized()
        }

        fun write(prefs: SharedPreferences, s: AppSettings) = prefs.edit {
            putBoolean("accent_from_cover", s.accentFromCover)
            putString("accent", s.accent.name)
            putString("audio_quality", s.audioQuality.name)
            putBoolean("data_saver", s.dataSaver)
            putInt("crossfade_s", s.crossfadeSeconds)
            putBoolean("song_only", s.songOnly)
            putBoolean("show_lyrics", s.showLyrics)
            putBoolean("bass_pulse", s.bassPulse)
            putFloat("pulse_strength", s.pulseStrength)
            putBoolean("reduce_motion", s.reduceMotion)
            putBoolean("check_updates", s.checkUpdates)
        }

        /** Values from an old or edited file kept in range. */
        fun AppSettings.normalized(): AppSettings = copy(
            crossfadeSeconds = crossfadeSeconds.coerceIn(0, AppSettings.MAX_CROSSFADE_SECONDS),
            pulseStrength = pulseStrength.coerceIn(0f, 1f),
        )

        private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: fallback
    }
}
