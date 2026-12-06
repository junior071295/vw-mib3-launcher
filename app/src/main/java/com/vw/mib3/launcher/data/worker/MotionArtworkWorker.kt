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
import com.vw.mib3.launcher.data.db.RadioCacheStatus
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import com.vw.mib3.launcher.data.network.MotionArtworkFetcher
import com.vw.mib3.launcher.data.network.MotionArtworkResult
import com.vw.mib3.launcher.data.network.RadioLogoFetcher
import com.vw.mib3.launcher.data.network.RadioLogoResult
import java.util.concurrent.TimeUnit

/**
 * WorkManager CoroutineWorker constrained strictly to NetworkType.UNMETERED (Wi-Fi only,
 * never mobile data). Automatically wakes up when Wi-Fi becomes available and caches BOTH:
 * 1) All PENDING Apple Music animated MP4 covers (`TrackCacheEntity`)
 * 2) All PENDING FM/AM Radio station logos (`RadioStationCacheEntity`)
 */
class MotionArtworkWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val db = AppDatabase.getInstance(applicationContext)
        val trackDao = db.trackCacheDao()
        val radioDao = db.radioStationCacheDao()
        val motionFetcher = MotionArtworkFetcher(applicationContext)
        val radioFetcher = RadioLogoFetcher(applicationContext)

        var hadTransientError = false

        val pendingTracks = trackDao.getPendingTracks()
        if (pendingTracks.isNotEmpty()) {
            Log.i(TAG, "Processing ${pendingTracks.size} pending Apple Music motion covers over Wi-Fi")
            for (track in pendingTracks) {
                if (isStopped) break
                when (val outcome = motionFetcher.fetchAndCache(
                    trackKey = track.trackKey,
                    title = track.title,
                    artist = track.artist,
                    album = track.album
                )) {
                    is MotionArtworkResult.Success -> {
                        trackDao.updateStatus(track.trackKey, TrackCacheStatus.CACHED, outcome.localFilePath)
                    }
                    is MotionArtworkResult.Unavailable -> {
                        trackDao.updateStatus(track.trackKey, TrackCacheStatus.UNAVAILABLE, null)
                    }
                    is MotionArtworkResult.TransientError -> {
                        hadTransientError = true
                    }
                }
            }
        }

        val pendingStations = radioDao.getPendingStations()
        if (pendingStations.isNotEmpty()) {
            Log.i(TAG, "Processing ${pendingStations.size} pending FM/AM radio station logos over Wi-Fi")
            for (station in pendingStations) {
                if (isStopped) break
                when (val outcome = radioFetcher.fetchAndCacheStationLogo(
                    stationKey = station.stationKey,
                    stationName = station.stationName,
                    band = station.band,
                    frequencyRaw = station.frequencyKhzOr10Khz
                )) {
                    is RadioLogoResult.Success -> {
                        radioDao.updateStatus(station.stationKey, RadioCacheStatus.CACHED, outcome.localFilePath)
                    }
                    is RadioLogoResult.Unavailable -> {
                        radioDao.updateStatus(station.stationKey, RadioCacheStatus.UNAVAILABLE, null)
                    }
                    is RadioLogoResult.TransientError -> {
                        hadTransientError = true
                    }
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
