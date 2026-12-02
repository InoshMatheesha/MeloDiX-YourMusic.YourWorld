package io.github.inoshmatheesha.melodix

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The app-wide runtime: folders, the bundled tools and the Node backend
 * (the same server.js the desktop app runs as its sidecar).
 *
 * Node runs inside this process and can only be started once per process,
 * so everything here is a process-lifetime singleton.
 */
object MelodixRuntime {
    private const val TAG = "Melodix"
    const val DEFAULT_PORT = 38472

    lateinit var app: Context
        private set

    val token: String = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    /** The backend port, fixed before the page loads (the page is served on the same origin). */
    @Volatile var port: Int = DEFAULT_PORT
        private set

    @Volatile var serverReady = false
        private set
    @Volatile var serverFailed = false
        private set
    @Volatile var bootStatus = "starting"
        private set

    private val readyListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    val io = Executors.newSingleThreadExecutor { r -> Thread(r, "melodix-io") }
    private var started = false

    // ---- folders -----------------------------------------------------------

    val dataDir: File get() = File(app.filesDir, "Data")
    val configDir: File get() = File(app.filesDir, "config")
    val configFile: File get() = File(configDir, "devsize/config.json")
    val storageFile: File get() = File(dataDir, "storage.json")
    val nodeDir: File get() = File(app.filesDir, "node")
    val nativeDir: File get() = File(app.applicationInfo.nativeLibraryDir)
    val packagesDir: File get() = File(app.noBackupFilesDir, "packages")
    val pythonDir: File get() = File(packagesDir, "python")
    val ffmpegDir: File get() = File(packagesDir, "ffmpeg")
    val ytDlpFile: File get() = File(dataDir, "bin/yt-dlp")
    val readyFile: File get() = File(app.cacheDir, "server.port")

    @Suppress("DEPRECATION")
    val publicMusicDir: File get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
    @Suppress("DEPRECATION")
    val defaultDownloadDir: File get() =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Melodix")

    val packageInfo: PackageInfo get() = app.packageManager.getPackageInfo(app.packageName, 0)
    val versionName: String get() = packageInfo.versionName ?: BuildConfig.VERSION_NAME

    /** Changes whenever the APK is installed or updated. */
    private val installStamp: String get() {
        val pi = packageInfo
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        return "$code-${pi.lastUpdateTime}"
    }

