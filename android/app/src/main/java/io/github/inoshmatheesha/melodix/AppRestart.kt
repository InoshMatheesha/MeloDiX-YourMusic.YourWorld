package io.github.inoshmatheesha.melodix

import android.content.Context
import android.content.Intent
import android.os.Process
import kotlin.system.exitProcess

/**
 * "Restart Melodix" (after an account import, language change, ...). The
 * backend runs inside this process and Node cannot start twice, so a restart
 * means a new process: launch the app fresh, then end this one.
 */
object AppRestart {
    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) ?: return
        context.startActivity(Intent.makeRestartActivityTask(intent.component))
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }
}
