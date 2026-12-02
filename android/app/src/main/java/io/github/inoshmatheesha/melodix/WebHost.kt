package io.github.inoshmatheesha.melodix

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.FileNotFoundException
import java.lang.ref.WeakReference

/**
 * The one WebView of the app. It outlives MainActivity (rotation, the
 * activity being closed while music plays) so the page, and the music it
 * plays, never restarts; a new activity just re-attaches it.
 *
 * The UI files are served from the APK at http://127.0.0.1:<port>/app/, the
 * same origin as the backend's /api, so the page and its API share one
 * origin exactly as the desktop app's requests are allowed.
 */
@SuppressLint("StaticFieldLeak")
object WebHost {
    private const val TAG = "MelodixWeb"
    private const val ENTRY = "/app/src/renderer/index.html"

    private var webView: WebView? = null
    private var context: MutableContextWrapper? = null
    private var activityRef = WeakReference<MainActivity>(null)
    private val main = Handler(Looper.getMainLooper())
    private var bridge: JsBridge? = null

    @Volatile var pageReady = false
        private set

    val activity: MainActivity? get() = activityRef.get()

    /** The port the page was loaded on; its files keep being served there. */
    @Volatile private var pagePort = 0

    fun pageUrl() = "http://127.0.0.1:$pagePort$ENTRY"

    /** Pictures and videos the user picked (covers, banners, backgrounds). */
    val mediaDir: java.io.File get() = java.io.File(MelodixRuntime.dataDir, "media")

    fun mediaUrl(name: String) = "http://127.0.0.1:$pagePort/media/" + Uri.encode(name)

    /** Attaches the WebView (created on first use) to [host]. */
    fun attach(activity: MainActivity, host: ViewGroup): WebView {
        activityRef = WeakReference(activity)
        val wv = webView ?: create(activity).also { webView = it }
        context?.baseContext = activity
        (wv.parent as? ViewGroup)?.removeView(wv)
        host.addView(wv, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wv.onResume()
        return wv
    }

    /** The activity is going away; the WebView keeps running detached. */
    fun detach(activity: MainActivity) {
        if (activityRef.get() !== activity) return
        activityRef = WeakReference(null)
        webView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        context?.baseContext = MelodixRuntime.app
    }

    fun markPageReady() { pageReady = true; main.post { activity?.onPageReady() } }

    /** Calls window.__mxEmit(name, payload) in the page (any thread). */
    fun emit(name: String, payload: Any?) {
        val p = when (payload) {
            null -> "null"
            is JSONObject -> payload.toString()
            is String -> JSONObject.quote(payload)
            else -> payload.toString()
        }
        eval("window.__mxEmit&&window.__mxEmit(${JSONObject.quote(name)},$p)")
    }

    /** Resolves a pending bridge call in the page. */
    fun resolve(id: String, json: String) =
        eval("window.__mxResolve&&window.__mxResolve(${JSONObject.quote(id)},$json)")

    fun eval(js: String, callback: ((String) -> Unit)? = null) {
        main.post {
            val wv = webView
            if (wv == null) { callback?.invoke("null"); return@post }
            wv.evaluateJavascript(js) { callback?.invoke(it ?: "null") }
        }
    }

    fun haptic(kind: Int) { main.post { webView?.performHapticFeedback(kind) } }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun create(activity: MainActivity): WebView {
        val ctx = MutableContextWrapper(activity)
        context = ctx
        pageReady = false
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val wv = WebView(ctx)
        wv.setBackgroundColor(Color.rgb(11, 11, 15))
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false   // the next song starts by itself
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100                              // the app has its own text size setting
            loadWithOverviewMode = false
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            offscreenPreRaster = true                   // smoother when the app comes back
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        val b = JsBridge()
        bridge = b
        wv.addJavascriptInterface(b, "MelodixNative")
        wv.webViewClient = Client()
        wv.webChromeClient = Chrome()
        pagePort = MelodixRuntime.port
        wv.loadUrl(pageUrl())
        return wv
    }

    /** The renderer crashed or was killed for memory: build a fresh WebView. */
    private fun recreate() {
        val old = webView ?: return
        val parent = old.parent as? ViewGroup
        parent?.removeView(old)
        webView = null
        try { old.destroy() } catch (_: Throwable) {}
        val act = activity
        if (act != null && parent != null) {
            attach(act, parent)
        } else {
            // No screen: rebuild later, when the activity attaches.
            pageReady = false
        }
    }

    // ---------------------------------------------------------------------

    private class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (url.host != "127.0.0.1" || url.port != pagePort) return null
            val path = url.path ?: return null
            if (request.method != "GET") return null
            if (path.startsWith("/media/")) return serveMedia(path.removePrefix("/media/"))
            if (!path.startsWith("/app/")) return null
            return serveAsset(path.removePrefix("/app/"))
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (url.host == "127.0.0.1") return false
            openExternal(url)
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.e(TAG, "renderer gone (crash=${detail.didCrash()}); rebuilding the page")
            main.post { recreate() }
            return true
        }
    }

    private class Chrome : WebChromeClient() {
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            if (BuildConfig.DEBUG || m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                Log.println(
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.ERROR else Log.DEBUG,
                    TAG, "${m.message()} (${m.sourceId()?.substringAfterLast('/')}:${m.lineNumber()})",
                )
            }
            return true
        }

        // No grey "play" placeholder over the background video before it loads.
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onShowFileChooser(
            webView: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams,
        ): Boolean {
            val act = activity ?: return false.also { callback.onReceiveValue(null) }
            act.chooseFiles(params, callback)
            return true
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            activity?.showFullscreen(view, callback) ?: callback.onCustomViewHidden()
        }

        override fun onHideCustomView() { activity?.hideFullscreen() }
    }

    // ---------------------------------------------------------------------

    private val MIME = mapOf(
        "html" to "text/html", "htm" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript",
        "css" to "text/css", "json" to "application/json", "svg" to "image/svg+xml", "png" to "image/png",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
        "ico" to "image/x-icon", "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf",
        "otf" to "font/otf", "wasm" to "application/wasm", "mp4" to "video/mp4", "webm" to "video/webm",
        "mp3" to "audio/mpeg", "txt" to "text/plain", "map" to "application/json",
    )

    private fun serveAsset(rel: String): WebResourceResponse {
        val clean = rel.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")
        val ext = clean.substringAfterLast('.', "").lowercase()
        val mime = MIME[ext] ?: "application/octet-stream"
        val text = mime.startsWith("text/") || mime == "application/json" || mime == "image/svg+xml"
        val headers = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache")
        return try {
            val stream = MelodixRuntime.app.assets.open("web/$clean")
            WebResourceResponse(mime, if (text) "utf-8" else null, 200, "OK", headers, stream)
        } catch (e: FileNotFoundException) {
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, "".byteInputStream())
        }
    }

    private fun serveMedia(name: String): WebResourceResponse {
        val headers = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "max-age=86400")
        val file = java.io.File(mediaDir, name.substringAfterLast('/'))
        if (!file.isFile) return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, "".byteInputStream())
        val mime = MIME[file.extension.lowercase()] ?: "application/octet-stream"
        return WebResourceResponse(mime, null, 200, "OK", headers, file.inputStream())
    }

    fun openExternal(uri: Uri) {
        val ctx = activity ?: MelodixRuntime.app
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no app for $uri")
        }
    }
}
