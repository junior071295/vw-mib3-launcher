package com.vw.mib3.launcher.data.media

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.vw.mib3.launcher.data.db.TrackCacheDao
import com.vw.mib3.launcher.data.db.TrackCacheEntity
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import com.vw.mib3.launcher.data.network.MotionArtworkFetcher
import com.vw.mib3.launcher.data.network.MotionArtworkResult
import com.vw.mib3.launcher.data.topway.TopwayCommandRepository
import com.vw.mib3.launcher.data.topway.TwUtilBridge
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
 * Priority-aware MediaSession, Topway Bluetooth ID3 (`SEND_ID3_INFO` + `TWUtil`), and ZLink repository
 * with offline-first Apple Music animated artwork caching:
 * - Saves every downloaded animated `.mp4` permanently to internal storage (`filesDir/motion_artwork`)
 *   and Room (`TrackCacheEntity = CACHED`) so offline playback works instantaneously without internet.
 * - Any track played while offline is stored in Room as `PENDING`.
 * - A live `ConnectivityManager.NetworkCallback` watching `TRANSPORT_WIFI` (plus WorkManager UNMETERED
 *   backup) immediately syncs ALL queued `PENDING` tracks the moment Wi-Fi connects!
 */
class MediaSessionRepository(
    private val context: Context,
    private val trackCacheDao: TrackCacheDao,
    private val commandRepository: TopwayCommandRepository
) {
    companion object {
        private const val TAG = "MediaSessionRepository"
        private const val BT_TW_HANDLER_NAME = "VwMib3BtId3"
        private const val BT_TW_MODULE_ID = 8
        private const val BT_TW_BAUD = 0x1c200 // 115200 — verified in com.tw.bt b.b.a.b.b.b.d.open()
        private const val BT_MSG_RETURN_MS = 0x0047
        private const val BT_MSG_RETURN_ID3 = 0xff03
        private const val MSG_SYS_MEDIA_TITLE = 0x9f00
        private const val MSG_AUDIO_SOURCE_SWITCH = 0x9e11
        private val BT_TW_CHANNELS = shortArrayOf(
            0x010b, 0x0112, 0x0201, 0x0203, 0x0301, 0x0510,
            0x9e08.toShort(), 0x9e1d.toShort(), 0x9f00.toShort()
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val btTwUtil = TwUtilBridge("VwBtTwUtil")
    private val mediaSessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    private val audioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val listenerComponent =
        ComponentName(context, MediaNotificationListener::class.java)
    private val motionFetcher = MotionArtworkFetcher(context)
    private val projectionReceiver = TopwayProjectionReceiver()

    private var activeController: MediaController? = null
    private var lastPlaybackState: PlaybackState? = null
    private var latestControllers: List<MediaController> = emptyList()
    private var latestNotificationMedia: NotificationMediaSnapshot? = null
    private var trackCacheObserverJob: Job? = null
    private var wifiBatchSyncJob: Job? = null
    private var systemSettingsPollJob: Job? = null
    private var isListening = false
    private var isReceiverRegistered = false
    private var isWifiCallbackRegistered = false

    private val _nowPlaying = MutableStateFlow(NowPlayingState())
    val nowPlaying: StateFlow<NowPlayingState> = _nowPlaying.asStateFlow()

    private val _mediaDebugSummary = MutableStateFlow("Media: sin sesiones activas")
    val mediaDebugSummary: StateFlow<String> = _mediaDebugSummary.asStateFlow()

    private val wifiNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.i(TAG, "Wi-Fi connected! Triggering immediate sync of all queued offline covers.")
            syncAllPendingTracksImmediatelyIfWifi()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                syncAllPendingTracksImmediatelyIfWifi()
            }
        }
    }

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

    private val btTwHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_SYS_MEDIA_TITLE -> {
                    // System-wide Topway title bus (verified in com.tw.bt & com.tw.carinfoservice):
                    // arg1 == 8 (Bluetooth Music) or 3 (Local Music), arg2 == 1/0 playState, obj == String title
                    if (msg.arg1 != 8 && msg.arg1 != 3) return
                    val title = (msg.obj as? String)?.trim().orEmpty()
                    if (title.isBlank()) return
                    val isPlaying = msg.arg2 != 0
                    val cur = ProjectionMediaBridge.notificationMedia.value
                    val sameTitle = cur != null && cur.title == title
                    val sourceLabel = if (msg.arg1 == 8) "Bluetooth Audio" else "Música Local"
                    ProjectionMediaBridge.update(
                        NotificationMediaSnapshot(
                            packageName = if (msg.arg1 == 8) "com.tw.bt" else "com.tw.music",
                            sourceLabel = sourceLabel,
                            title = title,
                            artist = if (sameTitle && !cur?.artist.isNullOrBlank()) cur!!.artist else sourceLabel,
                            album = if (sameTitle) cur?.album.orEmpty() else "",
                            artwork = if (sameTitle) cur?.artwork else null,
                            isPlaying = isPlaying,
                            prevIntent = null,
                            playPauseIntent = null,
                            nextIntent = null,
                            positionMs = if (sameTitle) cur?.positionMs ?: 0L else 0L,
                            durationMs = if (sameTitle) cur?.durationMs ?: 0L else 0L
                        )
                    )
                    ProjectionMediaBridge.updateDebug("TWUtil 0x9f00(src=${msg.arg1},play=$isPlaying): $title")
                }

                BT_MSG_RETURN_ID3 -> {
                    val pair = TwUtilBridge.extractTwObjectFields(msg.obj) ?: return
                    val title = pair.first?.toString()?.trim().orEmpty()
                    val artistAlbumRaw = pair.second?.toString()?.trim().orEmpty()
                    if (title.isBlank()) return
                    val sepIdx = artistAlbumRaw.lastIndexOf("-#")
                    val artist = if (sepIdx >= 0) artistAlbumRaw.substring(0, sepIdx).trim() else artistAlbumRaw
                    val album = if (sepIdx >= 0) artistAlbumRaw.substring(sepIdx + 2).trim() else ""
                    val cur = ProjectionMediaBridge.notificationMedia.value
                    val sameTrack = cur != null && cur.title == title && cur.artist == artist
                    ProjectionMediaBridge.update(
                        NotificationMediaSnapshot(
                            packageName = "com.tw.bt",
                            sourceLabel = "Bluetooth Audio",
                            title = title,
                            artist = artist.ifBlank { "Bluetooth Audio" },
                            album = album,
                            artwork = if (sameTrack) cur?.artwork else null,
                            isPlaying = commandRepository.state.value.btMusicPlaying ?: true,
                            prevIntent = null,
                            playPauseIntent = null,
                            nextIntent = null,
                            positionMs = if (sameTrack) cur?.positionMs ?: 0L else 0L,
                            durationMs = if (sameTrack) cur?.durationMs ?: 0L else 0L
                        )
                    )
                    ProjectionMediaBridge.updateDebug("TWUtil(8) ID3: $title - $artist")
                }

                BT_MSG_RETURN_MS -> {
                    val totalRaw = msg.arg2.toLong()
                    val curRaw = (msg.arg1 and 0x7FFFFFFF).toLong()
                    if (totalRaw <= 0L) return
                    val totalMs = if (totalRaw < 10_000L) totalRaw * 1000L else totalRaw
                    val curMs = if (curRaw < 10_000L && totalMs > 10_000L) curRaw * 1000L else curRaw
                    val cur = ProjectionMediaBridge.notificationMedia.value
                    if (cur != null) {
                        ProjectionMediaBridge.update(cur.copy(positionMs = curMs, durationMs = totalMs))
                    }
                }
            }
        }
    }

    init {
        observeProjectionBridge()
        registerWifiAutoSyncCallback()
        startProgressTicker()
        commandRepository.onBtPlayStateChanged = { isPlaying ->
            val cur = ProjectionMediaBridge.notificationMedia.value
            if (cur != null && cur.packageName == "com.tw.bt") {
                ProjectionMediaBridge.update(cur.copy(isPlaying = isPlaying))
            }
            _nowPlaying.update { state ->
                if (state.packageName == "com.tw.bt" || state.packageName.contains("zlink", true)) {
                    state.copy(isPlaying = isPlaying)
                } else {
                    state
                }
            }
        }
    }

    private fun observeProjectionBridge() {
        scope.launch {
            ProjectionMediaBridge.notificationMedia.collect { snapshot ->
                latestNotificationMedia = snapshot
                mainHandler.post { reEvaluateActiveSource() }
            }
        }
    }

    private fun registerWifiAutoSyncCallback() {
        if (isWifiCallbackRegistered) return
        val cm = connectivityManager ?: return
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(request, wifiNetworkCallback)
            isWifiCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register Wi-Fi NetworkCallback", e)
        }
    }

    fun start() {
        registerProjectionReceiver()
        if (!btTwUtil.isOpened && btTwUtil.open(BT_TW_CHANNELS, baudOrFlag = BT_TW_BAUD, moduleId = BT_TW_MODULE_ID)) {
            btTwUtil.addHandler(BT_TW_HANDLER_NAME, btTwHandler)
        }
        TopwayProjectionReceiver.requestZLinkHandshake(context)
        startTopwaySystemSettingsPoller()
        MediaNotificationListener.requestRebindIfPermitted(context)

        if (isOnWifiNow()) {
            syncAllPendingTracksImmediatelyIfWifi()
        }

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
            _mediaDebugSummary.value = "Media: falta permiso de Acceso a Notificaciones"
        } catch (e: Exception) {
            Log.e(TAG, "Unable to attach MediaSessionManager listener", e)
        }
    }

    fun stop() {
        systemSettingsPollJob?.cancel()
        btTwUtil.close(BT_TW_HANDLER_NAME)
        if (isListening) {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            } catch (_: Exception) {
            }
            isListening = false
        }
        unregisterProjectionReceiver()
        if (isWifiCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(wifiNetworkCallback)
            } catch (_: Exception) {
            }
            isWifiCallbackRegistered = false
        }
        detachController()
    }

    /** Switches Topway hardware audio back to Bluetooth Music (`0x9e11, 0xc0, 0x08`) & unlocks ID3. */
    fun activateBluetoothAudio() {
        if (btTwUtil.isOpened) {
            btTwUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x08)
        }
        commandRepository.btOpenMusic()
        TopwayProjectionReceiver.requestZLinkHandshake(context)
    }

    private fun startTopwaySystemSettingsPoller() {
        systemSettingsPollJob?.cancel()
        systemSettingsPollJob = scope.launch {
            var tick = 0
            while (isActive) {
                TopwayProjectionReceiver.pollTopwaySystemSettings(context)
                // Re-send GET_ID3_INFO every 6s so com.tw.bt keeps oz=true even after phone reconnect
                if (tick % 3 == 0) {
                    TopwayProjectionReceiver.requestZLinkHandshake(context)
                }
                tick++
                delay(2_000L)
            }
        }
    }

    private fun registerProjectionReceiver() {
        if (isReceiverRegistered) return
        try {
            val filter = TopwayProjectionReceiver.createIntentFilter()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(projectionReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(projectionReceiver, filter)
            }
            isReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering TopwayProjectionReceiver", e)
        }
    }

    private fun unregisterProjectionReceiver() {
        if (!isReceiverRegistered) return
        try {
            context.unregisterReceiver(projectionReceiver)
        } catch (_: Exception) {
        }
        isReceiverRegistered = false
    }

    fun refreshActiveSessions() {
        val manager = mediaSessionManager ?: return
        try {
            latestControllers = manager.getActiveSessions(listenerComponent)
            reEvaluateActiveSource()
        } catch (_: SecurityException) {
            _mediaDebugSummary.value = "Media: falta permiso de Acceso a Notificaciones"
        } catch (e: Exception) {
            Log.w(TAG, "Failed refreshing active media sessions", e)
        }
    }

    fun togglePlayPause() {
        val state = _nowPlaying.value
        val controller = activeController
        if (controller != null && hasActiveMetadata(controller)) {
            val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) controller.transportControls.pause()
            else controller.transportControls.play()
            return
        }
        val pi = latestNotificationMedia?.playPauseIntent
        if (pi != null) {
            try {
                pi.send()
                return
            } catch (_: Exception) {
            }
        }
        if (state.packageName == "com.tw.bt" || commandRepository.state.value.btConnected) {
            if (commandRepository.btPlayPause()) {
                _nowPlaying.update { it.copy(isPlaying = !it.isPlaying) }
                return
            }
        }
        val sentCmd = if (state.isPlaying) commandRepository.mediaPause() else commandRepository.mediaPlay()
        if (!sentCmd) {
            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
    }

    fun skipToNext() {
        val state = _nowPlaying.value
        val controller = activeController
        if (controller != null && hasActiveMetadata(controller)) {
            controller.transportControls.skipToNext()
            return
        }
        val pi = latestNotificationMedia?.nextIntent
        if (pi != null) {
            try {
                pi.send()
                return
            } catch (_: Exception) {
            }
        }
        if (state.packageName == "com.tw.bt" || commandRepository.state.value.btConnected) {
            if (commandRepository.btNext()) return
        }
        if (!commandRepository.mediaNext()) {
            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
    }

    fun skipToPrevious() {
        val state = _nowPlaying.value
        val controller = activeController
        if (controller != null && hasActiveMetadata(controller)) {
            controller.transportControls.skipToPrevious()
            return
        }
        val pi = latestNotificationMedia?.prevIntent
        if (pi != null) {
            try {
                pi.send()
                return
            } catch (_: Exception) {
            }
        }
        if (state.packageName == "com.tw.bt" || commandRepository.state.value.btConnected) {
            if (commandRepository.btPrevious()) return
        }
        if (!commandRepository.mediaPrevious()) {
            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        activeController?.transportControls?.seekTo(clamped)
        _nowPlaying.update { it.copy(positionMs = clamped) }
    }

    private fun dispatchUniversalMediaKey(keyCode: Int) {
        val am = audioManager ?: return
        val now = SystemClock.uptimeMillis()
        try {
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        } catch (e: Exception) {
            Log.w(TAG, "Failed dispatching media key $keyCode", e)
        }
    }

    private fun isProjectionPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return MediaNotificationListener.isProjectionPackage(pkg) ||
            pkg.contains("bluetooth", ignoreCase = true)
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

    private fun reEvaluateActiveSource() {
        val controllers = latestControllers
        val projectionNotif = latestNotificationMedia

        val sessionDetails = controllers.joinToString(", ") { c ->
            val st = c.playbackState?.state ?: -1
            val keys = c.metadata?.keySet()?.size ?: 0
            "${c.packageName}(st=$st,md=$keys)"
        }
        _mediaDebugSummary.value =
            "Sesiones(${controllers.size}): [$sessionDetails] | ID3/Bridge: ${projectionNotif?.title ?: "ninguno"}"

        val playingProjectionWithMeta = controllers.firstOrNull {
            isProjectionPackage(it.packageName) && isControllerPlaying(it) && hasActiveMetadata(it)
        }
        val anyConnectedProjection = controllers.firstOrNull {
            isProjectionPackage(it.packageName)
        }
        val playingLocal = controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && isControllerPlaying(it) && hasActiveMetadata(it)
        } ?: controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && isControllerPlaying(it)
        }
        val pausedProjectionWithMeta = controllers.firstOrNull {
            isProjectionPackage(it.packageName) && hasActiveMetadata(it)
        }
        val pausedLocal = controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && hasActiveMetadata(it)
        }

        // Priority 1: ZLink / Projection session that HAS real MediaMetadata
        if (playingProjectionWithMeta != null) {
            attachAndSyncController(playingProjectionWithMeta)
            return
        }

        // Priority 2: Live Topway Bluetooth / ZLink SEND_ID3_INFO or TWUtil ID3 metadata!
        // Note: On Topway TS10, ZLink often holds an empty MediaSession while `com.tw.bt` broadcasts
        // the real song title/artist via `com.unisound.intent.action.SEND_ID3_INFO`.
        if (projectionNotif != null && projectionNotif.isPlaying) {
            detachController()
            val labelOverride = if (anyConnectedProjection != null &&
                anyConnectedProjection.packageName.contains("zlink", true)
            ) {
                "Android Auto / CarPlay · BT"
            } else {
                projectionNotif.sourceLabel
            }
            syncFromNotificationSnapshot(projectionNotif.copy(sourceLabel = labelOverride))
            return
        }

        // Priority 3: Local Android music apps (Spotify, Apple Music, Poweramp, etc.)
        if (playingLocal != null) {
            attachAndSyncController(playingLocal)
            return
        }

        if (pausedProjectionWithMeta != null) {
            attachAndSyncController(pausedProjectionWithMeta)
            return
        }

        if (projectionNotif != null) {
            detachController()
            val labelOverride = if (anyConnectedProjection != null &&
                anyConnectedProjection.packageName.contains("zlink", true)
            ) {
                "Android Auto / CarPlay · BT"
            } else {
                projectionNotif.sourceLabel
            }
            syncFromNotificationSnapshot(projectionNotif.copy(sourceLabel = labelOverride))
            return
        }

        if (pausedLocal != null) {
            attachAndSyncController(pausedLocal)
            return
        }

        if (anyConnectedProjection != null) {
            attachAndSyncController(anyConnectedProjection)
            return
        }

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
                positionMs = if (snapshot.positionMs > 0L) snapshot.positionMs else if (trackChanged) 0L else it.positionMs,
                durationMs = if (snapshot.durationMs > 0L) snapshot.durationMs else if (trackChanged) 0L else it.durationMs,
                sourceLabel = snapshot.sourceLabel,
                packageName = snapshot.packageName,
                staticArtwork = snapshot.artwork ?: if (trackChanged) null else it.staticArtwork,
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

        val pkg = controller.packageName.orEmpty()
        val source = resolveSourceName(pkg)
        val isProj = isProjectionPackage(pkg)

        val rawTitle = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }
        val title = rawTitle ?: if (isProj) source else "Sin reproducción activa"

        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)?.takeIf { it.isNotBlank() }
            ?: if (isProj) "Conectado vía ZLink" else source

        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        val isPlaying = playback?.state == PlaybackState.STATE_PLAYING
        val position = computeCurrentPositionMs(playback)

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

        if (trackChanged && !rawTitle.isNullOrBlank()) {
            handleNewTrackForMotionCache(title = title, artist = artist, album = album)
        }
    }

    private fun isOnWifiNow(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNet = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNet) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * Downloads EVERY track stored as PENDING in Room immediately while Wi-Fi is active,
     * saving `.mp4` files permanently to internal storage for offline playback next time.
     */
    fun syncAllPendingTracksImmediatelyIfWifi() {
        if (!isOnWifiNow()) {
            MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = false)
            return
        }
        if (wifiBatchSyncJob?.isActive == true) return

        wifiBatchSyncJob = scope.launch {
            val pending = trackCacheDao.getPendingTracks()
            if (pending.isEmpty()) return@launch
            Log.i(TAG, "Syncing ${pending.size} pending animated covers immediately on Wi-Fi")

            for (track in pending) {
                if (!isActive || !isOnWifiNow()) {
                    MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                    break
                }
                when (val outcome = motionFetcher.fetchAndCache(track.trackKey, track.title, track.artist, track.album)) {
                    is MotionArtworkResult.Success -> {
                        trackCacheDao.updateStatus(track.trackKey, TrackCacheStatus.CACHED, outcome.localFilePath)
                    }
                    is MotionArtworkResult.Unavailable -> {
                        trackCacheDao.updateStatus(track.trackKey, TrackCacheStatus.UNAVAILABLE, null)
                    }
                    is MotionArtworkResult.TransientError -> {
                        // Keep PENDING in Room so next Wi-Fi session retries!
                        MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                    }
                }
            }
        }
    }

    private fun handleNewTrackForMotionCache(title: String, artist: String, album: String) {
        val trackKey = TrackCacheEntity.buildKey(artist, title)
        trackCacheObserverJob?.cancel()

        scope.launch {
            val existing = trackCacheDao.getByKey(trackKey)
            val needsFetch = when {
                existing == null -> {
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
                    true
                }
                existing.status == TrackCacheStatus.CACHED -> {
                    val path = existing.localFilePath
                    if (!path.isNullOrBlank() && File(path).exists()) {
                        // Works 100% OFFLINE straight from permanent internal cache!
                        _nowPlaying.update { it.copy(animatedArtworkPath = path) }
                        false
                    } else {
                        trackCacheDao.updateStatus(trackKey, TrackCacheStatus.PENDING, null)
                        true
                    }
                }
                existing.status == TrackCacheStatus.PENDING -> true
                else -> false
            }

            if (needsFetch) {
                if (isOnWifiNow()) {
                    syncAllPendingTracksImmediatelyIfWifi()
                } else {
                    // Offline / cellular: stay PENDING in Room database + schedule Wi-Fi WorkManager
                    MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                }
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
            packageName.contains("carlink", ignoreCase = true) ||
                packageName.contains("speedplay", ignoreCase = true) -> "Android Auto / CarPlay"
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
