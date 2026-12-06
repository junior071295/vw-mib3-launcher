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
 * WorkManager CoroutineWorker constrained to NetworkType.CONNECTED (works on home Wi-Fi,
 * phone Wi-Fi hotspots — which Android marks as metered — and 4G SIM head units).
 * Automatically wakes up when internet becomes available and caches BOTH:
 * 1) All PENDING Apple Music animated `.mp4` + 600x600 static `.jpg` covers (`TrackCacheEntity`)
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
            Log.i(TAG, "Processing ${pendingTracks.size} pending Apple Music animated/static covers")
            for (track in pendingTracks) {
                if (isStopped) break
                when (val outcome = motionFetcher.fetchAndCache(
                    trackKey = track.trackKey,
                    title = track.title,
                    artist = track.artist,
                    album = track.album
                )) {
                    is MotionArtworkResult.AnimatedAndStatic -> {
                        trackDao.updateArtwork(
                            trackKey = track.trackKey,
                            status = TrackCacheStatus.CACHED,
                            localFilePath = outcome.motionFilePath,
                            staticCoverLocalPath = outcome.staticCoverPath
                        )
                    }
                    is MotionArtworkResult.StaticOnly -> {
                        trackDao.updateArtwork(
                            trackKey = track.trackKey,
                            status = TrackCacheStatus.STATIC_ONLY,
                            localFilePath = null,
                            staticCoverLocalPath = outcome.staticCoverPath
                        )
                    }
                    is MotionArtworkResult.Unavailable -> {
                        trackDao.updateArtwork(
                            trackKey = track.trackKey,
                            status = TrackCacheStatus.UNAVAILABLE,
                            localFilePath = null,
                            staticCoverLocalPath = null
                        )
                    }
                    is MotionArtworkResult.TransientError -> {
                        hadTransientError = true
                    }
                }
            }
        }

        val pendingStations = radioDao.getPendingStations()
        if (pendingStations.isNotEmpty()) {
            Log.i(TAG, "Processing ${pendingStations.size} pending FM/AM radio station logos")
            for (station in pendingStations) {
                if (isStopped) break
                when (val outcome = radioFetcher.fetchAndCacheStationLogo(
                    stationKey = station.stationKey,
                    stationName = station.stationName,
                    band = station.band,
                    frequencyRaw = station.frequencyKhzOr10Khz
                )) {
                    is RadioLogoResult.Success -> {
                        radioDao.updateResolvedStation(
                            stationKey = station.stationKey,
                            status = RadioCacheStatus.CACHED,
                            localPath = outcome.localFilePath,
                            resolvedName = outcome.resolvedStationName
                        )
                    }
                    is RadioLogoResult.Unavailable -> {
                        radioDao.updateResolvedStation(
                            stationKey = station.stationKey,
                            status = RadioCacheStatus.UNAVAILABLE,
                            localPath = null,
                            resolvedName = null
                        )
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
                .setRequiredNetworkType(NetworkType.CONNECTED)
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
