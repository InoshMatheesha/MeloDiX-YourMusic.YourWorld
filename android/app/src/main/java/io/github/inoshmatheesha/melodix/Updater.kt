package io.github.inoshmatheesha.melodix

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * In-app updates from the project's GitHub releases, the same flow and the
 * same page events as the desktop updater (update-available, -progress,
 * -ready, -error, -not-available).
 *
 * A release counts only if it carries an APK. Android itself refuses an
 * update signed with a different key, so an APK from anyone else can never
 * replace this app.
 */
object Updater {
    private const val TAG = "MelodixUpdate"
    private const val REPO = "InoshMatheesha/MeloDiX-YourMusic.YourWorld"

    @Volatile private var info: JSONObject? = null
    @Volatile private var downloaded: File? = null
    @Volatile private var busy = false

    private fun newer(latest: String, current: String): Boolean {
        fun parts(s: String) = s.trimStart('v', 'V').split('.').map { it.takeWhile(Char::isDigit).toLongOrNull() ?: 0L }
        val a = parts(latest); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The release APK for this phone: its CPU's split first, then the universal one. */
    private fun pickApk(release: JSONObject): Pair<String, String>? {
        val assets = release.optJSONArray("assets") ?: return null
        val apks = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val best = apks.firstOrNull { it.optString("name").contains(abi, ignoreCase = true) }
            ?: apks.firstOrNull { it.optString("name").contains("universal", ignoreCase = true) }
            ?: apks.firstOrNull()
        return best?.let { it.optString("browser_download_url") to it.optString("name") }
    }

    private fun get(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "Melodix-Android-Updater")
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 12_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }

    private val prefs get() = MelodixRuntime.app.getSharedPreferences("melodix-updates", android.content.Context.MODE_PRIVATE)

    /** Settings > Startup: check at start-up (on by default), download in the background (off). */
    var autoCheck: Boolean
        get() = prefs.getBoolean("autoCheckUpdates", true)
        set(v) { prefs.edit().putBoolean("autoCheckUpdates", v).apply() }
    var autoDownload: Boolean
        get() = prefs.getBoolean("autoDownloadUpdates", false)
        set(v) { prefs.edit().putBoolean("autoDownloadUpdates", v).apply() }

    fun settingsJson(): String = JSONObject()
        .put("autoCheckUpdates", autoCheck)
        .put("autoDownloadUpdates", autoDownload)
        .toString()

    /** [silent]: the start-up check, which only ever reports a found update. */
    fun check(silent: Boolean) {
        thread(name = "melodix-update") {
            try {
                // Windows and Android are released separately: the newest
                // release that has an APK in it is this app's, and one with
                // only a Windows installer is not an update here.
                val conn = get("https://api.github.com/repos/$REPO/releases?per_page=30")
                val list = conn.inputStream.use { JSONArray(it.readBytes().toString(Charsets.UTF_8)) }
                var release: JSONObject? = null
                var version = ""
                for (k in 0 until list.length()) {
                    val r = list.optJSONObject(k) ?: continue
                    if (r.optBoolean("draft") || r.optBoolean("prerelease") || pickApk(r) == null) continue
                    val v = r.optString("tag_name").dropWhile { !it.isDigit() }
                    if (release == null || newer(v, version)) { release = r; version = v }
                }
                val apk = release?.let { pickApk(it) }
                if (release != null && apk != null && newer(version, MelodixRuntime.versionName)) {
                    val i = JSONObject()
                        .put("version", version)
                        .put("releaseNotes", release.optString("body"))
                        .put("publishedAt", release.optString("published_at"))
                        .put("htmlUrl", release.optString("html_url"))
                        .put("assetUrl", apk.first)
                        .put("assetName", apk.second)
                        .put("canInstall", true)
                    info = i
                    WebHost.emit("update-available", i)
                    // "Download updates in the background": fetch it now, install
                    // only when the user says so (never a restart by itself).
                    if (silent && autoDownload) action("now")
                } else if (!silent) {
                    WebHost.emit("update-not-available", null)
                }
            } catch (e: Exception) {
                Log.w(TAG, "update check failed: $e")
                if (!silent) WebHost.emit("update-error", JSONObject().put("message", e.message ?: e.toString()))
            }
        }
    }

    /** "now": download the APK, reporting progress, then update-ready. */
    fun action(action: String) {
        if (action != "now" || busy) return
        val i = info ?: run {
            WebHost.emit("update-error", JSONObject().put("message", "no update to install")); return
        }
        busy = true
        thread(name = "melodix-update-dl") {
            val dir = File(MelodixRuntime.app.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
            val dest = File(dir, i.optString("assetName", "melodix-update.apk"))
            try {
                val conn = get(i.optString("assetUrl"))
                val total = conn.contentLengthLong
                var done = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    WebHost.emit("update-progress", JSONObject().put("percent", pct))
                                }
                            }
                        }
                    }
                }
                verifySameSigner(dest)
                downloaded = dest
                WebHost.emit("update-ready", i)
            } catch (e: Exception) {
                Log.w(TAG, "update download failed: $e")
                dest.delete()
                WebHost.emit("update-error", JSONObject().put("message", e.message ?: e.toString()))
            } finally {
                busy = false
            }
        }
    }

    /** Refuses a file that is not this app, or not signed like this copy. */
    @Suppress("DEPRECATION")
    private fun verifySameSigner(apk: File) {
        val pm = MelodixRuntime.app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val theirs = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IllegalStateException("the download is not a valid app")
        if (theirs.packageName != MelodixRuntime.app.packageName) throw IllegalStateException("the download is a different app")
        val mine = pm.getPackageInfo(MelodixRuntime.app.packageName, flags)
        fun sigs(p: android.content.pm.PackageInfo) =
            if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }.orEmpty().toSet()
            else p.signatures?.map { it.toCharsString() }.orEmpty().toSet()
        if (sigs(theirs).isEmpty() || sigs(theirs) != sigs(mine)) {
            throw IllegalStateException("the update is signed by a different publisher")
        }
    }

    /** Hands the APK to Android's installer (asks once for install permission). */
    fun install() {
        val apk = downloaded
        val app = MelodixRuntime.app
        if (apk == null || !apk.exists()) {
            WebHost.emit("update-error", JSONObject().put("message", "update not downloaded yet")); return
        }
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(settings)
            WebHost.emit("update-error", JSONObject().put("message", "Allow Melodix to install updates, then press Restart again."))
            return
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
    }
}
