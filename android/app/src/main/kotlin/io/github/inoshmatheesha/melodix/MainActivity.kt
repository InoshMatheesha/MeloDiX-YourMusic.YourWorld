package io.github.inoshmatheesha.melodix

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.splashscreen.SplashScreenViewProvider
import androidx.compose.foundation.layout.Box
import dagger.hilt.android.AndroidEntryPoint
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSync
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.core.ui.theme.rememberSystemReduceMotion
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.data.update.AppUpdates
import io.github.inoshmatheesha.melodix.feature.player.rememberCoverAccentHue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.core.data.update.Versions
import io.github.inoshmatheesha.melodix.update.UpdateCheckWorker
import io.github.inoshmatheesha.melodix.update.UpdateNotifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.inoshmatheesha.melodix.core.data.importer.OldAppData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.inoshmatheesha.melodix.ui.MelodixAppShell
import io.github.inoshmatheesha.melodix.ui.SplashIntro
import io.github.inoshmatheesha.melodix.ui.SplashSpot
import javax.inject.Inject

/** The only activity. Draws edge-to-edge; the whole UI is Compose. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var player: PlayerConnection

    /** Liked songs, for the mini player's heart. */
    @Inject lateinit var liked: LikedSongs

    @Inject lateinit var settings: SettingsRepository

    /** The optional account; does nothing until someone signs in. */
    @Inject lateinit var cloud: CloudSync

    // Lazy: it brings the HTTP client, and it is only needed 8 s after start-up.
    @Inject lateinit var updates: dagger.Lazy<AppUpdates>

    // Lazy: only needed once, on the first start after updating from the old Melodix.
    @Inject lateinit var oldApp: dagger.Lazy<OldAppData>

    /** A new version to show in the update island (null: none). */
    private var updateToShow by mutableStateOf<AppRelease?>(null)

    /** Goes up by one each time the Updates page should open (the update notification was tapped). */
    private var openUpdates by mutableIntStateOf(0)

    /** Where the launch screen's tile is, while the intro plays (null: no intro). */
    private var splashSpot by mutableStateOf<SplashSpot?>(null)

    /** The start-up update check has run (it waits a few seconds after start). */
    private var lookedForUpdates = false

    /** The launch screen's own view, kept until the intro's first frame covers it. */
    private var splashView: SplashScreenViewProvider? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        // A cold start ends with the intro (not after turning the phone: nothing to hand over).
        if (savedInstanceState == null) splash.setOnExitAnimationListener(::startIntro)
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
                Box {
                    MelodixAppShell(
                        versionName = BuildConfig.VERSION_NAME,
                        player = player,
                        liked = liked,
                        cloud = cloud,
                        updateToShow = updateToShow,
                        onUpdateShown = { updates.get().announced(it) },
                        openUpdates = openUpdates,
                    )
                    splashSpot?.let { spot ->
                        SplashIntro(spot, onShown = ::dropSplashView, onDone = { splashSpot = null })
                    }
                }
            }
        }
        // Connect to the player once the first frame is up (it shows the mini player if
        // music is already playing). Never before: the first frame comes first.
        window.decorView.postDelayed({ player.connect() }, CONNECT_DELAY_MS)
        // Look for a new version (at most once a day, if allowed) well after start-up.
        if (savedInstanceState == null) window.decorView.postDelayed(::lookForUpdates, UPDATE_CHECK_DELAY_MS)
        if (savedInstanceState == null && intent?.action == UpdateNotifier.ACTION_OPEN_UPDATES) openUpdates++
        if (savedInstanceState == null) bringOverOldApp()
        // Signed in: take in what the other devices did, once the app is up.
        if (savedInstanceState == null) window.decorView.postDelayed(cloud::onOpen, SYNC_DELAY_MS)
    }

    /**
     * Back in Melodix after leaving it open in the background: look again (if it's been
     * 3 hours), so a version that came out meanwhile shows in the island on Home too.
     */
    override fun onRestart() {
        super.onRestart()
        if (lookedForUpdates) updates.get().checkIfDue()
        cloud.onOpen()
    }

    /** Signed in: hand over what was heard and changed. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) cloud.onLeave()
    }

    /** The update notification was tapped while Melodix was already open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UpdateNotifier.ACTION_OPEN_UPDATES) openUpdates++
    }

    /**
     * The launch screen is done: notes where its tile is, so [SplashIntro] carries on from
     * exactly there. If the phone doesn't say, the launch screen just goes.
     */
    private fun startIntro(provider: SplashScreenViewProvider) {
        val spot = runCatching {
            val icon = provider.iconView
            val at = IntArray(2).also(icon::getLocationInWindow)
            // The icon view's centre is where the icon is, but not its size: Android draws an
            // icon without a background on a 288 dp canvas, larger than the view says.
            SplashSpot(
                centerX = at[0] + icon.width * icon.scaleX / 2f,
                centerY = at[1] + icon.height * icon.scaleY / 2f,
                size = SPLASH_ICON_DP * resources.displayMetrics.density,
            )
        }.getOrNull()
        if (spot == null || spot.size <= 0f) {
            provider.remove()
            return
        }
        splashView = provider
        splashSpot = spot
    }

    /** The intro covers the launch screen now: fade its view out quickly and let it go. */
    private fun dropSplashView() {
        val provider = splashView ?: return
        splashView = null
        provider.view.animate().alpha(0f).setDuration(SPLASH_HANDOVER_MS).withEndAction { provider.remove() }.start()
    }

    /**
     * Asks GitHub for a new version (at most every 3 hours; the island shows one it finds),
     * plans the daily check that notifies while Melodix is closed, and takes away a
     * notification about a version that is installed now.
     */
    private fun lookForUpdates() {
        lookedForUpdates = true
        val updates = updates.get()
        updates.checkIfDue()
        UpdateCheckWorker.schedule(this, on = settings.settings.value.checkUpdates)
        if (!Versions.isNewer(settings.updateNotifiedVersion, updates.currentVersion)) UpdateNotifier.clear(this)
        lifecycleScope.launch { updates.announcement.collect { updateToShow = it } }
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
        const val SYNC_DELAY_MS = 3_000L
        const val SPLASH_HANDOVER_MS = 150L
        const val SPLASH_ICON_DP = 288f
    }
}
