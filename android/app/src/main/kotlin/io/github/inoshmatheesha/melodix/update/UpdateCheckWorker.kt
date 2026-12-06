package io.github.inoshmatheesha.melodix.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.inoshmatheesha.melodix.core.data.update.AppUpdates
import java.util.concurrent.TimeUnit

/**
 * Once a day, even when Melodix is closed: asks GitHub for a new version and, the
 * first time one is found, posts a notification ([UpdateNotifier]). Only GitHub is
 * asked, and only while "Check automatically" is on.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val updates = EntryPointAccessors.fromApplication(applicationContext, UpdatesEntryPoint::class.java).updates()
        val release = updates.newVersionToNotify() ?: return Result.success()
        if (UpdateNotifier.show(applicationContext, release)) updates.notified(release)
        return Result.success()
    }

    /** How the worker (made by WorkManager, not Hilt) gets the app's [AppUpdates]. */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface UpdatesEntryPoint {
        fun updates(): AppUpdates
    }

    companion object {
        private const val WORK = "melodix-update-check"

        /** Starts the daily check (kept if already planned), or stops it when [on] is false. */
        fun schedule(context: Context, on: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!on) {
                work.cancelUniqueWork(WORK)
                return
            }
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS)
                // The app looks by itself when it opens; the first background look is a day later.
                .setInitialDelay(1, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
