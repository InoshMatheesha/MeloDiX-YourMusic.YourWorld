package io.github.inoshmatheesha.melodix.feature.player

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The phone's media volume, 0..1, kept up to date while shown. A phone has volume
 * buttons, so like the old app the player has no slider: it shows the level and a tap
 * opens Android's own volume panel ([showVolumePanel]).
 */
@Composable
internal fun rememberMediaVolume(): State<Float> {
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val level = remember(audio) { mutableFloatStateOf(audio.musicLevel()) }
    DisposableEffect(audio) {
        // Volume changes are written to the system settings, so watching those catches
        // the buttons, the panel and Bluetooth devices alike.
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                level.floatValue = audio.musicLevel()
            }
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        level.floatValue = audio.musicLevel()
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return level
}

/** Opens Android's volume panel for music, without changing the volume. */
internal fun showVolumePanel(context: Context) {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
}

private fun AudioManager.musicLevel(): Float {
    val max = getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
}
