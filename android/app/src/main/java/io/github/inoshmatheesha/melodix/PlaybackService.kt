package io.github.inoshmatheesha.melodix

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * The media session (notification, lock screen, headset and Bluetooth
 * buttons). Media3 promotes it to a foreground service while music plays,
 * which keeps the app, its WebView and the backend alive in the background.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var player: WebPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val p = WebPlayer()
        player = p
        PlayerHub.attach(p)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, p)
            .setId("melodix")
            .setSessionActivity(open)
            .build()

        // The Melodix logo in the status bar and on the notification.
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat_melodix) }
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiped away from Recents: keep playing if music is on, else stop. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!PlayerHub.playing) stopSelf()
    }

    override fun onDestroy() {
        player?.let { PlayerHub.detach(it); it.release() }
        session?.release()
        session = null
        player = null
        super.onDestroy()
    }
}
