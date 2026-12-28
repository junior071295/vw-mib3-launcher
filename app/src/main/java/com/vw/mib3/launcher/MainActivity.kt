package com.vw.mib3.launcher

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vw.mib3.launcher.data.media.MediaNotificationListener
import com.vw.mib3.launcher.data.update.UpdateStatus
import com.vw.mib3.launcher.ui.components.AudioReactiveGlow
import com.vw.mib3.launcher.ui.components.BottomDock
import com.vw.mib3.launcher.ui.components.DotGridBackground
import com.vw.mib3.launcher.ui.components.TopStatusBar
import com.vw.mib3.launcher.ui.screens.AppsScreen
import com.vw.mib3.launcher.ui.screens.ClusterScreen
import com.vw.mib3.launcher.ui.screens.HomeScreen
import com.vw.mib3.launcher.ui.screens.SettingsScreen
import com.vw.mib3.launcher.ui.theme.VwMib3Theme
import com.vw.mib3.launcher.viewmodel.DockTab
import com.vw.mib3.launcher.viewmodel.LauncherViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: LauncherViewModel by viewModels()

    private val notificationAccessGranted = mutableStateOf(false)
    private val audioPermissionGranted = mutableStateOf(false)

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        audioPermissionGranted.value = granted
        if (granted) {
            viewModel.onResumeLifecycle()
            Toast.makeText(this, "Visualizador de audio activado", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                "Permiso denegado: usando animación de respiración GTI",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { it }) {
            viewModel.onResumeLifecycle()
        }
    }

    private val screenWakeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val act = intent?.action ?: return
            if (act == Intent.ACTION_SCREEN_ON ||
                act == Intent.ACTION_USER_PRESENT ||
                act == "com.unisound.intent.action.ACC_ON" ||
                act == "com.tw.action.ACC_ON"
            ) {
                viewModel.autoResumePlaybackOnWake(delayMs = 1_200L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureImmersiveAutomotiveWindow()
        refreshPermissionStates()
        requestLocationPermissionIfNeeded()

        // Register dynamic screen-on / ACC-on receiver so waking the head unit resumes playback
        try {
            val wakeFilter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction("com.unisound.intent.action.ACC_ON")
                addAction("com.tw.action.ACC_ON")
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenWakeReceiver, wakeFilter, android.content.Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenWakeReceiver, wakeFilter)
            }
        } catch (_: Exception) {
        }

        // Home Launcher back behavior: collapse Expanded Now Playing first, else return to Inicio
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (viewModel.isNowPlayingExpanded.value) {
                        viewModel.collapseNowPlaying()
                    } else if (viewModel.activeTab.value != DockTab.INICIO) {
                        viewModel.selectTab(DockTab.INICIO)
                    }
                }
            }
        )

        setContent {
            VwMib3Theme {
                VwMib3LauncherRoot(
                    viewModel = viewModel,
                    notificationAccessGranted = notificationAccessGranted.value,
                    audioPermissionGranted = audioPermissionGranted.value,
                    onLaunchZLink = ::launchZLinkApp,
                    onLaunchGoogleMaps = { launchExternalPackage(GOOGLE_MAPS_PACKAGE, "Google Maps") },
                    onLaunchWaze = { launchExternalPackage(WAZE_PACKAGE, "Waze") },
                    onOpenFactoryCanSettings = ::openFactoryTopwayCanSettings,
                    onOpenAndroidSettings = ::openAndroidSettings,
                    onOpenNotificationSettings = ::openNotificationListenerSettings,
                    onRequestAudioPermission = ::requestAudioVisualizerPermission
                )
            }
        }

        // Auto-resume last played media app after cold boot / launcher start
        viewModel.autoResumePlaybackOnWake(delayMs = 2_000L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.selectTab(DockTab.INICIO)
        if (intent.getBooleanExtra(com.vw.mib3.launcher.data.system.BootAccReceiver.EXTRA_AUTO_RESUME_MEDIA, false)) {
            viewModel.autoResumePlaybackOnWake(delayMs = 1_200L)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(screenWakeReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && viewModel.radioState.value.isRadioAudioActive) {
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    viewModel.onRadioNextPreset()
                    return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    viewModel.onRadioPreviousPreset()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        configureImmersiveAutomotiveWindow()
        refreshPermissionStates()
        viewModel.onResumeLifecycle()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onPauseLifecycle()
    }

    private fun refreshPermissionStates() {
        notificationAccessGranted.value =
            MediaNotificationListener.isPermissionGranted(this)
        audioPermissionGranted.value = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun configureImmersiveAutomotiveWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun launchZLinkApp() {
        val candidates = listOf(ZLINK_PACKAGE, ZLINK5_PACKAGE)
        for (pkg in candidates) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    startActivity(intent)
                    return
                } catch (_: Exception) {
                }
            }
        }
        Toast.makeText(
            this,
            "ZLink (CarPlay / Android Auto) no está instalado en este dispositivo",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun launchExternalPackage(packageName: String, displayName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(launchIntent)
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "No se pudo abrir $displayName (${e.localizedMessage})",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            Toast.makeText(
                this,
                "$displayName no está instalado en este dispositivo",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openFactoryTopwayCanSettings() {
        val intent = Intent().apply {
            component = ComponentName("com.tw.car", "com.tw.car.VWActivitySeting")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            val fallback = packageManager.getLaunchIntentForPackage("com.tw.car")
            if (fallback != null) {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(fallback)
            } else {
                Toast.makeText(
                    this,
                    "Ajustes CAN de fábrica (com.tw.car/.VWActivitySeting) no disponibles en este dispositivo",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openAndroidSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudieron abrir los ajustes de Android", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openNotificationListenerSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Abre Ajustes > Aplicaciones > Acceso a notificaciones manualmente",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun requestAudioVisualizerPermission() {
        if (audioPermissionGranted.value) {
            Toast.makeText(this, "El visualizador de audio ya tiene permiso", Toast.LENGTH_SHORT).show()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun requestLocationPermissionIfNeeded() {
        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            try {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val ZLINK_PACKAGE = "com.zjinnova.zlink"
        private const val ZLINK5_PACKAGE = "com.zjinnova.zlink5"
        private const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"
        private const val WAZE_PACKAGE = "com.waze"
    }
}

@Composable
private fun VwMib3LauncherRoot(
    viewModel: LauncherViewModel,
    notificationAccessGranted: Boolean,
    audioPermissionGranted: Boolean,
    onLaunchZLink: () -> Unit,
    onLaunchGoogleMaps: () -> Unit,
    onLaunchWaze: () -> Unit,
    onOpenFactoryCanSettings: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestAudioPermission: () -> Unit
) {
    val activeTab by viewModel.activeTab.collectAsStateWithLifecycle()
    val isNowPlayingExpanded by viewModel.isNowPlayingExpanded.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val canDebugSummary by viewModel.canDebugSummary.collectAsStateWithLifecycle()
    val mediaDebugSummary by viewModel.mediaDebugSummary.collectAsStateWithLifecycle()
    val bridgeDebugSummary by viewModel.bridgeDebugSummary.collectAsStateWithLifecycle()
    val nowPlaying by viewModel.nowPlaying.collectAsStateWithLifecycle()
    val radioState by viewModel.radioState.collectAsStateWithLifecycle()
    val cabinAutoEqState by viewModel.cabinAutoEqState.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val navigation by viewModel.navigationState.collectAsStateWithLifecycle()
    val systemStatus by viewModel.systemStatus.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val artworkCacheSummary by viewModel.artworkCacheSummary.collectAsStateWithLifecycle()
    val updateStatus by viewModel.updateStatus.collectAsStateWithLifecycle()

    Box(modifier = Modifier.fillMaxSize()) {
        // Layer 1: Deep black (#080808) + subtle dark dot-grid (#1A1A1A)
        DotGridBackground(modifier = Modifier.fillMaxSize())

        // Layer 2: Bottom & perimeter crimson (#D50000) audio-reactive / breathing glow
        AudioReactiveGlow(
            audioState = audioState,
            isMusicPlaying = nowPlaying.isPlaying || radioState.isRadioAudioActive,
            modifier = Modifier.fillMaxSize()
        )

        // Layer 3: Main Automotive Layout (36dp Top Status Bar + Content + 72dp Bottom Dock)
        Column(modifier = Modifier.fillMaxSize()) {
            TopStatusBar(
                telemetry = telemetry,
                systemStatus = systemStatus,
                hasUpdateAvailable = updateStatus is UpdateStatus.UpdateAvailable,
                onUpdateBadgeClick = { viewModel.selectTab(DockTab.AJUSTES) }
            )

            Box(modifier = Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = activeTab,
                    transitionSpec = {
                        val movingRight = targetState.ordinal > initialState.ordinal
                        val offsetSign = if (movingRight) 1 else -1
                        (slideInHorizontally(
                            animationSpec = com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultSpatialIntOffset(),
                            initialOffsetX = { fullWidth -> offsetSign * (fullWidth / 7) }
                        ) + androidx.compose.animation.scaleIn(
                            initialScale = 0.96f,
                            animationSpec = com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultSpatialFloat()
                        ) + fadeIn(com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultEffectsFloat())) togetherWith (slideOutHorizontally(
                            animationSpec = com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultSpatialIntOffset(),
                            targetOffsetX = { fullWidth -> -offsetSign * (fullWidth / 9) }
                        ) + androidx.compose.animation.scaleOut(
                            targetScale = 0.96f,
                            animationSpec = com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultSpatialFloat()
                        ) + fadeOut(com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultEffectsFloat()))
                    },
                    label = "mib3_tab_transition"
                ) { currentTab ->
                    when (currentTab) {
                        DockTab.INICIO -> HomeScreen(
                            telemetry = telemetry,
                            navigation = navigation,
                            nowPlaying = nowPlaying,
                            radioState = radioState,
                            isNowPlayingExpanded = isNowPlayingExpanded,
                            spatialDspEnabled = settings.spatialDspEnabled,
                            notificationAccessGranted = notificationAccessGranted,
                            onToggleNowPlayingExpanded = viewModel::toggleNowPlayingExpanded,
                            onSelectRadioMode = viewModel::selectRadioMode,
                            onToggleSpatialDsp = viewModel::toggleSpatialDsp,
                            onPreviousTrack = viewModel::onPreviousTrack,
                            onPlayPause = viewModel::onPlayPause,
                            onNextTrack = viewModel::onNextTrack,
                            onSeekTo = viewModel::onSeekTo,
                            onRadioSeekPrev = viewModel::onRadioSeekPrevious,
                            onRadioStepPrev = viewModel::onRadioStepPrevious,
                            onRadioToggleBand = viewModel::onRadioToggleBand,
                            onRadioStepNext = viewModel::onRadioStepNext,
                            onRadioSeekNext = viewModel::onRadioSeekNext,
                            onRadioTuneFraction = viewModel::onRadioTuneFraction,
                            onRadioSelectPreset = viewModel::onRadioSelectPreset,
                            onRadioSavePreset = viewModel::onRadioSavePreset,
                            onOpenZLink = onLaunchZLink,
                            onOpenGoogleMaps = onLaunchGoogleMaps,
                            onOpenWaze = onLaunchWaze,
                            onOpenNotificationSettings = onOpenNotificationSettings
                        )

                        DockTab.CLUSTER -> ClusterScreen(
                            telemetry = telemetry,
                            onResetTrip = viewModel::resetTripOdometer
                        )

                        DockTab.APPS -> AppsScreen()

                        DockTab.AJUSTES -> SettingsScreen(
                            settings = settings,
                            telemetry = telemetry,
                            cabinAutoEqState = cabinAutoEqState,
                            artworkCacheSummary = artworkCacheSummary,
                            updateStatus = updateStatus,
                            canDebugSummary = canDebugSummary,
                            mediaDebugSummary = mediaDebugSummary,
                            bridgeDebugSummary = bridgeDebugSummary,
                            notificationAccessGranted = notificationAccessGranted,
                            audioPermissionGranted = audioPermissionGranted,
                            onStartCabinAutoEq = {
                                if (!audioPermissionGranted) {
                                    onRequestAudioPermission()
                                } else {
                                    viewModel.startCabinAutoEqCalibration()
                                }
                            },
                            onCancelCabinAutoEq = viewModel::cancelCabinAutoEqCalibration,
                            onToggleCabinAutoEq = viewModel::toggleCabinAutoEq,
                            onToggleDynamicVolumeEq = viewModel::toggleDynamicVolumeEq,
                            onSelectAutoEqTarget = viewModel::selectAutoEqTarget,
                            onAdjustAutoEqBand = viewModel::adjustAutoEqBand,
                            onResetAutoEqFlat = viewModel::resetAutoEqFlat,
                            onSaveServerUrl = viewModel::updateServerBaseUrl,
                            onSaveBaseOdometer = viewModel::updateBaseOdometerKm,
                            onSaveGitHubRepo = viewModel::updateGitHubRepo,
                            onCheckUpdates = viewModel::checkForUpdates,
                            onDownloadAndInstall = viewModel::downloadAndInstallRelease,
                            onLaunchReadyInstaller = viewModel::launchReadyInstaller,
                            onToggleInvertTurnSignals = viewModel::setInvertTurnSignals,
                            onToggleSimulator = viewModel::setSimulatorEnabled,
                            onUpdateSimulator = viewModel::updateSimulatorTelemetry,
                            onOpenFactoryCanSettings = onOpenFactoryCanSettings,
                            onOpenAndroidSettings = onOpenAndroidSettings,
                            onOpenNotificationSettings = onOpenNotificationSettings,
                            onRequestAudioPermission = onRequestAudioPermission,
                            onTriggerWifiArtworkSync = { viewModel.triggerWifiArtworkSync(retryUnavailable = true) }
                        )
                    }
                }
            }

            BottomDock(
                activeTab = activeTab,
                onSelectTab = viewModel::selectTab,
                onLaunchMobile = onLaunchZLink
            )
        }
    }
}
