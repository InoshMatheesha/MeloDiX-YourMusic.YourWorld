package io.github.inoshmatheesha.melodix

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import dagger.hilt.android.AndroidEntryPoint
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.core.ui.theme.rememberSystemReduceMotion
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.data.update.AppUpdates
import io.github.inoshmatheesha.melodix.feature.player.rememberCoverAccentHue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.inoshmatheesha.melodix.core.data.importer.OldAppData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.inoshmatheesha.melodix.ui.MelodixAppShell
import javax.inject.Inject

/** The only activity. Draws edge-to-edge; the whole UI is Compose. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var player: PlayerConnection

    /** Liked songs, for the mini player's heart. */
    @Inject lateinit var liked: LikedSongs

    @Inject lateinit var settings: SettingsRepository

    // Lazy: it brings the HTTP client, and it is only needed 8 s after start-up.
    @Inject lateinit var updates: dagger.Lazy<AppUpdates>

    // Lazy: only needed once, on the first start after updating from the old Melodix.
    @Inject lateinit var oldApp: dagger.Lazy<OldAppData>

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        // Dark-only app: light icons on transparent system bars.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent {
            val prefs by settings.settings.collectAsStateWithLifecycle()
            MelodixTheme(
                reduceMotion = prefs.reduceMotion || rememberSystemReduceMotion(),
                accentHue = accentHue(prefs),
            ) {
                MelodixAppShell(versionName = BuildConfig.VERSION_NAME, player = player, liked = liked)
            }
        }
        // Connect to the player once the first frame is up (it shows the mini player if
        // music is already playing). Never before: the first frame comes first.
        window.decorView.postDelayed({ player.connect() }, CONNECT_DELAY_MS)
        // Look for a new version (at most once a day, if allowed) well after start-up.
        if (savedInstanceState == null) window.decorView.postDelayed({ updates.get().checkIfDue() }, UPDATE_CHECK_DELAY_MS)
        if (savedInstanceState == null) bringOverOldApp()
    }

    /**
     * The first start after updating from the old Melodix: its liked songs, playlists,
     * history and stats come over by themselves (see [OldAppData]), then a short note.
     */
    private fun bringOverOldApp() {
        lifecycleScope.launch {
            val brought = withContext(Dispatchers.IO) {
                runCatching { oldApp.get().bringOver() }
                    .onFailure { Log.w("MelodixOldApp", "Could not bring the old app's data over", it) }
                    .getOrNull()
            } ?: return@launch
            val text = getString(R.string.old_app_brought_over, brought.liked, brought.playlistsNew + brought.playlistsTopped)
            Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
        }
    }

    /** The fixed accent, or the playing song's cover colour when that is switched on. */
    @Composable
    private fun accentHue(prefs: AppSettings): Float {
        val fixed = prefs.accent.hue
        if (!prefs.accentFromCover) return fixed
        val state by player.state.collectAsStateWithLifecycle()
        return rememberCoverAccentHue(state.track?.artworkUrl) ?: fixed
    }

    private companion object {
        const val CONNECT_DELAY_MS = 300L
        const val UPDATE_CHECK_DELAY_MS = 8_000L
    }
}
