package com.vw.mib3.launcher

import android.app.Application
import com.vw.mib3.launcher.data.can.TopwayCanRepository
import com.vw.mib3.launcher.data.db.AppDatabase
import com.vw.mib3.launcher.data.media.AudioVisualizerManager
import com.vw.mib3.launcher.data.media.MediaSessionRepository
import com.vw.mib3.launcher.data.media.SpatialDspManager
import com.vw.mib3.launcher.data.prefs.LauncherPreferences
import com.vw.mib3.launcher.data.system.SystemStatusRepository
import com.vw.mib3.launcher.data.update.GitHubReleaseUpdater

class VwLauncherApp : Application() {

    lateinit var database: AppDatabase
        private set
    lateinit var preferences: LauncherPreferences
        private set
    lateinit var canRepository: TopwayCanRepository
        private set
    lateinit var mediaRepository: MediaSessionRepository
        private set
    lateinit var visualizerManager: AudioVisualizerManager
        private set
    lateinit var spatialDspManager: SpatialDspManager
        private set
    lateinit var systemStatusRepository: SystemStatusRepository
        private set
    lateinit var releaseUpdater: GitHubReleaseUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferences = LauncherPreferences(this)
        canRepository = TopwayCanRepository(this, preferences)
        mediaRepository = MediaSessionRepository(this, database.trackCacheDao())
        visualizerManager = AudioVisualizerManager(this)
        spatialDspManager = SpatialDspManager()
        systemStatusRepository = SystemStatusRepository(this)
        releaseUpdater = GitHubReleaseUpdater(this)
    }
}
