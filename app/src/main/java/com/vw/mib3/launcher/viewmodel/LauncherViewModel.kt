package com.vw.mib3.launcher.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vw.mib3.launcher.VwLauncherApp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.data.db.MaintenanceRecordEntity
import com.vw.mib3.launcher.data.db.MaintenanceSyncStatus
import com.vw.mib3.launcher.data.db.RadioCacheStatus
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import com.vw.mib3.launcher.data.media.AudioReactiveState
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.data.media.ProjectionMediaBridge
import com.vw.mib3.launcher.data.navigation.NavigationRepository
import com.vw.mib3.launcher.data.navigation.NavigationState
import com.vw.mib3.launcher.data.network.MaintenanceApiFactory
import com.vw.mib3.launcher.data.network.MaintenancePayload
import com.vw.mib3.launcher.data.prefs.LauncherSettings
import com.vw.mib3.launcher.data.radio.RadioState
import com.vw.mib3.launcher.data.system.SystemStatusState
import com.vw.mib3.launcher.data.update.ReleaseInfo
import com.vw.mib3.launcher.data.update.UpdateStatus
import com.vw.mib3.launcher.data.worker.MotionArtworkWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class DockTab {
    INICIO,
    CLUSTER,
    APPS,
    AJUSTES
}

data class ArtworkCacheSummary(
    val cachedCount: Int = 0,
    val pendingCount: Int = 0,
    val unavailableCount: Int = 0,
    val radioLogosCached: Int = 0,
    val radioLogosPending: Int = 0
)

