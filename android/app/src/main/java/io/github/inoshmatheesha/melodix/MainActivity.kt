package io.github.inoshmatheesha.melodix

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : ComponentActivity() {

    companion object {
        /** Safe-area insets in CSS pixels, also handed to the page at boot. */
        @Volatile var lastInsets: JSONObject = JSONObject().put("top", 0).put("bottom", 0).put("left", 0).put("right", 0).put("ime", 0)
        private var updateChecked = false
        private const val PREFS = "melodix"
    }

    private lateinit var root: FrameLayout
    private val created = SystemClock.elapsedRealtime()
    private var resultHandler: ((ActivityResult) -> Unit)? = null
    private var permissionHandler: (() -> Unit)? = null
    private var pendingSave: Pair<Uri, File>? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val h = resultHandler
        resultHandler = null
        h?.invoke(r)
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val h = permissionHandler
        permissionHandler = null
        h?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        MelodixRuntime.start()
        // Hold the splash until the page has painted (never longer than 8 s).
        splash.setKeepOnScreenCondition { !WebHost.pageReady && SystemClock.elapsedRealtime() - created < 8000 }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }

        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(11, 11, 15)) }
        setContentView(root)
        WebHost.attach(this, root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            // The keyboard shrinks the page; system bars are padded in CSS.
            v.setPadding(0, 0, 0, if (imeVisible) ime.bottom else 0)
            val d = resources.displayMetrics.density
            lastInsets = JSONObject()
                .put("top", bars.top / d)
                .put("bottom", if (imeVisible) 0f else bars.bottom / d)
                .put("left", bars.left / d)
                .put("right", bars.right / d)
                .put("ime", if (imeVisible) ime.bottom / d else 0f)
            // The camera cutout in the top edge, if any: the page's Dynamic
            // Island grows out of it.
            topCutout(insets, bars.top)?.let { r ->
                lastInsets.put("cutout", JSONObject()
                    .put("x", r.left / d).put("y", r.top / d)
                    .put("w", r.width() / d).put("h", r.height() / d))
            }
            lastInsets.put("width", v.width / d)
            WebHost.emit("insets", lastInsets)
            WindowInsetsCompat.CONSUMED
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreenView != null) { hideFullscreen(); return }
                // The page closes its own sheets and goes back in its own history.
                WebHost.eval("(window.__mxBack&&window.__mxBack())?'1':'0'") { r ->
                    if (!r.contains("1")) moveTaskToBack(true)
                }
            }
        })
        if (WebHost.pageReady) onPageReady()
    }

    override fun onStart() {
        super.onStart()
        WebHost.emit("window-visibility", true)
        WebHost.emit("system-dark", isSystemDark(resources.configuration))
        // The volume buttons (or any app) changed the media volume: the
        // full-screen player's level chip follows, only while we are visible.
        ContextCompat.registerReceiver(this, volumeReceiver,
            android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        WebHost.emit("media-volume", mediaVolumePercent())
    }

    private var lastVolume = -1
    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != android.media.AudioManager.STREAM_MUSIC) return
            val v = mediaVolumePercent()
            if (v == lastVolume) return
            lastVolume = v
            WebHost.emit("media-volume", v)
        }
    }

    /** Dark mode switched (uiMode is handled here, so no restart): the
     *  page's "System" theme follows. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        WebHost.emit("system-dark", isSystemDark(newConfig))
    }

    override fun onStop() {
        try { unregisterReceiver(volumeReceiver) } catch (_: IllegalArgumentException) {}
        WebHost.emit("window-visibility", false)
        super.onStop()
    }

    override fun onDestroy() {
        hideFullscreen()
        WebHost.detach(this)
        super.onDestroy()
    }

    /**
     * The camera cutout at the top of the screen, in pixels: the exact shape's
     * bounds where the system gives the shape (Android 12+), else the
     * reserved box, which often runs from the screen's edge.
     */
    private fun topCutout(insets: WindowInsetsCompat, barTop: Int): RectF? {
        if (Build.VERSION.SDK_INT >= 31) {
            val path = insets.toWindowInsets()?.displayCutout?.cutoutPath
            if (path != null && !path.isEmpty) {
                // The path can hold several cutouts; keep the one at the top.
                val all = RectF()
                path.computeBounds(all, true)
                if (!all.isEmpty && all.top <= barTop && all.height() < barTop * 2) return all
            }
        }
        val r = insets.displayCutout?.boundingRects
            ?.filter { it.top <= barTop && it.height() > 0 && it.width() > 0 }
            ?.minByOrNull { it.top } ?: return null
        return RectF(r)
    }

    /** First paint is done: ask for notifications once, check for updates once (if allowed). */
    fun onPageReady() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("askedNotifications", false) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("askedNotifications", true).apply()
            permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        if (!updateChecked && Updater.autoCheck) {
            updateChecked = true
            root.postDelayed({ Updater.check(silent = true) }, 6000)
        }
    }

    fun setLightSystemBars(light: Boolean) {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    // ---- pickers -----------------------------------------------------------

    private fun withAudioPermission(then: () -> Unit) {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) { then(); return }
        permissionHandler = then
        permissions.launch(arrayOf(perm))
    }

    private fun launch(intent: Intent, onResult: (ActivityResult) -> Unit) {
        resultHandler = onResult
        try {
            launcher.launch(intent)
        } catch (e: Exception) {
            resultHandler = null
            onResult(ActivityResult(RESULT_CANCELED, null))
        }
    }

    private fun resolveJson(id: String, value: Any?) {
        WebHost.resolve(id, when (value) {
            null -> "null"
            is String -> JSONObject.quote(value)
            is List<*> -> JSONArray(value).toString()
            else -> value.toString()
        })
    }

    fun pick(kind: String, id: String) {
        when (kind) {
            "audio" -> withAudioPermission {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("audio/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                launch(i) { r ->
                    val data = r.data
                    val uris = buildList {
                        data?.clipData?.let { c -> for (n in 0 until c.itemCount) add(c.getItemAt(n).uri) }
                        if (isEmpty()) data?.data?.let { add(it) }
                    }
                    if (r.resultCode != RESULT_OK || uris.isEmpty()) { resolveJson(id, emptyList<String>()); return@launch }
                    Thread {
                        val paths = uris.mapNotNull { FilePaths.audioPath(this, it) }
                        resolveJson(id, paths)
                    }.start()
                }
            }
            "folder", "download-folder" -> withAudioPermission {
                launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) { r ->
                    val tree = r.data?.data
                    val path = if (r.resultCode == RESULT_OK && tree != null) FilePaths.treeToPath(tree) else null
                    if (path == null) { resolveJson(id, ""); return@launch }
                    if (kind == "download-folder" && !canWriteFolder(File(path))) {
                        android.widget.Toast.makeText(this, getString(R.string.folder_not_writable), android.widget.Toast.LENGTH_LONG).show()
                        resolveJson(id, "")
                        return@launch
                    }
                    resolveJson(id, path)
                }
            }
            // Covers, banners and backgrounds: copied into the app, served by WebHost.
            "media" -> {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/mp4", "video/webm"))
                launch(i) { r ->
                    val uri = r.data?.data
                    if (r.resultCode != RESULT_OK || uri == null) { resolveJson(id, null); return@launch }
                    Thread {
                        val path = FilePaths.copyInto(this, uri, WebHost.mediaDir)
                        resolveJson(id, path?.let { WebHost.mediaUrl(File(it).name) })
                    }.start()
                }
            }
            "account-open" -> {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                launch(i) { r ->
                    val uri = r.data?.data
                    if (r.resultCode != RESULT_OK || uri == null) { resolveJson(id, ""); return@launch }
                    Thread {
                        val dir = File(cacheDir, "account").apply { deleteRecursively(); mkdirs() }
                        resolveJson(id, FilePaths.copyInto(this, uri, dir) ?: "")
                    }.start()
                }
            }
            "account-save" -> {
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, "Melodix account.mdacc")
                launch(i) { r ->
                    val uri = r.data?.data
                    if (r.resultCode != RESULT_OK || uri == null) { resolveJson(id, ""); return@launch }
                    // The backend writes here; commitPendingSave copies it to the pick.
                    val tmp = File(File(cacheDir, "account").apply { mkdirs() }, "export.mdacc").apply { delete() }
                    pendingSave = uri to tmp
                    resolveJson(id, tmp.path)
                }
            }
            else -> resolveJson(id, null)
        }
    }

    /** Can the backend write (including yt-dlp's partial files) in [dir]? */
    private fun canWriteFolder(dir: File): Boolean = try {
        dir.mkdirs()
        val probe = File(dir, ".melodix-probe.part")
        probe.writeText("ok")
        probe.delete()
    } catch (e: Exception) { false }

    fun commitPendingSave(id: String) {
        val (uri, tmp) = pendingSave ?: run { resolveJson(id, false); return }
        pendingSave = null
        Thread {
            val ok = try {
                contentResolver.openOutputStream(uri, "wt")?.use { out -> tmp.inputStream().use { it.copyTo(out) } } != null
            } catch (e: Exception) { false }
            tmp.delete()
            resolveJson(id, ok)
        }.start()
    }

    fun saveData(name: String, mime: String, base64: String, id: String) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime.ifBlank { "application/octet-stream" })
            .putExtra(Intent.EXTRA_TITLE, name)
        launch(i) { r ->
            val uri = r.data?.data
            if (r.resultCode != RESULT_OK || uri == null) { resolveJson(id, false); return@launch }
            Thread {
                val ok = try {
                    val bytes = Base64.decode(base64, Base64.DEFAULT)
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
                } catch (e: Exception) { false }
                resolveJson(id, ok)
            }.start()
        }
    }

    /** <input type="file"> in the page. */
    fun chooseFiles(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>) {
        val intent = try { params.createIntent() } catch (e: Exception) { null }
        if (intent == null) { callback.onReceiveValue(null); return }
        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        launch(intent) { r -> callback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data)
            ?: r.data?.clipData?.let { c -> Array(c.itemCount) { c.getItemAt(it).uri } }) }
    }

    /** Opens the download folder in the system file manager. */
    fun openFolder(which: String) {
        val dir = File(
            JsBridge().downloadDir().ifBlank { MelodixRuntime.defaultDownloadDir.path },
        )
        val root = android.os.Environment.getExternalStorageDirectory().path
        val rel = dir.path.removePrefix(root).trimStart('/')
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, dir.path, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // ---- full screen (element.requestFullscreen) ---------------------------

    fun showFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreenView != null) { callback.onCustomViewHidden(); return }
        fullscreenView = view
        fullscreenCallback = callback
        root.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    fun hideFullscreen() {
        val v = fullscreenView ?: return
        root.removeView(v)
        fullscreenView = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }
}
