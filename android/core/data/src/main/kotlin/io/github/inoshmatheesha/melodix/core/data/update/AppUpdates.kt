package io.github.inoshmatheesha.melodix.core.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Where the updater is. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    /** [progress] 0..1, or -1 while the size is not known. */
    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState
    /** The APK is downloaded and checked: ready to install. */
    data class Ready(val release: AppRelease, val file: File) : UpdateState
    data class Failed(val reason: Reason, val release: AppRelease?) : UpdateState

    enum class Reason { Offline, NotOurApp, Download }
}

/**
 * The updater: looks at GitHub Releases for a newer Melodix, downloads its APK
 * and checks it is really Melodix (same app, same signature) before it may be
 * installed. Installing itself is done by the screen (it needs the system's prompt).
 */
@Singleton
class AppUpdates internal constructor(
    private val context: Context,
    private val client: OkHttpClient,
    private val settings: SettingsRepository,
    private val releases: GitHubReleases,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    @Inject
    constructor(@ApplicationContext context: Context, client: OkHttpClient, settings: SettingsRepository) : this(
        context = context,
        client = client,
        settings = settings,
        releases = GitHubReleases(client),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        now = System::currentTimeMillis,
    )

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var job: Job? = null

    /** The installed version ("3.0.0-m6"). */
    val currentVersion: String by lazy {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        Versions.clean(info?.versionName ?: "0")
    }

    private val _announcement = MutableStateFlow<AppRelease?>(null)

    /**
     * A new version the app has not told the user about yet, for the update island at
     * the top of the screen. Set by the quiet check at app start, once per version.
     */
    val announcement: StateFlow<AppRelease?> = _announcement.asStateFlow()

    /**
     * At app start and on coming back to it: looks for an update quietly, at most every
     * 3 hours, when the user allows it. Nothing is downloaded. A version not shown before is announced
     * ([announcement]); Settings shows it too. Old downloads are cleared first.
     */
    fun checkIfDue() {
        scope.launch { removeOldDownloads() }
        if (!settings.settings.value.checkUpdates) return
        if (now() - settings.lastUpdateCheck < CHECK_EVERY_MS) return
        check(quiet = true)
    }

    /** The island has shown [release]: it is not announced again. */
    fun announced(release: AppRelease) {
        settings.updateShownVersion = release.version
        if (_announcement.value == release) _announcement.value = null
    }

    /** Looks for an update now. [quiet]: a failure goes back to Idle instead of showing an error. */
    fun check(quiet: Boolean = false) {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = UpdateState.Checking
            _state.value = try {
                val release = releases.newerThan(currentVersion)
                settings.lastUpdateCheck = now()
                when {
                    release == null -> UpdateState.UpToDate
                    else -> {
                        if (quiet && release.version != settings.updateShownVersion) _announcement.value = release
                        // Downloaded already (Android restarts the app when it is allowed to
                        // install apps): no need to download it again.
                        downloadedCopy(release)?.let { UpdateState.Ready(release, it) } ?: UpdateState.Available(release)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                if (quiet) UpdateState.Idle else UpdateState.Failed(UpdateState.Reason.Offline, null)
            }
        }
    }

    /**
     * For the daily background check: a newer version that no notification has
     * told about yet, or null (none, not allowed, or offline). Call [notified] once
     * the notification is up.
     */
    suspend fun newVersionToNotify(): AppRelease? {
        if (!settings.settings.value.checkUpdates) return null
        val release = try {
            releases.newerThan(currentVersion)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Background update check failed", e)
            null
        } ?: return null
        return release.takeIf { it.version != settings.updateNotifiedVersion }
    }

    /** A notification has told about [release]: it is not notified again. */
    fun notified(release: AppRelease) {
        settings.updateNotifiedVersion = release.version
    }

    /** Downloads [release]'s APK and checks it. */
    fun download(release: AppRelease) {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = UpdateState.Downloading(release, -1f)
            _state.value = try {
                val file = fetch(release)
                if (isOurApp(file)) {
                    UpdateState.Ready(release, file)
                } else {
                    file.delete()
                    UpdateState.Failed(UpdateState.Reason.NotOurApp, release)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Update download failed", e)
                UpdateState.Failed(UpdateState.Reason.Download, release)
            }
        }
    }

    /** Stops a download (back to "available"). */
    fun cancel() {
        val current = _state.value
        job?.cancel()
        if (current is UpdateState.Downloading) _state.value = UpdateState.Available(current.release)
    }

    /** The APK of [release], if it was downloaded and checked before (and is whole). */
    private suspend fun downloadedCopy(release: AppRelease): File? = withContext(Dispatchers.IO) {
        val apk = File(dir(), safeName(release.apkName))
        apk.takeIf {
            it.isFile &&
                (release.sizeBytes <= 0 || it.length() == release.sizeBytes) &&
                archiveVersion(it) == release.version &&
                isOurApp(it)
        }
    }

    /** Deletes downloads that are not newer than this app (it has been updated) or half done. */
    private suspend fun removeOldDownloads() = withContext(Dispatchers.IO) {
        // Never while a download (or a check that may reuse one) is running.
        if (job?.isActive == true) return@withContext
        dir().listFiles()?.forEach { file ->
            val version = if (file.name.endsWith(".apk")) archiveVersion(file) else null
            if (version == null || !Versions.isNewer(version, currentVersion)) file.delete()
        }
    }

    /** The version inside a downloaded APK ("3.0.1"), or null if it cannot be read. */
    private fun archiveVersion(apk: File): String? =
        context.packageManager.getPackageArchiveInfo(apk.path, 0)?.versionName?.let(Versions::clean)

    private suspend fun fetch(release: AppRelease): File = withContext(Dispatchers.IO) {
        val dir = dir().apply { mkdirs() }
        // Older downloads are not needed any more.
        dir.listFiles()?.forEach { it.delete() }
        val part = File(dir, "${safeName(release.apkName)}.part")
        val request = Request.Builder().url(release.apkUrl).header("User-Agent", "Melodix-Android").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Download said ${response.code}")
            val body = response.body
            val total = body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
            var done = 0L
            var shown = -1
            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (isActive) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent != shown) {
                                shown = percent
                                _state.value = UpdateState.Downloading(release, (done.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
        }
        val apk = File(dir, safeName(release.apkName))
        if (!part.renameTo(apk)) throw IOException("Could not keep the download")
        apk
    }

    /** Same package and (where Android tells us) the same signing key as this app. */
    private fun isOurApp(apk: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        if (Build.VERSION.SDK_INT < 28) return true
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull() ?: return false
        return signerHashes(archive).isNotEmpty() && signerHashes(archive) == signerHashes(installed)
    }

    private fun signerHashes(info: PackageInfo): Set<String> {
        if (Build.VERSION.SDK_INT < 28) return emptySet()
        val signers = info.signingInfo?.apkContentsSigners ?: return emptySet()
        val sha = MessageDigest.getInstance("SHA-256")
        return signers.map { sig -> sha.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private fun dir() = File(context.cacheDir, "updates")

    private fun safeName(name: String) = name.replace(Regex("""[^\w.\-]"""), "_")

    private companion object {
        const val TAG = "MelodixUpdates"
        // Often enough that a version out today is found today (once a day missed releases
        // made later the same day), rare enough to stay far below GitHub's request limit.
        const val CHECK_EVERY_MS = 3 * 60 * 60_000L
    }
}