class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VwLauncherApp
    private val preferences = app.preferences
    private val topwayCommandRepository = app.topwayCommandRepository
    private val canRepository = app.canRepository
    private val mediaRepository = app.mediaRepository
    private val radioRepository = app.radioRepository
    private val visualizerManager = app.visualizerManager
    private val spatialDspManager = app.spatialDspManager
    private val cabinAutoEqEngine = app.cabinAutoEqEngine
    private val systemStatusRepository = app.systemStatusRepository
    private val releaseUpdater = app.releaseUpdater
    private val maintenanceDao = app.database.maintenanceRecordDao()
    private val trackCacheDao = app.database.trackCacheDao()
    private val radioCacheDao = app.database.radioStationCacheDao()

    private val _activeTab = MutableStateFlow(DockTab.INICIO)
    val activeTab: StateFlow<DockTab> = _activeTab.asStateFlow()

    private val _isNowPlayingExpanded = MutableStateFlow(false)
    val isNowPlayingExpanded: StateFlow<Boolean> = _isNowPlayingExpanded.asStateFlow()

    val telemetry: StateFlow<CarTelemetryState> = canRepository.telemetry
    val canDebugSummary: StateFlow<String> = canRepository.canDebugSummary
    val nowPlaying: StateFlow<NowPlayingState> = mediaRepository.nowPlaying
    val radioState: StateFlow<RadioState> = radioRepository.radioState
    val cabinAutoEqState: StateFlow<com.vw.mib3.launcher.data.media.CabinAutoEqState> = cabinAutoEqEngine.state
    val mediaDebugSummary: StateFlow<String> = combine(
        mediaRepository.mediaDebugSummary,
        topwayCommandRepository.debugSummary
    ) { m, cmd -> "$m | $cmd" }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = "Media: inicializando..."
    )
    val bridgeDebugSummary: StateFlow<String> = combine(
        ProjectionMediaBridge.bridgeDebug,
        radioRepository.radioDebug
    ) { b, r -> "$b | $r" }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = "Bridge: inicializando..."
    )
    val audioState: StateFlow<AudioReactiveState> = visualizerManager.audioState
    val navigationState: StateFlow<NavigationState> = NavigationRepository.navigationState
    val systemStatus: StateFlow<SystemStatusState> = systemStatusRepository.status
    val updateStatus: StateFlow<UpdateStatus> = releaseUpdater.status

    val settings: StateFlow<LauncherSettings> = preferences.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LauncherSettings()
        )

    val maintenanceRecords: StateFlow<List<MaintenanceRecordEntity>> = maintenanceDao.observeAll()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val artworkCacheSummary: StateFlow<ArtworkCacheSummary> = combine(
        trackCacheDao.observeAll(),
        radioCacheDao.observeAll()
    ) { tracks, stations ->
        ArtworkCacheSummary(
            cachedCount = tracks.count {
                it.status == TrackCacheStatus.CACHED || it.status == TrackCacheStatus.STATIC_ONLY
            },
            pendingCount = tracks.count { it.status == TrackCacheStatus.PENDING },
            unavailableCount = tracks.count { it.status == TrackCacheStatus.UNAVAILABLE },
            radioLogosCached = stations.count { it.status == RadioCacheStatus.CACHED },
            radioLogosPending = stations.count { it.status == RadioCacheStatus.PENDING }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ArtworkCacheSummary()
    )

    private val _serviceFeedback = MutableStateFlow<String?>(null)
    val serviceFeedback: StateFlow<String?> = _serviceFeedback.asStateFlow()

    private var hasHydratedAutoEq = false

    init {
        cabinAutoEqEngine.startDsp()
        viewModelScope.launch {
            preferences.settingsFlow.collect { s ->
                spatialDspManager.setEnabled(s.spatialDspEnabled)
                if (!hasHydratedAutoEq) {
                    hasHydratedAutoEq = true
                    cabinAutoEqEngine.hydrateFromPrefs(
                        enabled = s.autoEqEnabled,
                        targetId = s.autoEqTargetId,
                        gainsDb = s.autoEqGainsDb,
                        measuredDb = s.autoEqMeasuredDb
                    )
                }
            }
        }
        viewModelScope.launch {
            radioRepository.hardwareRadioActivated.collect {
                _activeTab.value = DockTab.INICIO
                _isNowPlayingExpanded.value = true
            }
        }
    }

    fun startCabinAutoEqCalibration() {
        cabinAutoEqEngine.startCalibration { gains, measured ->
            viewModelScope.launch {
                preferences.saveAutoEq(
                    enabled = true,
                    targetId = cabinAutoEqState.value.selectedTarget.id,
                    gainsDb = gains,
                    measuredDb = measured
                )
            }
        }
    }

    fun cancelCabinAutoEqCalibration() = cabinAutoEqEngine.cancelCalibration()

    fun toggleCabinAutoEq(enabled: Boolean) {
        cabinAutoEqEngine.setEnabled(enabled)
        viewModelScope.launch {
            preferences.saveAutoEq(
                enabled = enabled,
                targetId = cabinAutoEqState.value.selectedTarget.id,
                gainsDb = cabinAutoEqState.value.baseGainsDb
            )
        }
    }

    fun toggleDynamicVolumeEq(enabled: Boolean) {
        cabinAutoEqEngine.setDynamicVolumeEq(enabled)
    }

    fun selectAutoEqTarget(target: com.vw.mib3.launcher.data.media.AutoEqTarget) {
        cabinAutoEqEngine.setTarget(target) { gains ->
            viewModelScope.launch {
                preferences.saveAutoEq(
                    enabled = cabinAutoEqState.value.isEnabled,
                    targetId = target.id,
                    gainsDb = gains
                )
            }
        }
    }

    fun adjustAutoEqBand(bandIndex: Int, gainDb: Float) {
        val updated = cabinAutoEqEngine.setBandGain(bandIndex, gainDb)
        viewModelScope.launch {
            preferences.saveAutoEq(
                enabled = true,
                targetId = cabinAutoEqState.value.selectedTarget.id,
                gainsDb = updated
            )
        }
    }

    fun resetAutoEqFlat() {
        val flat = cabinAutoEqEngine.resetToFlat()
        viewModelScope.launch {
            preferences.saveAutoEq(
                enabled = false,
                targetId = cabinAutoEqState.value.selectedTarget.id,
                gainsDb = flat,
                measuredDb = flat
            )
        }
    }

    fun selectTab(tab: DockTab) {
        _isNowPlayingExpanded.value = false
        _activeTab.value = tab
    }

    fun toggleNowPlayingExpanded() {
        _isNowPlayingExpanded.value = !_isNowPlayingExpanded.value
    }

    fun collapseNowPlaying() {
        _isNowPlayingExpanded.value = false
    }

    // Trip Odometer Reset (Cluster screen button)
    fun resetTripOdometer() {
        canRepository.resetTripOdometer()
    }

    // Unified Audio Source Switching (MEDIA [Last App / BT] vs Native FM/AM Radio)
    fun selectRadioMode(enableRadio: Boolean) {
        if (enableRadio) {
            radioRepository.activateRadioSource()
        } else {
            radioRepository.setRadioUiActive(false)
            mediaRepository.resumeLastMediaSource(delayMs = 250L)
        }
    }

    /** Auto-resumes the last active media app on boot, ACC ON, or screen-on if nothing is playing. */
    fun autoResumePlaybackOnWake(delayMs: Long = 1_200L) {
        if (radioState.value.isRadioAudioActive || nowPlaying.value.isPlaying) return
        mediaRepository.resumeLastMediaSource(delayMs = delayMs, onlyIfNotPlaying = true)
    }

    // Media Controls
    fun onPlayPause() = mediaRepository.togglePlayPause()
    fun onNextTrack() = mediaRepository.skipToNext()
    fun onPreviousTrack() = mediaRepository.skipToPrevious()
    fun onSeekTo(positionMs: Long) = mediaRepository.seekTo(positionMs)

    // Native Radio FM/AM Controls
    fun onRadioSeekPrevious() = radioRepository.seekPrevious()
    fun onRadioSeekNext() = radioRepository.seekNext()
    fun onRadioStepPrevious() = radioRepository.stepPrevious()
    fun onRadioStepNext() = radioRepository.stepNext()
    fun onRadioToggleBand() = radioRepository.toggleBand()
    fun onRadioTuneFraction(fraction: Float) = radioRepository.tuneByFraction(fraction)
    fun onRadioSelectPreset(slot: Int) = radioRepository.selectPreset(slot)
    fun onRadioSavePreset(slot: Int) = radioRepository.saveCurrentToPreset(slot)
    fun onRadioNextPreset() = radioRepository.selectNextPreset()
    fun onRadioPreviousPreset() = radioRepository.selectPreviousPreset()

    fun toggleSpatialDsp() {
        val next = !settings.value.spatialDspEnabled
        viewModelScope.launch {
            preferences.setSpatialDspEnabled(next)
        }
    }

    // Maintenance Logging (Room + HTTP POST to configurable LAN server)
    fun logMaintenance(serviceType: String, notes: String = "") {
        val currentOdo = telemetry.value.odometerKm.toInt()
        val now = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            val insertedId = maintenanceDao.insert(
                MaintenanceRecordEntity(
                    serviceType = serviceType,
                    odometerKm = currentOdo,
                    timestamp = now,
                    notes = notes.trim(),
                    syncStatus = MaintenanceSyncStatus.PENDING
                )
            )
            _serviceFeedback.value = "Guardado: $serviceType @ $currentOdo km. Enviando al servidor..."
            val synced = postRecordToServer(
                id = insertedId,
                serviceType = serviceType,
                odometerKm = currentOdo,
                timestampMs = now,
                notes = notes.trim()
            )
            _serviceFeedback.value = if (synced) {
                "$serviceType registrado y sincronizado con el servidor."
            } else {
                "$serviceType guardado localmente (pendiente de servidor)."
            }
        }
    }

    fun retryPendingMaintenanceSync() {
        viewModelScope.launch(Dispatchers.IO) {
            val unsynced = maintenanceDao.getUnsynced()
            if (unsynced.isEmpty()) {
                _serviceFeedback.value = "Todos los registros ya están sincronizados."
                return@launch
            }
            var syncedCount = 0
            for (record in unsynced) {
                val ok = postRecordToServer(
                    id = record.id,
                    serviceType = record.serviceType,
                    odometerKm = record.odometerKm,
                    timestampMs = record.timestamp,
                    notes = record.notes
                )
                if (ok) syncedCount++
            }
            _serviceFeedback.value = "Sincronizados $syncedCount de ${unsynced.size} registros."
        }
    }

    fun deleteMaintenanceRecord(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            maintenanceDao.deleteById(id)
        }
    }

    private suspend fun postRecordToServer(
        id: Long,
        serviceType: String,
        odometerKm: Int,
        timestampMs: Long,
        notes: String
    ): Boolean {
        val serverUrl = settings.value.serverBaseUrl
        return try {
            val api = MaintenanceApiFactory.create(serverUrl)
            val response = api.postMaintenance(
                MaintenancePayload(
                    serviceType = serviceType,
                    odometerKm = odometerKm,
                    timestampMs = timestampMs,
                    notes = notes
                )
            )
            if (response.isSuccessful) {
                maintenanceDao.updateSyncStatus(id, MaintenanceSyncStatus.SYNCED)
                true
            } else {
                maintenanceDao.updateSyncStatus(id, MaintenanceSyncStatus.FAILED)
                false
            }
        } catch (_: Exception) {
            maintenanceDao.updateSyncStatus(id, MaintenanceSyncStatus.FAILED)
            false
        }
    }

    // Settings & Preferences
    fun updateServerBaseUrl(url: String) {
        viewModelScope.launch { preferences.setServerBaseUrl(url) }
    }

    fun updateBaseOdometerKm(km: Double) {
        viewModelScope.launch { preferences.setBaseOdometerKm(km) }
    }

    fun setSimulatorEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setSimulatorEnabled(enabled) }
    }

    fun setInvertTurnSignals(invert: Boolean) {
        viewModelScope.launch { preferences.setInvertTurnSignals(invert) }
    }

    fun updateSimulatorTelemetry(transform: (CarTelemetryState) -> CarTelemetryState) {
        canRepository.updateSimulatorState(transform)
    }

    fun updateGitHubRepo(owner: String, repo: String) {
        viewModelScope.launch { preferences.setGitHubRepo(owner, repo) }
    }

    // GitHub Releases Self-Updater
    fun checkForUpdates() {
        val s = settings.value
        viewModelScope.launch {
            releaseUpdater.checkForUpdates(s.githubOwner, s.githubRepo)
        }
    }

    fun downloadAndInstallRelease(release: ReleaseInfo) {
        viewModelScope.launch {
            val file = releaseUpdater.downloadAndInstall(release)
            if (file != null) {
                releaseUpdater.launchInstaller(file)
            }
        }
    }

    fun launchReadyInstaller(apkFile: java.io.File) {
        releaseUpdater.launchInstaller(apkFile)
    }

    fun triggerWifiArtworkSync(retryUnavailable: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            if (retryUnavailable) {
                trackCacheDao.resetUnavailableToPending()
                radioCacheDao.resetUnavailableToPending()
            }
            mediaRepository.syncAllPendingTracksImmediatelyIfOnline()
            radioRepository.syncPendingRadioLogosIfOnline()
            MotionArtworkWorker.enqueueWifiOnlySync(app, replaceExisting = true)
        }
    }

    fun onResumeLifecycle() {
        topwayCommandRepository.bind()
        canRepository.bind()
        mediaRepository.start()
        mediaRepository.refreshActiveSessions()
        radioRepository.start()
        visualizerManager.start()
    }

    fun onPauseLifecycle() {
        visualizerManager.release()
    }

    override fun onCleared() {
        super.onCleared()
        visualizerManager.release()
        spatialDspManager.release()
        radioRepository.stop()
        mediaRepository.stop()
        canRepository.unbind()
        topwayCommandRepository.unbind()
    }
}
