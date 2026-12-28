package com.vw.mib3.launcher.data.media

import android.content.ComponentName
import android.content.Context
import android.graphics.BitmapFactory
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
 * Priority-aware MediaSession, Topway Bluetooth ID3 (`SEND_ID3_INFO` + passive `TWUtil 0x9f00`),
 * and ZLink repository with permanent offline-first Apple Music animated + static HD artwork caching:
 * - Never opens a competing `TWUtil(8, 0x1c200)` handle against `com.tw.bt`, preventing AVRCP stalls!
 * - Polls `com.unisound.intent.action.GET_ID3_INFO` every 1.5s + immediate burst after skip/play
 *   or `0x9f00` title changes for crisp Bluetooth & ZLink track updates.
 * - Saves BOTH animated `.mp4` (`filesDir/motion_artwork`) AND 600x600 static `.jpg` fallback
 *   (`filesDir/static_artwork`) permanently on device for instant offline display.
 * - Works on home Wi-Fi, phone Wi-Fi hotspots (even metered), and 4G SIM head units, while queuing
 *   all offline tracks as `PENDING` in Room to auto-sync the moment internet returns.
 */
class MediaSessionRepository(
    private val context: Context,
    private val trackCacheDao: TrackCacheDao,
    private val commandRepository: TopwayCommandRepository
) {
    companion object {
        private const val TAG = "MediaSessionRepository"
        private const val SYS_MEDIA_HANDLER_NAME = "VwMib3SysMedia"
        private const val MSG_SOURCE = 0x0301
        private const val MSG_SYS_MEDIA_TITLE = 0x9f00
        private const val MSG_AUDIO_SOURCE_SWITCH = 0x9e11

        // Passive system-wide media title + audio source bus ONLY (identical to com.tw.carinfoservice;
        // does NOT touch moduleId=8 / 115200 baud so com.tw.bt keeps clean uninterrupted AVRCP!).
        private val PASSIVE_MEDIA_CHANNELS = shortArrayOf(
            0x0301,
            0x9f00.toShort()
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val passiveTwUtil = TwUtilBridge("VwSysMediaTwUtil")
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
    private var batchSyncJob: Job? = null
    private var currentTrackFetchJob: Job? = null
    private var systemSettingsPollJob: Job? = null
    private val lastMediaPrefs =
        context.getSharedPreferences("vw_mib3_last_media", Context.MODE_PRIVATE)
    private var lastArtworkTrackKey: String? = null
    private var lastActiveLocalPackage: String? = null
    private var lastSuppressedBtTitle: String? = null
    private var isListening = false
    private var isReceiverRegistered = false
    private var isNetworkCallbackRegistered = false

    private val _nowPlaying = MutableStateFlow(NowPlayingState())
    val nowPlaying: StateFlow<NowPlayingState> = _nowPlaying.asStateFlow()

    private val _mediaDebugSummary = MutableStateFlow("Media: sin sesiones activas")
    val mediaDebugSummary: StateFlow<String> = _mediaDebugSummary.asStateFlow()

    private val internetNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.i(TAG, "Internet connected! Triggering immediate sync of all queued offline covers.")
            syncAllPendingTracksImmediatelyIfOnline()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                syncAllPendingTracksImmediatelyIfOnline()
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

    private val passiveTwHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == MSG_SOURCE) {
                if (msg.arg1 == 8) {
                    // MCU explicitly switched hardware audio to Bluetooth: allow BT to take over!
                    lastActiveLocalPackage = null
                    lastSuppressedBtTitle = null
                    persistLastMediaPackage("com.tw.bt")
                    reEvaluateActiveSource()
                } else {
                    // MCU switched away from Bluetooth Audio: mark stale BT snapshot paused
                    val cur = ProjectionMediaBridge.notificationMedia.value
                    if (cur != null && cur.packageName == "com.tw.bt" && cur.isPlaying) {
                        ProjectionMediaBridge.update(cur.copy(isPlaying = false))
                    }
                }
                return
            }
            if (msg.what != MSG_SYS_MEDIA_TITLE) return
            // System-wide Topway title bus (verified in com.tw.bt & com.tw.carinfoservice):
            // arg1 == 8 (Bluetooth Music) or 3 (Local Music), arg2 == 1/0 playState, obj == String title
            if (msg.arg1 != 8 && msg.arg1 != 3) return
            val title = (msg.obj as? String)?.trim().orEmpty()
            if (title.isBlank()) return
            val isPlaying = msg.arg2 != 0
            val cur = ProjectionMediaBridge.notificationMedia.value
            val sameTitle = cur != null && cur.title.equals(title, ignoreCase = true)
            val sourceLabel = if (msg.arg1 == 8) "Bluetooth Audio" else "Música Local"
            val preservedArtist = if (sameTitle && cur != null && !TrackCacheEntity.isPlaceholderArtist(cur.artist)) {
                cur.artist
            } else {
                sourceLabel
            }
            ProjectionMediaBridge.update(
                NotificationMediaSnapshot(
                    packageName = if (msg.arg1 == 8) "com.tw.bt" else "com.tw.music",
                    sourceLabel = sourceLabel,
                    title = title,
                    artist = preservedArtist,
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
            // Immediately ask com.tw.bt for full SEND_ID3_INFO (artist + progress + duration)
            if (msg.arg1 == 8 && (!sameTitle || TrackCacheEntity.isPlaceholderArtist(preservedArtist))) {
                triggerFastBtId3Burst()
            }
        }
    }

    init {
        restorePersistedMediaState()
        observeProjectionBridge()
        registerInternetAutoSyncCallback()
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
            triggerFastBtId3Burst()
        }
    }

    private fun restorePersistedMediaState() {
        val savedPkg = lastMediaPrefs.getString("last_pkg", "")?.trim().orEmpty()
        val savedLabel = lastMediaPrefs.getString("last_label", "")?.trim().orEmpty()
        val savedTitle = lastMediaPrefs.getString("last_title", "")?.trim().orEmpty()
        val savedArtist = lastMediaPrefs.getString("last_artist", "")?.trim().orEmpty()
        val savedAlbum = lastMediaPrefs.getString("last_album", "")?.trim().orEmpty()
        if (savedPkg.isNotBlank() && savedPkg != "com.tw.bt" && !isProjectionPackage(savedPkg)) {
            lastActiveLocalPackage = savedPkg
        }
        if (savedPkg.isNotBlank() && savedTitle.isNotBlank()) {
            _nowPlaying.update {
                it.copy(
                    title = savedTitle,
                    artist = savedArtist.ifBlank { savedLabel },
                    album = savedAlbum,
                    isPlaying = false,
                    sourceLabel = savedLabel.ifBlank { resolveSourceName(savedPkg) },
                    packageName = savedPkg,
                    hasActiveSession = true
                )
            }
            handleNewTrackForArtworkCache(savedTitle, savedArtist, savedAlbum)
        }
    }

    private fun persistLastMediaPackage(pkg: String) {
        if (pkg.isBlank()) return
        lastMediaPrefs.edit().putString("last_pkg", pkg).apply()
    }

    private fun persistLastMediaSnapshot(pkg: String, label: String, title: String, artist: String, album: String) {
        if (pkg.isBlank() || title.isBlank()) return
        lastMediaPrefs.edit()
            .putString("last_pkg", pkg)
            .putString("last_label", label)
            .putString("last_title", title)
            .putString("last_artist", artist)
            .putString("last_album", album)
            .apply()
    }

    private fun observeProjectionBridge() {
        scope.launch {
            ProjectionMediaBridge.notificationMedia.collect { snapshot ->
                latestNotificationMedia = snapshot
                mainHandler.post { reEvaluateActiveSource() }
            }
        }
    }

    private fun registerInternetAutoSyncCallback() {
        if (isNetworkCallbackRegistered) return
        val cm = connectivityManager ?: return
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, internetNetworkCallback)
            isNetworkCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register Internet NetworkCallback", e)
        }
    }

    fun start() {
        registerProjectionReceiver()
        if (!passiveTwUtil.isOpened && passiveTwUtil.open(PASSIVE_MEDIA_CHANNELS)) {
            passiveTwUtil.addHandler(SYS_MEDIA_HANDLER_NAME, passiveTwHandler)
        }
        TopwayProjectionReceiver.requestZLinkHandshake(context)
        startTopwaySystemSettingsPoller()
        MediaNotificationListener.requestRebindIfPermitted(context)

        if (hasInternetNow()) {
            syncAllPendingTracksImmediatelyIfOnline()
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
        passiveTwUtil.close(SYS_MEDIA_HANDLER_NAME)
        if (isListening) {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            } catch (_: Exception) {
            }
            isListening = false
        }
        unregisterProjectionReceiver()
        if (isNetworkCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(internetNetworkCallback)
            } catch (_: Exception) {
            }
            isNetworkCallbackRegistered = false
        }
        detachController()
    }

    /**
     * Resumes the last active media source (Spotify, YT Music, Apple Music, Poweramp, etc.)
     * instead of blindly forcing Bluetooth! Used when switching from Radio -> MEDIA and on
     * boot / ACC ON / screen-on wake.
     */
    fun resumeLastMediaSource(delayMs: Long = 0L, onlyIfNotPlaying: Boolean = false) {
        val action = Runnable {
            if (onlyIfNotPlaying && _nowPlaying.value.isPlaying) return@Runnable

            val preferredPkg = lastActiveLocalPackage
                ?: lastMediaPrefs.getString("last_pkg", "")?.trim().orEmpty().takeIf { it.isNotBlank() }

            // 1. If the last source was a local Android streaming app (Spotify, YT Music, Poweramp...)
            if (!preferredPkg.isNullOrBlank() && preferredPkg != "com.tw.bt" && !isProjectionPackage(preferredPkg)) {
                val matchingController = latestControllers.firstOrNull { it.packageName == preferredPkg }
                    ?: activeController?.takeIf { it.packageName == preferredPkg }
                if (matchingController != null) {
                    if (!isControllerPlaying(matchingController)) {
                        matchingController.transportControls.play()
                    }
                    attachAndSyncController(matchingController)
                    return@Runnable
                }
                // App process not alive yet (e.g. right after reboot): wake & resume with 3-stage fallback!
                wakeAndPlayPackage(preferredPkg, allowBriefLaunchFallback = true)
                return@Runnable
            }

            // 2. Otherwise, if last source was Bluetooth (or none yet), resume Bluetooth audio
            activateBluetoothAudio()
            if (!_nowPlaying.value.isPlaying) {
                mainHandler.postDelayed({
                    if (!_nowPlaying.value.isPlaying) {
                        commandRepository.btPlayPause()
                        triggerFastBtId3Burst()
                    }
                }, 400L)
            }
        }
        if (delayMs > 0L) {
            mainHandler.postDelayed(action, delayMs)
        } else {
            mainHandler.post(action)
        }
    }

    /**
     * 3-stage cold-boot playback resume for Android streaming apps (Spotify, YT Music, Metrolist, etc.):
     * 1. Silent wake: targeted `ACTION_MEDIA_BUTTON` (`KEYCODE_MEDIA_PLAY`) to the app's MediaButtonReceiver.
     * 2. Session check (+900 ms): if its `MediaController` appeared, call `transportControls.play()`.
     * 3. Guaranteed cold-boot fallback (+1,800 ms): if the app's process was completely dead after reboot
     *    and ignored the broadcast, launch it briefly so Android initializes its MediaSession, send Play,
     *    and automatically return to VW MIB3 Launcher!
     */
    private fun wakeAndPlayPackage(packageName: String, allowBriefLaunchFallback: Boolean) {
        sendTargetedMediaPlayToPackage(packageName)

        // Stage 2: Check if the app's MediaSession woke up silently
        mainHandler.postDelayed({
            refreshActiveSessions()
            val ctrl = latestControllers.firstOrNull { it.packageName == packageName }
                ?: activeController?.takeIf { it.packageName == packageName }
            if (ctrl != null) {
                if (!isControllerPlaying(ctrl)) {
                    ctrl.transportControls.play()
                }
                attachAndSyncController(ctrl)
                return@postDelayed
            }

            // Stage 3: Process is still dead after cold boot -> brief launch + Play + return to Launcher
            if (!allowBriefLaunchFallback || _nowPlaying.value.isPlaying) return@postDelayed
            try {
                val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                if (launchIntent != null) {
                    launchIntent.addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                    context.startActivity(launchIntent)
                    Log.i(TAG, "Cold-boot waking $packageName briefly to start playback")

                    // Wait for player Activity/Service to register its MediaSession, then hit Play
                    mainHandler.postDelayed({
                        refreshActiveSessions()
                        val wokenCtrl = latestControllers.firstOrNull { it.packageName == packageName }
                            ?: activeController?.takeIf { it.packageName == packageName }
                        if (wokenCtrl != null) {
                            if (!isControllerPlaying(wokenCtrl)) {
                                wokenCtrl.transportControls.play()
                            }
                            attachAndSyncController(wokenCtrl)
                        } else {
                            sendTargetedMediaPlayToPackage(packageName)
                            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                        }

                        // Second safety Play nudge + bring VW MIB3 Launcher back to the foreground
                        mainHandler.postDelayed({
                            refreshActiveSessions()
                            val c2 = latestControllers.firstOrNull { it.packageName == packageName }
                            if (c2 != null && !isControllerPlaying(c2)) {
                                c2.transportControls.play()
                            }
                            val homeIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                                addFlags(
                                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                        android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                        android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                                )
                            }
                            if (homeIntent != null) {
                                runCatching { context.startActivity(homeIntent) }
                            }
                        }, 650L)
                    }, 1_400L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cold-boot launch fallback failed for $packageName", e)
            }
        }, 950L)
    }

    private fun sendTargetedMediaPlayToPackage(packageName: String) {
        val now = SystemClock.uptimeMillis()
        try {
            val downIntent = android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON).apply {
                setPackage(packageName)
                putExtra(
                    android.content.Intent.EXTRA_KEY_EVENT,
                    KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
                )
            }
            val upIntent = android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON).apply {
                setPackage(packageName)
                putExtra(
                    android.content.Intent.EXTRA_KEY_EVENT,
                    KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
                )
            }
            val receivers = context.packageManager.queryBroadcastReceivers(downIntent, 0)
            if (!receivers.isNullOrEmpty()) {
                val ri = receivers.first().activityInfo
                val comp = ComponentName(ri.packageName, ri.name)
                downIntent.component = comp
                upIntent.component = comp
                context.sendBroadcast(downIntent)
                context.sendBroadcast(upIntent)
                Log.i(TAG, "Sent targeted KEYCODE_MEDIA_PLAY to $packageName (${ri.name})")
                return
            }
        } catch (e: Exception) {
            Log.w(TAG, "Targeted media play broadcast failed for $packageName", e)
        }
        dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
    }

    /** Switches Topway hardware audio back to Bluetooth Music (`0x9e11, 0xc0, 0x08`) & unlocks ID3. */
    fun activateBluetoothAudio() {
        lastActiveLocalPackage = null
        lastSuppressedBtTitle = null
        persistLastMediaPackage("com.tw.bt")
        if (passiveTwUtil.isOpened) {
            passiveTwUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x08)
        }
        commandRepository.btOpenMusic()
        TopwayProjectionReceiver.requestZLinkHandshake(context)
        triggerFastBtId3Burst()
    }

    private fun triggerFastBtId3Burst() {
        TopwayProjectionReceiver.requestBtId3Only(context)
        mainHandler.postDelayed({ TopwayProjectionReceiver.requestBtId3Only(context) }, 260L)
        mainHandler.postDelayed({ TopwayProjectionReceiver.requestBtId3Only(context) }, 850L)
        mainHandler.postDelayed({ TopwayProjectionReceiver.requestBtId3Only(context) }, 1700L)
    }

    private fun startTopwaySystemSettingsPoller() {
        systemSettingsPollJob?.cancel()
        systemSettingsPollJob = scope.launch {
            var tick = 0
            while (isActive) {
                // Only poll com.tw.bt ID3 when a local streaming app (Spotify, YT Music, etc.) is NOT the active source
                if (lastActiveLocalPackage == null) {
                    TopwayProjectionReceiver.pollTopwaySystemSettings(context)
                    if (tick % 6 == 0) {
                        TopwayProjectionReceiver.requestZLinkHandshake(context)
                    } else {
                        TopwayProjectionReceiver.requestBtId3Only(context)
                    }
                }
                tick++
                delay(1_500L)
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
        val stickyPkg = lastActiveLocalPackage
            ?: lastMediaPrefs.getString("last_pkg", "")?.trim()?.takeIf {
                it.isNotBlank() && it != "com.tw.bt" && !isProjectionPackage(it)
            }
        if (!stickyPkg.isNullOrBlank()) {
            wakeAndPlayPackage(stickyPkg, allowBriefLaunchFallback = true)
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
                triggerFastBtId3Burst()
                return
            }
        }
        val sentCmd = if (state.isPlaying) commandRepository.mediaPause() else commandRepository.mediaPlay()
        if (!sentCmd) {
            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        triggerFastBtId3Burst()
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
            if (commandRepository.btNext()) {
                triggerFastBtId3Burst()
                return
            }
        }
        if (!commandRepository.mediaNext()) {
            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        triggerFastBtId3Burst()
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
            if (commandRepository.btPrevious()) {
                triggerFastBtId3Burst()
                return
            }
        }
        if (!commandRepository.mediaPrevious()) {
            dispatchUniversalMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        triggerFastBtId3Burst()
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
        return when (controller.playbackState?.state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING -> true
            else -> false
        }
    }

    private fun reEvaluateActiveSource() {
        val controllers = latestControllers.filterNot { it.packageName == context.packageName }
        val projectionNotif = latestNotificationMedia

        val sessionDetails = controllers.joinToString(", ") { c ->
            val st = c.playbackState?.state ?: -1
            val keys = c.metadata?.keySet()?.size ?: 0
            "${c.packageName}(st=$st,md=$keys)"
        }
        _mediaDebugSummary.value =
            "Sesiones(${controllers.size}): [$sessionDetails] | ID3/Bridge: ${projectionNotif?.title ?: "ninguno"} (${projectionNotif?.artist ?: "-"})"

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
        val stickyLocalController = lastActiveLocalPackage?.let { stickyPkg ->
            controllers.firstOrNull { it.packageName == stickyPkg }
        }
        val pausedProjectionWithMeta = controllers.firstOrNull {
            isProjectionPackage(it.packageName) && hasActiveMetadata(it)
        }
        val pausedLocal = controllers.firstOrNull {
            !isProjectionPackage(it.packageName) && hasActiveMetadata(it)
        }

        // Priority 1: ZLink / Projection session that HAS real MediaMetadata
        if (playingProjectionWithMeta != null) {
            lastActiveLocalPackage = null
            attachAndSyncController(playingProjectionWithMeta)
            return
        }

        // Priority 2: Actively playing (or buffering/skipping) local Android streaming app
        // (Spotify, YT Music, Apple Music, Poweramp, etc.) — remembers this app as sticky!
        if (playingLocal != null) {
            lastActiveLocalPackage = playingLocal.packageName
            val curBt = ProjectionMediaBridge.notificationMedia.value
            if (curBt != null && curBt.packageName == "com.tw.bt") {
                lastSuppressedBtTitle = curBt.title
                if (curBt.isPlaying) {
                    ProjectionMediaBridge.update(curBt.copy(isPlaying = false))
                }
            }
            attachAndSyncController(playingLocal)
            return
        }

        // Check whether Bluetooth/Bridge actually started a GENUINELY NEW stream/track
        val isGenuineNewBtStream = projectionNotif != null && projectionNotif.isPlaying && (
            lastActiveLocalPackage == null ||
                (!lastSuppressedBtTitle.isNullOrBlank() &&
                    !projectionNotif.title.equals(lastSuppressedBtTitle, ignoreCase = true))
            )

        // Priority 3: Sticky last-active local app (stays attached when paused or transitioning tracks
        // so Bluetooth never hijacks Now Playing mid-skip!)
        if (stickyLocalController != null && !isGenuineNewBtStream) {
            attachAndSyncController(stickyLocalController)
            return
        }

        // Priority 4: Live Topway Bluetooth / ZLink SEND_ID3_INFO or 0x9f00 metadata!
        if (projectionNotif != null && projectionNotif.isPlaying) {
            lastActiveLocalPackage = null
            lastSuppressedBtTitle = null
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

        if (pausedProjectionWithMeta != null) {
            attachAndSyncController(pausedProjectionWithMeta)
            return
        }

        if (pausedLocal != null) {
            attachAndSyncController(pausedLocal)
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

        if (anyConnectedProjection != null) {
            attachAndSyncController(anyConnectedProjection)
            return
        }

        detachController()
        // If we have a persisted last-played local app right after reboot, keep it visible until a live session appears!
        if (lastActiveLocalPackage == null) {
            lastArtworkTrackKey = null
            _nowPlaying.value = NowPlayingState()
        } else {
            _nowPlaying.update { it.copy(isPlaying = false) }
        }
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
        val newKey = TrackCacheEntity.buildKey(snapshot.artist, snapshot.title)
        val prevKey = TrackCacheEntity.buildKey(previous.artist, previous.title)
        val trackChanged = newKey != prevKey || lastArtworkTrackKey != newKey
        val titleChanged = !previous.title.equals(snapshot.title, ignoreCase = true)

        _nowPlaying.update {
            it.copy(
                title = snapshot.title,
                artist = snapshot.artist,
                album = snapshot.album,
                isPlaying = snapshot.isPlaying,
                positionMs = if (snapshot.positionMs > 0L) snapshot.positionMs else if (titleChanged) 0L else it.positionMs,
                durationMs = if (snapshot.durationMs > 0L) snapshot.durationMs else if (titleChanged) 0L else it.durationMs,
                sourceLabel = snapshot.sourceLabel,
                packageName = snapshot.packageName,
                // Keep existing decoded cover if only artist upgraded on the same title until new cover arrives
                staticArtwork = snapshot.artwork ?: if (titleChanged) null else it.staticArtwork,
                animatedArtworkPath = if (titleChanged) null else it.animatedArtworkPath,
                hasActiveSession = true
            )
        }

        if (snapshot.isPlaying && snapshot.title.isNotBlank()) {
            persistLastMediaSnapshot(
                pkg = snapshot.packageName,
                label = snapshot.sourceLabel,
                title = snapshot.title,
                artist = snapshot.artist,
                album = snapshot.album
            )
        }

        if (trackChanged && snapshot.title.isNotBlank()) {
            lastArtworkTrackKey = newKey
            handleNewTrackForArtworkCache(snapshot.title, snapshot.artist, snapshot.album)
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
        val newKey = TrackCacheEntity.buildKey(artist, title)
        val prevKey = TrackCacheEntity.buildKey(previous.artist, previous.title)
        val trackChanged = newKey != prevKey || lastArtworkTrackKey != newKey
        val titleChanged = !previous.title.equals(title, ignoreCase = true)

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
                staticArtwork = bitmap ?: if (titleChanged) null else it.staticArtwork,
                animatedArtworkPath = if (titleChanged) null else it.animatedArtworkPath,
                hasActiveSession = true
            )
        }

        if ((isPlaying || isControllerPlaying(controller)) && !rawTitle.isNullOrBlank()) {
            persistLastMediaSnapshot(
                pkg = pkg,
                label = source,
                title = title,
                artist = artist,
                album = album
            )
        }

        if (trackChanged && !rawTitle.isNullOrBlank()) {
            lastArtworkTrackKey = newKey
            handleNewTrackForArtworkCache(title = title, artist = artist, album = album)
        }
    }

    /**
     * Checks active internet connectivity across Wi-Fi, phone hotspots (even metered), Ethernet,
     * and 4G SIM head units so artwork downloads work reliably in-car and queue offline when disconnected.
     */
    private fun hasInternetNow(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNet = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNet) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Downloads EVERY track stored as PENDING in Room immediately while online, saving BOTH
     * animated `.mp4` and 600x600 static `.jpg` fallback covers permanently for offline reuse.
     */
    fun syncAllPendingTracksImmediatelyIfOnline() {
        if (!hasInternetNow()) {
            MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = false)
            return
        }
        if (batchSyncJob?.isActive == true) return

        batchSyncJob = scope.launch {
            val pending = trackCacheDao.getPendingTracks()
            if (pending.isEmpty()) return@launch
            Log.i(TAG, "Syncing ${pending.size} pending Apple Music covers immediately")

            for (track in pending) {
                if (!isActive || !hasInternetNow()) {
                    MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                    break
                }
                fetchAndPersistSingleTrack(track)
            }
        }
    }

    private suspend fun fetchAndPersistSingleTrack(track: TrackCacheEntity) {
        val outcome = motionFetcher.fetchAndCache(track.trackKey, track.title, track.artist, track.album)
        if (outcome is MotionArtworkResult.TransientError) {
            // Keep PENDING in Room so next online session retries!
            MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
        } else {
            MotionArtworkFetcher.persistAndIndexAlbum(trackCacheDao, track.trackKey, outcome)
        }
    }

    private fun handleNewTrackForArtworkCache(title: String, artist: String, album: String) {
        val effectiveArtist = if (TrackCacheEntity.isPlaceholderArtist(artist)) "" else artist.trim()
        val trackKey = TrackCacheEntity.buildKey(effectiveArtist, title)
        trackCacheObserverJob?.cancel()
        currentTrackFetchJob?.cancel()

        currentTrackFetchJob = scope.launch {
            val existing = trackCacheDao.getByKey(trackKey)
            val existingMp4 = existing?.localFilePath?.takeIf {
                existing.status == TrackCacheStatus.CACHED && it.isNotBlank() && File(it).exists()
            }
            val existingJpg = existing?.staticCoverLocalPath?.takeIf {
                it.isNotBlank() && File(it).exists()
            }

            if (existingMp4 != null || existingJpg != null) {
                // Exact hit in permanent offline cache!
                applyCachedArtworkToState(trackKey, existingMp4, existingJpg)
                return@launch
            }

            // Cross-source offline fuzzy match!
            // Matches tracks downloaded while on Spotify (e.g. "Bad Bunny, Feid") when played offline
            // over Bluetooth/ZLink (e.g. "Bad Bunny" or "Bluetooth Audio" or "(feat. ...)").
            val allCached = trackCacheDao.getAllCachedTracks()
            val fuzzyMatch = TrackCacheEntity.findBestOfflineMatch(
                title = title,
                artist = effectiveArtist,
                album = album,
                cachedEntries = allCached
            )
            if (fuzzyMatch != null) {
                val matchedMp4 = fuzzyMatch.localFilePath?.takeIf {
                    fuzzyMatch.status == TrackCacheStatus.CACHED && it.isNotBlank() && File(it).exists()
                }
                val matchedJpg = fuzzyMatch.staticCoverLocalPath?.takeIf {
                    it.isNotBlank() && File(it).exists()
                }
                if (matchedMp4 != null || matchedJpg != null) {
                    Log.i(TAG, "Offline fuzzy cache HIT: '$effectiveArtist - $title' -> '${fuzzyMatch.artist} - ${fuzzyMatch.title}'")
                    applyCachedArtworkToState(trackKey, matchedMp4, matchedJpg)
                    // Save direct alias under current trackKey so next lookup is instant O(1)
                    trackCacheDao.upsert(
                        TrackCacheEntity(
                            trackKey = trackKey,
                            title = title.trim(),
                            artist = effectiveArtist,
                            album = album.trim(),
                            status = if (matchedMp4 != null) TrackCacheStatus.CACHED else TrackCacheStatus.STATIC_ONLY,
                            localFilePath = matchedMp4,
                            staticCoverLocalPath = matchedJpg
                        )
                    )
                    return@launch
                }
            }

            val needsFetch = when {
                existing == null -> {
                    trackCacheDao.insertIfAbsent(
                        TrackCacheEntity(
                            trackKey = trackKey,
                            title = title.trim(),
                            artist = effectiveArtist,
                            album = album.trim(),
                            status = TrackCacheStatus.PENDING,
                            localFilePath = null,
                            staticCoverLocalPath = null
                        )
                    )
                    true
                }
                existing.status == TrackCacheStatus.CACHED || existing.status == TrackCacheStatus.STATIC_ONLY -> {
                    // Files were deleted or missing on disk -> re-queue
                    trackCacheDao.updateArtwork(trackKey, TrackCacheStatus.PENDING, null, null)
                    true
                }
                existing.status == TrackCacheStatus.PENDING -> true
                else -> false
            }

            if (needsFetch) {
                if (hasInternetNow()) {
                    val target = trackCacheDao.getByKey(trackKey) ?: TrackCacheEntity(
                        trackKey = trackKey,
                        title = title.trim(),
                        artist = effectiveArtist,
                        album = album.trim(),
                        status = TrackCacheStatus.PENDING
                    )
                    fetchAndPersistSingleTrack(target)
                    syncAllPendingTracksImmediatelyIfOnline()
                } else {
                    MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                }
            }
        }

        trackCacheObserverJob = scope.launch {
            trackCacheDao.observeByKey(trackKey).collect { entry ->
                if (entry == null) return@collect
                val mp4Path = entry.localFilePath?.takeIf {
                    entry.status == TrackCacheStatus.CACHED && it.isNotBlank() && File(it).exists()
                }
                val jpgPath = entry.staticCoverLocalPath?.takeIf {
                    it.isNotBlank() && File(it).exists()
                }
                if (mp4Path != null || jpgPath != null) {
                    applyCachedArtworkToState(trackKey, mp4Path, jpgPath)
                }
            }
        }
    }

    private fun applyCachedArtworkToState(
        trackKey: String,
        mp4Path: String?,
        staticCoverPath: String?
    ) {
        val current = _nowPlaying.value
        if (TrackCacheEntity.buildKey(current.artist, current.title) != trackKey) return

        val decodedBitmap = if (current.staticArtwork == null && !staticCoverPath.isNullOrBlank()) {
            try {
                BitmapFactory.decodeFile(staticCoverPath)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

        _nowPlaying.update { state ->
            if (TrackCacheEntity.buildKey(state.artist, state.title) == trackKey) {
                state.copy(
                    animatedArtworkPath = mp4Path,
                    staticArtwork = state.staticArtwork ?: decodedBitmap
                )
            } else {
                state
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
                } else if (state.durationMs > 0L && state.positionMs < state.durationMs) {
                    // Smoothly tick BT/ZLink track progress between SEND_ID3_INFO updates
                    _nowPlaying.update {
                        it.copy(positionMs = (it.positionMs + 500L).coerceAtMost(it.durationMs))
                    }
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
