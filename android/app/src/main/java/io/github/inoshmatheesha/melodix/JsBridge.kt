package io.github.inoshmatheesha.melodix

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * window.MelodixNative: the native half of the page's window.electronAPI
 * (android-shim.js builds the rest). Methods run on WebView's bridge thread;
 * anything slow goes to a worker and answers through window.__mxResolve.
 */
/** True when the phone is in dark mode. */
fun isSystemDark(c: android.content.res.Configuration): Boolean =
    (c.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

/** The media volume, 0..100. */
fun mediaVolumePercent(): Int {
    val am = MelodixRuntime.app.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
    val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return Math.round(am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 100f / max)
}

class JsBridge {
    private val main = Handler(Looper.getMainLooper())
    private val workers = Executors.newCachedThreadPool { r -> Thread(r, "melodix-bridge") }

    companion object {
        private const val TAG = "MelodixBridge"
        private val storageLock = Any()
        private var storageSeq = 0.0
    }

    private fun async(id: String, work: () -> Any?) {
        workers.execute {
            val result = try { work() } catch (t: Throwable) { Log.w(TAG, "call failed", t); null }
            WebHost.resolve(id, toJson(result))
        }
    }

    private fun toJson(v: Any?): String = when (v) {
        null -> "null"
        is String -> JSONObject.quote(v)
        is Boolean, is Number -> v.toString()
        is JSONObject, is JSONArray -> v.toString()
        is List<*> -> JSONArray(v).toString()
        else -> JSONObject.quote(v.toString())
    }

    // ---- bootstrap -------------------------------------------------------

    /** The page's window.__MOODEX_BOOT__, read synchronously at start. */
    @JavascriptInterface
    fun boot(): String {
        val rt = MelodixRuntime
        val o = JSONObject()
            .put("token", rt.token)
            .put("port", rt.port)
            .put("version", rt.versionName)
            .put("isWindows", false)
            .put("isAndroid", true)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("insets", MainActivity.lastInsets)
        val storage = readStorage()
        // Spliced in as raw JSON: it was validated by readStorage.
        val head = o.toString()
        return head.dropLast(1) + ",\"storage\":" + (storage ?: "null") + "}"
    }

    private fun readStorage(): String? {
        val f = MelodixRuntime.storageFile
        if (!f.exists()) return null
        val text = try { f.readText() } catch (e: Exception) { return null }
        return try {
            JSONObject(text)
            text
        } catch (e: Exception) {
            Log.w(TAG, "storage.json is damaged; starting fresh and keeping a copy")
            f.copyTo(File(f.path + ".damaged"), overwrite = true)
            null
        }
    }

    /** "ready", "failed" or the current start-up step. */
    @JavascriptInterface
    fun serverState(): String = JSONObject()
        .put("state", if (MelodixRuntime.serverReady) "ready" else if (MelodixRuntime.serverFailed) "failed" else MelodixRuntime.bootStatus)
        .put("port", MelodixRuntime.port)
        .toString()

    @JavascriptInterface
    fun appReady() = WebHost.markPageReady()

    // ---- settings store ----------------------------------------------------

    /**
     * Atomic write of the settings store, off the bridge thread. `seq` lets an
     * older save that finishes late be dropped (0 always writes), as on desktop.
     */
    @JavascriptInterface
    fun storageSave(json: String, seq: Double, callbackId: String) {
        workers.execute {
            val ok = writeStorage(json, seq)
            if (callbackId.isNotEmpty()) WebHost.resolve(callbackId, ok.toString())
        }
    }

    private fun writeStorage(json: String, seq: Double): Boolean {
        if (!json.trimStart().startsWith("{")) return false
        synchronized(storageLock) {
            if (seq != 0.0 && seq < storageSeq) return true
            val f = MelodixRuntime.storageFile
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            val ok = try {
                tmp.writeText(json)
                tmp.renameTo(f)
            } catch (e: Exception) { false }
            if (ok && seq > storageSeq) storageSeq = seq
            return ok
        }
    }

    // ---- app info ----------------------------------------------------------

    @JavascriptInterface
    fun appVersion(): String = MelodixRuntime.versionName

    /** The phone's dark mode. A WebView answers prefers-color-scheme from the
     *  app's window theme instead, so the page asks here (android-shim.js). */
    @JavascriptInterface
    fun systemDark(): Boolean = isSystemDark(MelodixRuntime.app.resources.configuration)

    /** The phone's media volume, 0..100. The volume buttons set it; the
     *  full-screen player shows it (android-shim.js, event "media-volume"). */
    @JavascriptInterface
    fun mediaVolume(): Int = mediaVolumePercent()

    /** Android's own volume panel, as the volume buttons open it. */
    @JavascriptInterface
    fun showVolumePanel() {
        main.post {
            val am = MelodixRuntime.app.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_SAME, android.media.AudioManager.FLAG_SHOW_UI)
        }
    }

    @JavascriptInterface
    fun diagnostics(): String = JSONObject()
        .put("app", "Melodix")
        .put("version", MelodixRuntime.versionName)
        .put("runtime", "android")
        .put("webview", WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "WebView")
        .put("dataDir", MelodixRuntime.dataDir.absolutePath)
        .put("os", "android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        .put("arch", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        .toString()

    // ---- folders -----------------------------------------------------------

    @JavascriptInterface
    fun dataDir(): String = MelodixRuntime.dataDir.absolutePath

    @JavascriptInterface
    fun defaultMusicDir(): String = MelodixRuntime.publicMusicDir.absolutePath

    private fun readConfig(): JSONObject = try {
        JSONObject(MelodixRuntime.configFile.readText())
    } catch (e: Exception) { JSONObject() }

    private fun writeConfig(cfg: JSONObject) {
        val f = MelodixRuntime.configFile
        f.parentFile?.mkdirs()
        f.writeText(cfg.toString(2))
    }

    /** The chosen download folder, or "" for the default (Download/Melodix). */
    @JavascriptInterface
    fun downloadDir(): String = readConfig().optString("downloadDir", "")

    @JavascriptInterface
    fun setDownloadDir(dir: String): String {
        val cfg = readConfig()
        if (dir.isBlank()) cfg.remove("downloadDir") else cfg.put("downloadDir", dir)
        writeConfig(cfg)
        return if (dir.isBlank()) "" else dir
    }

    @JavascriptInterface
    fun cacheSize(callbackId: String) = async(callbackId) {
        val base = MelodixRuntime.dataDir
        listOf("tracks", "thumbnails", "lyrics").sumOf { dirSize(File(base, it)) }
    }

    @JavascriptInterface
    fun clearCache(callbackId: String) = async(callbackId) {
        val base = MelodixRuntime.dataDir
        for (sub in listOf("tracks", "thumbnails")) {
            val d = File(base, sub)
            if (d.exists()) { d.deleteRecursively(); d.mkdirs() }
        }
        true
    }

    private fun dirSize(f: File): Long =
        if (f.isDirectory) f.listFiles()?.sumOf { dirSize(it) } ?: 0L else f.length()

    // ---- shell -------------------------------------------------------------

    @JavascriptInterface
    fun openExternal(url: String) {
        val uri = android.net.Uri.parse(url)
        if (uri.scheme == "http" || uri.scheme == "https" || uri.scheme == "mailto") WebHost.openExternal(uri)
    }

    @JavascriptInterface
    fun openFolder(which: String) { main.post { WebHost.activity?.openFolder(which) } }

    /** Pickers: kind = audio | folder | download-folder | account-open | account-save. */
    @JavascriptInterface
    fun pick(kind: String, callbackId: String) {
        main.post {
            val act = WebHost.activity
            if (act == null) WebHost.resolve(callbackId, "null") else act.pick(kind, callbackId)
        }
    }

    /** Copies an exported file (written by the backend) to the place the user picked. */
    @JavascriptInterface
    fun commitSave(callbackId: String) {
        main.post {
            val act = WebHost.activity
            if (act == null) WebHost.resolve(callbackId, "false") else act.commitPendingSave(callbackId)
        }
    }

    /** Saves page-made data (a blob download) through the system save dialog. */
    @JavascriptInterface
    fun saveData(name: String, mime: String, base64: String, callbackId: String) {
        main.post {
            val act = WebHost.activity
            if (act == null) WebHost.resolve(callbackId, "false") else act.saveData(name, mime, base64, callbackId)
        }
    }

    // ---- window ------------------------------------------------------------

    @JavascriptInterface
    fun minimize() { main.post { WebHost.activity?.moveTaskToBack(true) } }

    @JavascriptInterface
    fun restart() { main.post { AppRestart.restart(MelodixRuntime.app) } }

    @JavascriptInterface
    fun systemBars(lightBackground: Boolean) { main.post { WebHost.activity?.setLightSystemBars(lightBackground) } }

    @JavascriptInterface
    fun haptic(kind: String) {
        WebHost.haptic(
            when (kind) {
                "long" -> HapticFeedbackConstants.LONG_PRESS
                "confirm" -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
                "tick" -> if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.TEXT_HANDLE_MOVE else HapticFeedbackConstants.CLOCK_TICK
                else -> HapticFeedbackConstants.KEYBOARD_TAP
            },
        )
    }

    @JavascriptInterface
    fun toast(text: String) {
        main.post { android.widget.Toast.makeText(MelodixRuntime.app, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    /**
     * Clipboard writes: the WebView refuses navigator.clipboard once the tap
     * that asked for it is a few awaits back (a share link waits for the
     * network first), so the page copies through the system instead.
     */
    @JavascriptInterface
    fun copyText(text: String) {
        main.post {
            val cm = MelodixRuntime.app.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Melodix", text))
        }
    }

    // ---- media session -----------------------------------------------------

    @JavascriptInterface
    fun media(json: String) {
        val msg = try { JSONObject(json) } catch (e: Exception) { return }
        main.post { PlayerHub.onPageMessage(MelodixRuntime.app, msg) }
    }

    // ---- updates -----------------------------------------------------------

    @JavascriptInterface
    fun checkForUpdates() = Updater.check(silent = false)

    @JavascriptInterface
    fun updateAction(action: String) = Updater.action(action)

    @JavascriptInterface
    fun installUpdate() { main.post { Updater.install() } }

    /** The update switches of Settings > Startup (the rest of it is desktop only). */
    @JavascriptInterface
    fun desktopSettings(): String = Updater.settingsJson()

    @JavascriptInterface
    fun setDesktopSetting(key: String, value: Boolean): String {
        when (key) {
            "autoCheckUpdates" -> Updater.autoCheck = value
            "autoDownloadUpdates" -> Updater.autoDownload = value
        }
        return Updater.settingsJson()
    }
}
