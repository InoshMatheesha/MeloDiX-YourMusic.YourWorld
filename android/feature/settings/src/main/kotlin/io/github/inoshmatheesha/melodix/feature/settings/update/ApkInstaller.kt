package io.github.inoshmatheesha.melodix.feature.settings.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hands a downloaded update to Android's installer. Android always shows its own
 * "Do you want to update this app?" prompt; the update keeps all your data.
 */
internal object ApkInstaller {

    private val _failed = MutableStateFlow(false)

    /** True when the last install did not go through (the screen offers to try again). */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    /** Whether the user allowed Melodix to install apps (Android 8+ asks once). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Opens the system page where the user allows it. */
    fun openInstallPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /** Off after an install failed with the profile next to it, so trying again goes without. */
    @Volatile
    private var passProfile = true

    suspend fun install(context: Context, apk: File) = withContext(Dispatchers.IO) {
        _failed.value = false
        val profile = if (passProfile) DexMetadata.of(apk, Build.VERSION.SDK_INT) else null
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("melodix.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Android pairs it with the APK by its name.
            profile?.let {
                session.openWrite("melodix.dm", 0, it.size.toLong()).use { out ->
                    out.write(it)
                    session.fsync(out)
                }
            }
            val callback = PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, InstallReceiver::class.java),
                // The installer adds its answer to this intent, so it must stay changeable.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(callback.intentSender)
        }
    }

    internal fun reportFailure() {
        passProfile = false
        _failed.value = true
    }
}

/** The installer's answers: show its prompt, or note that it failed. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val prompt = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(prompt) }.onFailure { ApkInstaller.reportFailure() }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // The app restarts as the new version.
            else -> {
                Log.w("MelodixUpdates", "Install failed ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                // Cancelled by the user is not an error worth showing.
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) ApkInstaller.reportFailure()
            }
        }
    }
}
