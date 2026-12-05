package com.vw.mib3.launcher.data.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.vw.mib3.launcher.data.db.TrackCacheDao
import com.vw.mib3.launcher.data.db.TrackCacheEntity
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import com.vw.mib3.launcher.data.worker.MotionArtworkWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Priority-aware MediaSession repository:
 * - Priority 1: Projection / mobile connection sources (`com.zjinnova.zlink`, Android Auto,
 *   CarPlay, Topway Bluetooth `com.tw.bt`) when active playback/metadata exists.
 * - Priority 2: System / local players (Spotify, Apple Music, YouTube Music, BitChord, etc.)
 *   via MediaSessionManager.getActiveSessions(...).
 *
 * Also handles Room caching and Wi-Fi-only WorkManager downloads for animated MP4 covers.
 */
class MediaSessionRepository(
    private val context: Context,
    private val trackCacheDao: TrackCacheDao
) {
    companion object {
        private const val TAG = "MediaSessionRepository"

        private val PROJECTION_PACKAGES = listOf(
            "com.zjinnova.zlink",
            "com.google.android.projection.gearhead",
            "com.tw.bt",
            "com.tw.btmusic",
            "com.android.bluetooth",
            "com.syu.bt"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaSessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    private val listenerComponent =
        ComponentName(context, MediaNotificationListener::class.java)

    private var activeController: MediaController? = null
    private var lastPlaybackState: PlaybackState? = null
    private var latestControllers: List<MediaController> = emptyList()
    private var latestNotificationMedia: NotificationMediaSnapshot? = null
    private var trackCacheObserverJob: Job? = null
    private var isListening = false

    private val _nowPlaying = MutableStateFlow(NowPlayingState())
    val nowPlaying: StateFlow<NowPlayingState> = _nowPlaying.asStateFlow()

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            reEvaluateActiveSource()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            lastPlaybackState = state
            reEvaluateActiveSource()
        }

        override fun onSessionDestroyed() {
            refreshActiveSessions()
        }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            latestControllers = controllers.orEmpty()
            reEvaluateActiveSource()
        }

    init {
        observeProjectionNotificationBridge()
        startProgressTicker()
    }

    private fun observeProjectionNotificationBridge() {
        scope.launch {
            ProjectionMediaBridge.notificationMedia.collect { snapshot ->
                latestNotificationMedia = snapshot
                mainHandler.post { reEvaluateActiveSource() }
            }
        }
    }

    fun start() {
        if (isListening) return
        val manager = mediaSessionManager ?: return
        try {
            manager.addOnActiveSessionsChangedListener(
                sessionsChangedListener,
                listenerComponent,
                mainHandler
            )
            isListening = true
            refreshActiveSessions()
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification access not yet granted for MediaSessionManager")
        } catch (e: Exception) {
            Log.e(TAG, "Unable to attach MediaSessionManager listener", e)
        }
    }

    fun stop() {
        if (isListening) {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            } catch (_: Exception) {
            }
            isListening = false
        }
        detachController()
    }

    fun refreshActiveSessions() {
        val manager = mediaSessionManager ?: return
        try {
            latestControllers = manager.getActiveSessions(listenerComponent)
            reEvaluateActiveSource()
        } catch (_: SecurityException) {
            // Permission not granted yet
        } catch (e: Exception) {
            Log.w(TAG, "Failed refreshing active media sessions", e)
        }
    }

    fun togglePlayPause() {
        val controller = activeController
        if (controller != null) {
            val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) controller.transportControls.pause()
            else controller.transportControls.play()
            return
        }
        try {
            latestNotificationMedia?.playPauseIntent?.send()
        } catch (_: Exception) {
        }
    }

    fun skipToNext() {
        val controller = activeController
        if (controller != null) {
            controller.transportControls.skipToNext()
            return
        }
        try {
            latestNotificationMedia?.nextIntent?.send()
        } catch (_: Exception) {
        }
    }

    fun skipToPrevious() {
        val controller = activeController
        if (controller != null) {
            controller.transportControls.skipToPrevious()
            return
        }
        try {
            latestNotificationMedia?.prevIntent?.send()
        } catch (_: Exception) {
        }
    }

    private fun isProjectionPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return PROJECTION_PACKAGES.any { pkg.startsWith(it, ignoreCase = true) }
    }

    private fun hasActiveMetadata(controller: MediaController): Boolean {
        val md = controller.metadata ?: return false
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        return !title.isNullOrBlank()
    }

    private fun isControllerPlaying(controller: MediaController): Boolean {
        return controller.playbackState?.state == PlaybackState.STATE_PLAYING
    }

    /**
     * Enforces source priority:
     * 1. Playing projection/ZLink/BT MediaController
     * 2. Active projection/ZLink media notification (if playing or has metadata and no local playing)
     * 3. Playing local/system app MediaController (Spotify, Apple Music, YT Music, BitChord, etc.)
     * 4. Paused projection/ZLink MediaController with metadata
     * 5. Paused local/system app MediaController with metadata
     */
    private fun reEvaluateActiveSource() {
        val controllers = latestControllers
        val projectionNotif = latestNotificationMedia

        val playingProjection = controllers.firstOrNull {
            isProjectionPackage(it.packageName) && isControllerPlaying(it) && hasActiveMetadata(it)
        } ?: controllers.firstOrNull {
            isProjectionPackage(it.packageName) && isControllerPlaying(it)
        }

        val playingLocal = controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && isControllerPlaying(it) && hasActiveMetadata(it)
        } ?: controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && isControllerPlaying(it)
        }

        val pausedProjection = controllers.firstOrNull {
            isProjectionPackage(it.packageName) && hasActiveMetadata(it)
        }

        val pausedLocal = controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && hasActiveMetadata(it)
        }

        // Priority 1a: Active playing ZLink / Android Auto / CarPlay / BT MediaController
        if (playingProjection != null) {
            attachAndSyncController(playingProjection)
            return
        }

        // Priority 1b: Active playing ZLink notification without standard MediaSession
        if (projectionNotif != null && projectionNotif.isPlaying) {
            detachController()
            syncFromNotificationSnapshot(projectionNotif)
            return
        }

        // Priority 2a: Playing local/system app (Spotify, Apple Music, YouTube Music, BitChord...)
        if (playingLocal != null) {
            attachAndSyncController(playingLocal)
            return
        }

        // Priority 1c: Paused ZLink/BT session with active track metadata
        if (pausedProjection != null) {
            attachAndSyncController(pausedProjection)
            return
        }
        if (projectionNotif != null) {
            detachController()
            syncFromNotificationSnapshot(projectionNotif)
            return
        }

        // Priority 2b: Paused local app with metadata
        if (pausedLocal != null) {
            attachAndSyncController(pausedLocal)
            return
        }

        // Nothing active anywhere -> clean empty state (no fake demo song)
        detachController()
        _nowPlaying.value = NowPlayingState()
    }

    private fun attachAndSyncController(chosen: MediaController) {
        if (chosen.sessionToken != activeController?.sessionToken) {
            detachController()
            activeController = chosen
            chosen.registerCallback(controllerCallback, mainHandler)
        }
        lastPlaybackState = chosen.playbackState
        syncFromController(chosen)
    }

    private fun detachController() {
        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Exception) {
        }
        activeController = null
        lastPlaybackState = null
    }

    private fun syncFromNotificationSnapshot(snapshot: NotificationMediaSnapshot) {
        val previous = _nowPlaying.value
        val trackChanged = previous.title != snapshot.title || previous.artist != snapshot.artist

        _nowPlaying.update {
            it.copy(
                title = snapshot.title,
                artist = snapshot.artist,
                album = snapshot.album,
                isPlaying = snapshot.isPlaying,
                positionMs = 0L,
                durationMs = 0L,
                sourceLabel = snapshot.sourceLabel,
                packageName = snapshot.packageName,
                staticArtwork = snapshot.artwork,
                animatedArtworkPath = if (trackChanged) null else it.animatedArtworkPath,
                hasActiveSession = true
            )
        }

        if (trackChanged) {
            handleNewTrackForMotionCache(snapshot.title, snapshot.artist, snapshot.album)
        }
    }

    private fun syncFromController(controller: MediaController) {
        val metadata = controller.metadata
        val playback = controller.playbackState
        lastPlaybackState = playback

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Sin reproducción activa"
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: resolveSourceName(controller.packageName.orEmpty())
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        val isPlaying = playback?.state == PlaybackState.STATE_PLAYING
        val position = computeCurrentPositionMs(playback)
        val pkg = controller.packageName.orEmpty()
        val source = resolveSourceName(pkg)

        val previous = _nowPlaying.value
        val trackChanged = previous.title != title || previous.artist != artist

        _nowPlaying.update {
            it.copy(
                title = title,
                artist = artist,
                album = album,
                isPlaying = isPlaying,
                positionMs = position,
                durationMs = duration,
                sourceLabel = source,
                packageName = pkg,
                staticArtwork = bitmap,
                animatedArtworkPath = if (trackChanged) null else it.animatedArtworkPath,
                hasActiveSession = true
            )
        }

        if (trackChanged && title != "Sin reproducción activa") {
            handleNewTrackForMotionCache(title = title, artist = artist, album = album)
        }
    }

    private fun handleNewTrackForMotionCache(title: String, artist: String, album: String) {
        val trackKey = TrackCacheEntity.buildKey(artist, title)
        trackCacheObserverJob?.cancel()

        scope.launch {
            val existing = trackCacheDao.getByKey(trackKey)
            if (existing == null) {
                trackCacheDao.insertIfAbsent(
                    TrackCacheEntity(
                        trackKey = trackKey,
                        title = title,
                        artist = artist,
                        album = album,
                        status = TrackCacheStatus.PENDING,
                        localFilePath = null
                    )
                )
                MotionArtworkWorker.enqueueWifiOnlySync(context)
            } else if (existing.status == TrackCacheStatus.CACHED) {
                val path = existing.localFilePath
                if (path != null && File(path).exists()) {
                    _nowPlaying.update { it.copy(animatedArtworkPath = path) }
                } else {
                    trackCacheDao.updateStatus(trackKey, TrackCacheStatus.PENDING, null)
                    MotionArtworkWorker.enqueueWifiOnlySync(context)
                }
            } else if (existing.status == TrackCacheStatus.PENDING) {
                MotionArtworkWorker.enqueueWifiOnlySync(context)
            }
        }

        trackCacheObserverJob = scope.launch {
            trackCacheDao.observeByKey(trackKey).collect { entry ->
                val path = entry?.localFilePath
                val validFile = entry?.status == TrackCacheStatus.CACHED &&
                    !path.isNullOrBlank() &&
                    File(path).exists()
                _nowPlaying.update { current ->
                    if (TrackCacheEntity.buildKey(current.artist, current.title) == trackKey) {
                        current.copy(animatedArtworkPath = if (validFile) path else null)
                    } else {
                        current
                    }
                }
            }
        }
    }

    private fun startProgressTicker() {
        scope.launch {
            while (isActive) {
                delay(500L)
                val state = _nowPlaying.value
                if (!state.isPlaying) continue

                val controllerPlayback = lastPlaybackState
                if (activeController != null && controllerPlayback != null) {
                    val computed = computeCurrentPositionMs(controllerPlayback)
                    _nowPlaying.update { it.copy(positionMs = computed) }
                }
            }
        }
    }

    private fun computeCurrentPositionMs(playback: PlaybackState?): Long {
        if (playback == null) return 0L
        if (playback.state != PlaybackState.STATE_PLAYING) {
            return playback.position.coerceAtLeast(0L)
        }
        val elapsed = SystemClock.elapsedRealtime() - playback.lastPositionUpdateTime
        val speed = if (playback.playbackSpeed > 0f) playback.playbackSpeed else 1f
        return (playback.position + (elapsed * speed).toLong()).coerceAtLeast(0L)
    }

    private fun resolveSourceName(packageName: String): String {
        return when {
            packageName.contains("zlink", ignoreCase = true) -> "Android Auto / CarPlay"
            packageName.contains("projection.gearhead", ignoreCase = true) -> "Android Auto"
            packageName.contains("spotify", ignoreCase = true) -> "Spotify"
            packageName.contains("apple.android.music", ignoreCase = true) -> "Apple Music"
            packageName.contains("youtube.music", ignoreCase = true) -> "YouTube Music"
            packageName.contains("bitchord", ignoreCase = true) -> "BitChord"
            packageName.contains("poweramp", ignoreCase = true) -> "Poweramp"
            packageName.contains("bluetooth", ignoreCase = true) ||
                packageName.contains("btmusic", ignoreCase = true) ||
                packageName.startsWith("com.tw.bt", ignoreCase = true) -> "Bluetooth Audio"
            packageName.isBlank() -> "Conexión móvil"
            else -> try {
                val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
                context.packageManager.getApplicationLabel(appInfo).toString()
            } catch (_: Exception) {
                "Multimedia"
            }
        }
    }
}
