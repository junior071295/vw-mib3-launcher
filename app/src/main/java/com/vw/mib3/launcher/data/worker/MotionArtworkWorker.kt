package com.vw.mib3.launcher.data.worker

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vw.mib3.launcher.data.db.AppDatabase
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import com.vw.mib3.launcher.data.network.MotionArtworkFetcher
import com.vw.mib3.launcher.data.network.MotionArtworkResult
import java.util.concurrent.TimeUnit

/**
 * WorkManager CoroutineWorker constrained strictly to NetworkType.UNMETERED (Wi-Fi only,
 * never mobile data). Automatically wakes up when Wi-Fi becomes available and caches
 * all PENDING Apple Music animated MP4 covers into internal storage.
 */
class MotionArtworkWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val dao = AppDatabase.getInstance(applicationContext).trackCacheDao()
        val fetcher = MotionArtworkFetcher(applicationContext)
        val pendingTracks = dao.getPendingTracks()

        if (pendingTracks.isEmpty()) {
            return Result.success()
        }

        Log.i(TAG, "Processing ${pendingTracks.size} pending Apple Music motion covers over Wi-Fi")
        var hadTransientError = false

        for (track in pendingTracks) {
            if (isStopped) break

            when (val outcome = fetcher.fetchAndCache(
                trackKey = track.trackKey,
                title = track.title,
                artist = track.artist,
                album = track.album
            )) {
                is MotionArtworkResult.Success -> {
                    dao.updateStatus(
                        trackKey = track.trackKey,
                        status = TrackCacheStatus.CACHED,
                        localFilePath = outcome.localFilePath
                    )
                }

                is MotionArtworkResult.Unavailable -> {
                    dao.updateStatus(
                        trackKey = track.trackKey,
                        status = TrackCacheStatus.UNAVAILABLE,
                        localFilePath = null
                    )
                }

                is MotionArtworkResult.TransientError -> {
                    hadTransientError = true
                }
            }
        }

        return if (hadTransientError) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "MotionArtworkWorker"
        private const val UNIQUE_WORK_NAME = "vw_mib3_wifi_motion_artwork_sync"

        fun enqueueWifiOnlySync(context: Context, replaceExisting: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresStorageNotLow(true)
                .build()

            val request = OneTimeWorkRequestBuilder<MotionArtworkWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
                .build()

            val policy = if (replaceExisting) {
                ExistingWorkPolicy.REPLACE
            } else {
                ExistingWorkPolicy.KEEP
            }

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                policy,
                request
            )
        }
    }
}