    // ---- start -------------------------------------------------------------

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        port = pickPort()
        thread(name = "melodix-boot", priority = Thread.MAX_PRIORITY) { boot() }
    }

    /** Calls [listener] (on the main thread) once the backend is up, or failed. */
    fun whenReady(listener: (Boolean) -> Unit) {
        if (serverReady || serverFailed) { main.post { listener(serverReady) }; return }
        readyListeners += listener
        if (serverReady || serverFailed) {  // raced with boot
            if (readyListeners.remove(listener)) main.post { listener(serverReady) }
        }
    }

    private fun finishBoot(ok: Boolean) {
        serverReady = ok
        serverFailed = !ok
        bootStatus = if (ok) "ready" else "failed"
        val ls = readyListeners.toList()
        readyListeners.clear()
        main.post { ls.forEach { it(ok) } }
    }

    private fun pickPort(): Int {
        val loopback = InetAddress.getByName("127.0.0.1")
        return try {
            ServerSocket(DEFAULT_PORT, 1, loopback).use { DEFAULT_PORT }
        } catch (e: Exception) {
            ServerSocket(0, 1, loopback).use { it.localPort }
        }
    }

    private fun boot() {
        val t0 = SystemClock.elapsedRealtime()
        try {
            val stamp = installStamp
            dataDir.mkdirs()
            File(app.cacheDir, "tmp").mkdirs()

            bootStatus = "unpacking"
            stageNodeSources(stamp)
            stagePython(stamp)
            stageYtDlp()

            setEnvironment()
            readyFile.delete()

            val entry = File(nodeDir, "main.js").absolutePath
            // V8 needs a deep stack; the default thread stack is too small.
            Thread(null, {
                val code = try {
                    NodeBridge.startNode(arrayOf("node", entry))
                } catch (t: Throwable) {
                    Log.e(TAG, "node failed", t); -1
                }
                Log.w(TAG, "node stopped ($code)")
                if (!serverReady) finishBoot(false)
                else serverReady = false
            }, "node", 64L * 1024 * 1024).start()

            bootStatus = "starting server"
            val deadline = SystemClock.elapsedRealtime() + 90_000
            while (SystemClock.elapsedRealtime() < deadline && !serverFailed) {
                val text = try { readyFile.takeIf { it.exists() }?.readText()?.trim() } catch (e: Exception) { null }
                val actual = text?.toIntOrNull()
                if (actual != null) {
                    if (actual != port) port = actual  // fell back to another port
                    Log.i(TAG, "backend ready on $port in ${SystemClock.elapsedRealtime() - t0} ms")
                    finishBoot(true)
                    break
                }
                Thread.sleep(25)
            }
            if (!serverReady && !serverFailed) finishBoot(false)

            // ffmpeg is only needed for downloads: unpack it after start-up.
            stageFfmpeg(stamp)
        } catch (t: Throwable) {
            Log.e(TAG, "boot failed", t)
            if (!serverReady) finishBoot(false)
        }
    }

    // ---- staging -----------------------------------------------------------

    private fun stampOk(dir: File, name: String, stamp: String): Boolean =
        File(dir, ".stamp-$name").let { it.exists() && it.readText() == stamp }

    private fun writeStamp(dir: File, name: String, stamp: String) {
        dir.mkdirs()
        File(dir, ".stamp-$name").writeText(stamp)
    }

    /** server.js and friends, from assets/node to real files Node can load. */
    private fun stageNodeSources(stamp: String) {
        if (stampOk(app.filesDir, "node", stamp) && File(nodeDir, "main.js").exists()) return
        nodeDir.deleteRecursively()
        copyAssetTree("node", nodeDir)
        writeStamp(app.filesDir, "node", stamp)
    }

    private fun copyAssetTree(path: String, dest: File) {
        val am = app.assets
        val children = am.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            am.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            return
        }
        dest.mkdirs()
        for (c in children) copyAssetTree("$path/$c", File(dest, c))
    }

    private fun stagePython(stamp: String) {
        if (stampOk(packagesDir, "python", stamp) && File(pythonDir, "usr/lib").isDirectory) return
        val t = SystemClock.elapsedRealtime()
        val bytes = ToolPackages.extract(File(nativeDir, "libpython.zip.so"), pythonDir, ToolPackages::pythonKeep)
        writeStamp(packagesDir, "python", stamp)
        Log.i(TAG, "python unpacked: ${bytes / 1_048_576} MB in ${SystemClock.elapsedRealtime() - t} ms")
    }

    private fun stageFfmpeg(stamp: String) {
        if (stampOk(packagesDir, "ffmpeg", stamp) && File(ffmpegDir, "usr/lib").isDirectory) return
        val t = SystemClock.elapsedRealtime()
        val zip = File(nativeDir, "libffmpeg.zip.so")
        val needed = ToolPackages.ffmpegClosure(zip, File(nativeDir, "libffmpeg.so"), File(pythonDir, "usr/lib"))
        val bytes = ToolPackages.extract(zip, ffmpegDir) { it in needed }
        writeStamp(packagesDir, "ffmpeg", stamp)
        Log.i(TAG, "ffmpeg unpacked: ${needed.size} libs, ${bytes / 1_048_576} MB in ${SystemClock.elapsedRealtime() - t} ms")
    }

    /**
     * The bundled yt-dlp is copied into the data folder, where the backend's
     * daily `yt-dlp -U` keeps it current. A newer app build replaces it.
     */
    private fun stageYtDlp() {
        val bundled = app.assets.open("tools/yt-dlp.version").use { it.readBytes().toString(Charsets.UTF_8).trim() }
        val marker = File(ytDlpFile.parentFile, ".bundled-yt-dlp")
        if (ytDlpFile.exists() && marker.exists() && marker.readText() == bundled) return
        ytDlpFile.parentFile?.mkdirs()
        val tmp = File(ytDlpFile.path + ".tmp")
        app.assets.open("tools/yt-dlp").use { input -> tmp.outputStream().use { input.copyTo(it) } }
        tmp.renameTo(ytDlpFile)
        marker.writeText(bundled)
    }

    private fun setEnvironment() {
        val py = File(pythonDir, "usr")
        val env = linkedMapOf(
            "HOME" to app.filesDir.absolutePath,
            "TMPDIR" to File(app.cacheDir, "tmp").absolutePath,
            "XDG_CONFIG_HOME" to configDir.absolutePath,
            "NODE_ENV" to "production",
            "MOODEX_TOKEN" to token,
            "MOODEX_DATA_DIR" to dataDir.absolutePath,
            "MOODEX_DOWNLOADS_DIR" to defaultDownloadDir.absolutePath,
            "MOODEX_PYTHON" to File(nativeDir, "libpython.so").absolutePath,
            "MOODEX_YTDLP" to ytDlpFile.absolutePath,
            "MOODEX_FFMPEG" to File(nativeDir, "libffmpeg.so").absolutePath,
            "MOODEX_YTDLP_CACHE" to File(app.cacheDir, "yt-dlp").absolutePath,
            // For the Python and ffmpeg child processes.
            "PYTHONHOME" to py.absolutePath,
            "SSL_CERT_FILE" to File(py, "etc/tls/cert.pem").absolutePath,
            "LD_LIBRARY_PATH" to "${File(py, "lib").absolutePath}:${File(ffmpegDir, "usr/lib").absolutePath}",
            "MELODIX_PORT" to port.toString(),
            "MELODIX_READY_FILE" to readyFile.absolutePath,
        )
        configDir.mkdirs()
        env.forEach { (k, v) -> NodeBridge.setEnv(k, v) }
    }
}
