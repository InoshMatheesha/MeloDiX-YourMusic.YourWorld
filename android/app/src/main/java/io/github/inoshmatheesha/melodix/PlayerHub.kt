package io.github.inoshmatheesha.melodix

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject

/**
 * Now-playing state reported by the page (through its navigator.mediaSession
 * calls, which the Android shim forwards), shared with the media session.
 * Main thread only.
 */
object PlayerHub {
    var hasTrack = false
    var title = ""
    var artist = ""
    var album = ""
    var artwork = ""
    var playing = false
    var durationMs = 0L
    var positionMs = 0L
    var positionAt = 0L   // elapsedRealtime when positionMs was reported
    var rate = 1f
    /** The position jumped (a seek, a new song): the session must be told, or
     *  the notification keeps counting from where it was. */
    var jumped = false

    private var player: WebPlayer? = null
    private var controller: ListenableFuture<MediaController>? = null
    private val main = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun attach(p: WebPlayer) { player = p }
    fun detach(p: WebPlayer) { if (player === p) player = null }

    /** Where playback is now, moving on from the last report while playing. */
    fun currentPositionMs(): Long {
        if (!playing) return positionMs
        val moved = ((SystemClock.elapsedRealtime() - positionAt) * rate).toLong()
        val pos = positionMs + moved
        return if (durationMs > 0) pos.coerceAtMost(durationMs) else pos
    }

    /** One message from the page: {type: metadata|state|position, ...}. */
    fun onPageMessage(ctx: Context, msg: JSONObject) {
        when (msg.optString("type")) {
            "metadata" -> {
                val md = msg.optJSONObject("metadata")
                hasTrack = md != null
                title = md?.optString("title").orEmpty()
                artist = md?.optString("artist").orEmpty()
                album = md?.optString("album").orEmpty()
                artwork = md?.optString("artwork").orEmpty()
                if (!hasTrack) { playing = false; positionMs = 0; durationMs = 0 }
            }
            "state" -> {
                val wasPlaying = playing
                val now = currentPositionMs()
                playing = msg.optString("state") == "playing"
                if (wasPlaying != playing) { positionMs = now; positionAt = SystemClock.elapsedRealtime() }
            }
            "position" -> {
                if (msg.has("position")) {
                    val expected = currentPositionMs()
                    durationMs = (msg.optDouble("duration", 0.0) * 1000).toLong().coerceAtLeast(0)
                    positionMs = (msg.optDouble("position", 0.0) * 1000).toLong().coerceAtLeast(0)
                    rate = msg.optDouble("playbackRate", 1.0).toFloat().takeIf { it > 0f } ?: 1f
                    positionAt = SystemClock.elapsedRealtime()
                    if (kotlin.math.abs(positionMs - expected) > 1500) jumped = true
                }
            }
            else -> return
        }
        if (hasTrack) ensureService(ctx)
        holdLocks(ctx, playing && hasTrack)
        player?.refresh()
    }

    /** Sends a media command from Android (notification, headset, ...) to the page. */
    fun dispatch(action: String, seekSeconds: Double? = null) {
        val details = JSONObject().put("action", action)
        if (seekSeconds != null) details.put("seekTime", seekSeconds)
        if (action == "play" || action == "pause") {
            // Show the new state at once; the page confirms it moments later.
            positionMs = currentPositionMs(); positionAt = SystemClock.elapsedRealtime()
            playing = action == "play"
        }
        if (action == "seekto" && seekSeconds != null) {
            positionMs = (seekSeconds * 1000).toLong(); positionAt = SystemClock.elapsedRealtime()
        }
        WebHost.emit("media-action", details)
        main.post { player?.refresh() }
    }

    /** Binds the media service (it then manages its own foreground state). */
    private fun ensureService(ctx: Context) {
        if (controller != null) return
        val app = ctx.applicationContext
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
    }

    /**
     * Keeps the CPU and Wi-Fi awake while music plays with the screen off, so
     * streaming (through the in-app backend) never stalls. Released on pause.
     */
    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun holdLocks(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        if (wakeLock == null) {
            wakeLock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Melodix:playback").apply { setReferenceCounted(false) }
            wifiLock = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Melodix:playback").apply { setReferenceCounted(false) }
        }
        if (on) {
            if (wakeLock?.isHeld != true) wakeLock?.acquire()
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
        } else {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }
}
