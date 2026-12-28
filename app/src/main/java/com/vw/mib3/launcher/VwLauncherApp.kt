package com.vw.mib3.launcher

import android.app.Application
import com.vw.mib3.launcher.data.can.TopwayCanRepository
import com.vw.mib3.launcher.data.db.AppDatabase
import com.vw.mib3.launcher.data.media.AudioVisualizerManager
import com.vw.mib3.launcher.data.media.CabinAutoEqEngine
import com.vw.mib3.launcher.data.media.MediaSessionRepository
import com.vw.mib3.launcher.data.media.SpatialDspManager
import com.vw.mib3.launcher.data.media.TopwayHardwareDspController
import com.vw.mib3.launcher.data.prefs.LauncherPreferences
import com.vw.mib3.launcher.data.radio.TopwayRadioRepository
import com.vw.mib3.launcher.data.system.SystemStatusRepository
import com.vw.mib3.launcher.data.topway.TopwayCommandRepository
import com.vw.mib3.launcher.data.update.GitHubReleaseUpdater

class VwLauncherApp : Application() {

    lateinit var database: AppDatabase
        private set
    lateinit var preferences: LauncherPreferences
        private set
    lateinit var topwayCommandRepository: TopwayCommandRepository
        private set
    lateinit var canRepository: TopwayCanRepository
        private set
    lateinit var mediaRepository: MediaSessionRepository
        private set
    lateinit var radioRepository: TopwayRadioRepository
        private set
    lateinit var visualizerManager: AudioVisualizerManager
        private set
    lateinit var spatialDspManager: SpatialDspManager
        private set
    lateinit var hardwareDspController: TopwayHardwareDspController
        private set
    lateinit var cabinAutoEqEngine: CabinAutoEqEngine
        private set
    lateinit var systemStatusRepository: SystemStatusRepository
        private set
    lateinit var releaseUpdater: GitHubReleaseUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferences = LauncherPreferences(this)
        topwayCommandRepository = TopwayCommandRepository(this)
        canRepository = TopwayCanRepository(this, preferences)
        mediaRepository = MediaSessionRepository(
            context = this,
            trackCacheDao = database.trackCacheDao(),
            commandRepository = topwayCommandRepository
        )
        radioRepository = TopwayRadioRepository(
            context = this,
            commandRepository = topwayCommandRepository,
            radioCacheDao = database.radioStationCacheDao(),
            trackCacheDao = database.trackCacheDao()
        )
        visualizerManager = AudioVisualizerManager(this)
        spatialDspManager = SpatialDspManager()
        hardwareDspController = TopwayHardwareDspController(this)
        cabinAutoEqEngine = CabinAutoEqEngine(this, hardwareDspController, topwayCommandRepository)
        systemStatusRepository = SystemStatusRepository(this)
        releaseUpdater = GitHubReleaseUpdater(this)
    }
}
