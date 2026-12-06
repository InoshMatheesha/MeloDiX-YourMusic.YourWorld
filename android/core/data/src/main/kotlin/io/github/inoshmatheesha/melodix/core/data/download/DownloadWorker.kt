package io.github.inoshmatheesha.melodix.core.data.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Runs one download (see [Downloads.run]). WorkManager retries it with a pause after a failure. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val trackId = inputData.getString(KEY_TRACK) ?: return Result.failure()
        val downloads = EntryPointAccessors.fromApplication(applicationContext, DownloadEntryPoint::class.java).downloads()
        return downloads.run(trackId, runAttemptCount)
    }

    /** How the worker (made by WorkManager, not Hilt) gets the app's [Downloads]. */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface DownloadEntryPoint {
        fun downloads(): Downloads
    }

    companion object {
        const val KEY_TRACK = "trackId"
    }
}
