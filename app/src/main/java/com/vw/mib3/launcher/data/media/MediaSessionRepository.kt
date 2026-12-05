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
import com.vw.mib3.launcher.data.navigation.NavigationNotificationListenerService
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
 * Connects to Android MediaSessionManager to read track metadata, artwork, playback progress,
 * and dispatch transport controls (Previous, Play/Pause, Next).
 * Automatically checks Room cache for animated MP4 covers and queues Wi-Fi-only WorkManager syncs.
 */
class MediaSessionRepository(
    private val context: Context,
    private val trackCacheDao: TrackCacheDao
) {
    companion object {
        private const val TAG = "MediaSessionRepository"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaSessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    private val listenerComponent =
        ComponentName(context, NavigationNotificationListenerService::class.java)

    private var activeController: MediaController? = null
    private var lastPlaybackState: PlaybackState? = null
    private var trackCacheObserverJob: Job? = null
    private var isListening = false

    private val _nowPlaying = MutableStateFlow(NowPlayingState())
    val nowPlaying: StateFlow<NowPlayingState> = _nowPlaying.asStateFlow()

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            syncFromController(activeController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            lastPlaybackState = state
            syncFromController(activeController)
        }

        override fun onSessionDestroyed() {
            refreshActiveSessions()
        }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            selectController(controllers.orEmpty())
        }

    init {
        startProgressTicker()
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
            val controllers = manager.getActiveSessions(listenerComponent)
            selectController(controllers)
        } catch (_: SecurityException) {
            // Permission not enabled yet; keep fallback state
        } catch (e: Exception) {
            Log.w(TAG, "Failed refreshing active media sessions", e)
        }
    }

    fun togglePlayPause() {
        val controller = activeController
        if (controller != null) {
            val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) {
                controller.transportControls.pause()
            } else {
                controller.transportControls.play()
            }
        } else {
            // Local demo fallback toggle when no external session is active
            _nowPlaying.update { it.copy(isPlaying = !it.isPlaying) }
        }
    }

    fun skipToNext() {
        val controller = activeController
        if (controller != null) {
            controller.transportControls.skipToNext()
        } else {
            _nowPlaying.update { it.copy(positionMs = 0L) }
        }
    }

    fun skipToPrevious() {
        val controller = activeController
        if (controller != null) {
            controller.transportControls.skipToPrevious()
        } else {
            _nowPlaying.update { it.copy(positionMs = 0L) }
        }
    }

    private fun selectController(controllers: List<MediaController>) {
        val chosen = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull {
            it.metadata != null
        } ?: controllers.firstOrNull()

        if (chosen?.sessionToken == activeController?.sessionToken && chosen != null) {
            syncFromController(chosen)
            return
        }

        detachController()
        activeController = chosen
        if (chosen != null) {
            chosen.registerCallback(controllerCallback, mainHandler)
            lastPlaybackState = chosen.playbackState
            syncFromController(chosen)
        } else {
            _nowPlaying.update { it.copy(hasActiveSession = false, isPlaying = false) }
        }
    }

    private fun detachController() {
        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Exception) {
        }
        activeController = null
        lastPlaybackState = null
    }

    private fun syncFromController(controller: MediaController?) {
        if (controller == null) return
        val metadata = controller.metadata
        val playback = controller.playbackState
        lastPlaybackState = playback

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Sin reproducción activa"
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: "Conecte Bluetooth o app de música"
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
                    // File was evicted; re-queue for next Wi-Fi session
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
                } else if (state.durationMs > 0L) {
                    val nextPos = (state.positionMs + 500L) % state.durationMs
                    _nowPlaying.update { it.copy(positionMs = nextPos) }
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
            packageName.contains("spotify", ignoreCase = true) -> "Spotify"
            packageName.contains("apple.android.music", ignoreCase = true) -> "Apple Music"
            packageName.contains("youtube.music", ignoreCase = true) -> "YouTube Music"
            packageName.contains("zlink", ignoreCase = true) -> "ZLink / CarPlay"
            packageName.contains("bluetooth", ignoreCase = true) ||
                packageName.contains("btmusic", ignoreCase = true) ||
                packageName.contains("tw.bt", ignoreCase = true) -> "Bluetooth Audio"
            packageName.contains("radio", ignoreCase = true) -> "Radio FM"
            packageName.contains("poweramp", ignoreCase = true) -> "Poweramp"
            packageName.isBlank() -> "Bluetooth Audio"
            else -> try {
                val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
                context.packageManager.getApplicationLabel(appInfo).toString()
            } catch (_: Exception) {
                "Multimedia"
            }
        }
    }
}
