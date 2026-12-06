package com.vw.mib3.launcher.data.radio

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.Message
import com.vw.mib3.launcher.data.db.RadioCacheStatus
import com.vw.mib3.launcher.data.db.RadioStationCacheDao
import com.vw.mib3.launcher.data.db.RadioStationCacheEntity
import com.vw.mib3.launcher.data.db.TrackCacheDao
import com.vw.mib3.launcher.data.db.TrackCacheEntity
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import com.vw.mib3.launcher.data.network.MotionArtworkFetcher
import com.vw.mib3.launcher.data.network.MotionArtworkResult
import com.vw.mib3.launcher.data.network.RadioLogoFetcher
import com.vw.mib3.launcher.data.network.RadioLogoResult
import com.vw.mib3.launcher.data.topway.TopwayCommandRepository
import com.vw.mib3.launcher.data.topway.TwUtilBridge
import com.vw.mib3.launcher.data.worker.MotionArtworkWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Native Topway TS10 FM/AM Radio + RDS controller and offline artwork/logo cache engine.
 *
 * Exact protocol verified directly from factory `com.tw.radio.apk` (`com.eckom.xtlibrary.b.h.b.e`):
 * - Opens `TWUtil(1)` with 13-channel table (`0x0109..0x9e01`).
 * - Startup / refresh query sequence (`a.run()`):
 *     * `write(0x0301, 0xFF)` -> current audio source
 *     * `write(0x0406, 0)`    -> request RDS RadioText
 *     * `write(0x0401, 0xFF)` -> request current band, live tuned frequency, RDS PS & preset!
 *     * `write(0x0404, 0xFF)` -> request RDS flags
 * - Incoming `0x0401` (`e.a(Message)`):
 *     * `arg1 == 1` -> `arg2` = current band (`0 = FM1`, `1 = FM2`, `2 = AM`)
 *     * `arg1 == 2` -> `arg2` = CURRENT LIVE FREQUENCY (`Yh.cj`), `obj as String` = RDS PS (`Yh.kj`)!
 *     * `arg1 == 3` -> `arg2` = stereo/DX status
 *     * `arg1 == 4` -> `arg2` = active preset index
 * - Direct Hardware Commands:
 *     * Activate audio: `write(0x9e11, 0xc0, 0x01)` + `write(0x9e00, 1)`
 *     * Seek Next (`dc`): `write(0x0401, 2, 1)` | Seek Prev (`cc`): `write(0x0401, 2, 0)`
 *     * Step Up (`ac`):   `write(0x0401, 1, 1)` | Step Down (`_b`): `write(0x0401, 1, 0)`
 *     * Band Switch (`sa`): `write(0x0401, 5, bandIdx)` where `bandIdx in 0..2` (`0=FM1, 1=FM2, 2=AM`)
 *     * Direct Freq (`ta`): `write(0x0402, 0xFF, freqRaw)`
 */
class TopwayRadioRepository(
    private val context: Context,
    private val commandRepository: TopwayCommandRepository,
    private val radioCacheDao: RadioStationCacheDao,
    private val trackCacheDao: TrackCacheDao
) {
    companion object {
        private const val TAG = "TopwayRadioRepo"
        private const val HANDLER_NAME = "VwMib3Radio"
        private const val PREFS_NAME = "vw_mib3_radio_presets"

        private const val RADIO_TW_MODULE_ID = 1
        private const val MSG_SWC_KEY = 0x0201
        private const val MSG_SWC_KEY_ALT = 0x0203
        private const val MSG_SOURCE = 0x0301
        private const val MSG_RADIO_STATE = 0x0401
        private const val MSG_RADIO_FREQ = 0x0402
        private const val MSG_RADIO_RDS_FLAG = 0x0404
        private const val MSG_RADIO_RDS_PS = 0x0405
        private const val MSG_RADIO_RDS_RT = 0x0406
        private const val MSG_RADIO_SERVICE = 0x9e00
        private const val MSG_RADIO_WAKE = 0x9e01
        private const val MSG_AUDIO_SOURCE_SWITCH = 0x9e11

        // Exact 13-channel table verified from com.tw.radio (com.eckom.xtlibrary.b.h.d.c.open)
        private val RADIO_CHANNELS = shortArrayOf(
            0x0109, 0x010a, 0x0112, 0x0201, 0x0203, 0x0301,
            0x0401, 0x0402, 0x0404, 0x0405, 0x0406,
            0x9e00.toShort(), 0x9e01.toShort()
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val twUtil = TwUtilBridge(TAG)
    private val logoFetcher = RadioLogoFetcher(context)
    private val motionFetcher = MotionArtworkFetcher(context)
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val presetPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _radioState = MutableStateFlow(RadioState(presets = loadSavedPresets()))
    val radioState: StateFlow<RadioState> = _radioState.asStateFlow()

    private val _radioDebug = MutableStateFlow("Radio: inicializando TWUtil(1)...")
    val radioDebug: StateFlow<String> = _radioDebug.asStateFlow()

    // Emits when the head unit's physical RADIO button switches hardware source to Radio (0x0301=1 or 0x9e01)
    private val _hardwareRadioActivated = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val hardwareRadioActivated: kotlinx.coroutines.flow.SharedFlow<Unit> = _hardwareRadioActivated

    // Per-band preset tables persisted in SharedPreferences (and seeded from MCU if not customized)
    private val fm1Presets = loadSavedPresetsForBand(0).toMutableList()
    private val fm2Presets = loadSavedPresetsForBand(1).toMutableList()
    private val amPresets = loadSavedPresetsForBand(2).toMutableList()

    private var logoObserverJob: Job? = null
    private var rdsTrackObserverJob: Job? = null
    private var logoSyncJob: Job? = null
    private var isNetworkCallbackRegistered = false
    private var radioPacketCount = 0
    private var lastSourceCode = -1
    private var hasReceivedInitialSource = false
    private var lastRaw401 = "-"
    private var lastSwcDebug = ""
    private var receivedLiveFreq401 = false
    private var currentBandIndex = 0 // 0=FM1, 1=FM2, 2=AM
    private var radioMediaSession: android.media.session.MediaSession? = null

    private val internetCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            syncPendingRadioLogosIfOnline()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                syncPendingRadioLogosIfOnline()
            }
        }
    }

    private fun setRadioMediaSessionActive(active: Boolean) {
        try {
            if (active) {
                val session = radioMediaSession ?: android.media.session.MediaSession(context, "VwMib3RadioSession").apply {
                    setCallback(object : android.media.session.MediaSession.Callback() {
                        override fun onSkipToNext() {
                            if (_radioState.value.isRadioAudioActive) {
                                selectNextPreset()
                            }
                        }

                        override fun onSkipToPrevious() {
                            if (_radioState.value.isRadioAudioActive) {
                                selectPreviousPreset()
                            }
                        }
                    })
                    radioMediaSession = this
                }
                session.setPlaybackState(
                    android.media.session.PlaybackState.Builder()
                        .setActions(
                            android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT or
                                android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                                android.media.session.PlaybackState.ACTION_PLAY_PAUSE
                        )
                        .setState(android.media.session.PlaybackState.STATE_PLAYING, 0L, 1f)
                        .build()
                )
                session.isActive = true
            } else {
                radioMediaSession?.isActive = false
            }
        } catch (_: Exception) {
        }
    }

    private val radioHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_SOURCE -> {
                    val wasInitial = !hasReceivedInitialSource
                    hasReceivedInitialSource = true
                    lastSourceCode = msg.arg1
                    val isRadioSrc = (msg.arg1 == 1)
                    val wasRadioUiActive = _radioState.value.isRadioAudioActive
                    _radioState.update { it.copy(isRadioAudioActive = isRadioSrc) }
                    setRadioMediaSessionActive(isRadioSrc)
                    // Only expand Radio view when transitioning from NON-Radio -> Radio via physical button!
                    if (isRadioSrc && !wasInitial && !wasRadioUiActive) {
                        ensureAfDisabled()
                        _hardwareRadioActivated.tryEmit(Unit)
                    }
                    updateDebug()
                }

                MSG_RADIO_WAKE -> {
                    // Physical RADIO button wake routed to TWUtil(1) — only expand UI if Radio wasn't already active!
                    val wasActive = _radioState.value.isRadioAudioActive
                    if (!wasActive) {
                        activateRadioSource()
                        _hardwareRadioActivated.tryEmit(Unit)
                    }
                }

                MSG_SWC_KEY, MSG_SWC_KEY_ALT -> {
                    lastSwcDebug = " SWC(0x%04x:%d,%d)".format(msg.what, msg.arg1, msg.arg2)
                    if (_radioState.value.isRadioAudioActive) {
                        when {
                            msg.arg1 == 3 || msg.arg1 == 19 || msg.arg2 == 19 -> selectNextPreset()
                            msg.arg1 == 4 || msg.arg1 == 21 || msg.arg2 == 21 -> selectPreviousPreset()
                            msg.arg1 == 9 || msg.arg1 == 23 || msg.arg2 == 23 -> stepPrevious()
                            msg.arg1 == 10 || msg.arg1 == 22 || msg.arg2 == 22 -> stepNext()
                        }
                    }
                    updateDebug()
                }

                MSG_RADIO_STATE -> {
                    radioPacketCount++
                    lastRaw401 = "(a1=${msg.arg1},a2=${msg.arg2})"
                    when (msg.arg1) {
                        1 -> {
                            // Band index from MCU (verified in e.a(Message): 0=FM1, 1=FM2, 2=AM)
                            currentBandIndex = msg.arg2.coerceIn(0, 2)
                            val isAm = (currentBandIndex == 2)
                            val bandLabel = bandLabelForIndex(currentBandIndex)
                            val activeBandPresets = presetsListForBand(currentBandIndex).toList()
                            _radioState.update {
                                it.copy(
                                    isHardwareConnected = true,
                                    isAmBand = isAm,
                                    band = bandLabel,
                                    presets = activeBandPresets
                                )
                            }
                        }

                        2 -> {
                            // LIVE TUNED FREQUENCY (arg2) + LIVE RDS PS NAME (obj as String)!
                            val rawFreq = msg.arg2
                            val psFromMsg = (msg.obj as? String)?.trim().orEmpty()
                            if (rawFreq > 0) {
                                receivedLiveFreq401 = true
                                applyLiveFrequencyFromHardware(rawFreq, psFromMsg)
                            } else if (psFromMsg.isNotBlank()) {
                                applyRdsPsName(psFromMsg)
                            }
                        }

                        4 -> {
                            // Active preset index from MCU (0..5)
                            val slot = msg.arg2
                            _radioState.update {
                                it.copy(
                                    isHardwareConnected = true,
                                    activePresetSlot = if (slot in it.presets.indices) slot else -1
                                )
                            }
                        }

                        else -> {
                            _radioState.update { it.copy(isHardwareConnected = true) }
                        }
                    }
                    updateDebug()
                }

                MSG_RADIO_FREQ -> {
                    // Exact incoming 0x0402 format verified in com.eckom.xtlibrary.b.h.b.b.handleMessage (1eefca):
                    // slot = arg1 & 0xFF, bandIdx = (arg1 >> 8) & 0xFF, pi = (arg1 >> 16) & 0xFFFF, freq = arg2, ps = obj
                    radioPacketCount++
                    val rawFreq = msg.arg2
                    val slot = msg.arg1 and 0xFF
                    val bandIdx = ((msg.arg1 ushr 8) and 0xFF).coerceIn(0, 2)
                    val piCode = (msg.arg1 ushr 16) and 0xFFFF
                    val psLabel = (msg.obj as? String)?.trim().orEmpty()

                    if (piCode > 0) {
                        _radioState.update { it.copy(isHardwareConnected = true, rdsPiHex = "%04X".format(piCode)) }
                    }

                    if (rawFreq > 0 && slot in 0..5) {
                        val (normFreq, isAm) = normalizeHardwareFrequency(rawFreq, bandIdx)
                        val targetBandIdx = if (isAm) 2 else bandIdx
                        if (!isUserSavedPreset(targetBandIdx, slot)) {
                            val bandLabel = bandLabelForIndex(targetBandIdx)
                            val list = presetsListForBand(targetBandIdx)
                            val prevPreset = list[slot]
                            val updatedPreset = RadioPreset(
                                slot = slot,
                                band = bandLabel,
                                frequencyRaw = normFreq,
                                label = psLabel.ifBlank { if (prevPreset.frequencyRaw == normFreq) prevPreset.label else "" }
                            )
                            list[slot] = updatedPreset
                            persistPresetsForBand(targetBandIdx, list)
                            if (targetBandIdx == currentBandIndex) {
                                _radioState.update { cur ->
                                    val matching = list.indexOfFirst { it.frequencyRaw == cur.frequencyRaw }
                                    cur.copy(
                                        isHardwareConnected = true,
                                        presets = list.toList(),
                                        activePresetSlot = if (matching >= 0) matching else cur.activePresetSlot
                                    )
                                }
                            }
                            hydratePresetLabelFromCache(targetBandIdx, slot, normFreq)
                        }
                    } else if (rawFreq > 0 && (slot == 0xFF || !receivedLiveFreq401)) {
                        applyLiveFrequencyFromHardware(rawFreq, psLabel)
                    }
                    updateDebug()
                }

                MSG_RADIO_RDS_PS -> {
                    radioPacketCount++
                    val ps = (msg.obj as? String)?.trim().orEmpty()
                    if (ps.isNotBlank()) {
                        applyRdsPsName(ps)
                        updateDebug()
                    }
                }

                MSG_RADIO_RDS_RT -> {
                    radioPacketCount++
                    val rt = when (val o = msg.obj) {
                        is String -> o.trim()
                        else -> TwUtilBridge.extractTwObjectFields(o)?.first?.toString()?.trim().orEmpty()
                    }
                    if (rt.isNotBlank()) {
                        val cur = _radioState.value
                        val changed = cur.rdsRadioText != rt
                        _radioState.update { it.copy(isHardwareConnected = true, rdsRadioText = rt) }
                        if (changed) {
                            checkRdsForSongMetadata(cur.rdsPsName, rt)
                        }
                        updateDebug()
                    }
                }
            }
        }
    }

    private fun bandLabelForIndex(bandIdx: Int): String = when (bandIdx) {
        1 -> "FM2"
        2 -> "AM1"
        else -> "FM1"
    }

    private fun presetsListForBand(bandIdx: Int): MutableList<RadioPreset> = when (bandIdx) {
        1 -> fm2Presets
        2 -> amPresets
        else -> fm1Presets
    }

    private fun hydratePresetLabelFromCache(bandIdx: Int, slot: Int, freqRaw: Int) {
        val cleanBand = if (bandIdx == 2) "AM" else "FM"
        scope.launch {
            val cached = radioCacheDao.getLatestCachedByFrequency(cleanBand, freqRaw) ?: return@launch
            val savedName = cached.stationName.takeIf { isMeaningfulStationName(it) } ?: return@launch
            val list = presetsListForBand(bandIdx)
            if (slot in list.indices && list[slot].frequencyRaw == freqRaw && list[slot].label != savedName) {
                list[slot] = list[slot].copy(label = savedName)
                if (bandIdx == currentBandIndex) {
                    _radioState.update { it.copy(presets = list.toList()) }
                }
            }
        }
    }

    private fun normalizeHardwareFrequency(rawFreq: Int, bandIdxHint: Int = currentBandIndex): Pair<Int, Boolean> {
        val isAm = when {
            rawFreq in RadioState.AM_MIN_KHZ..RadioState.AM_MAX_KHZ -> true
            rawFreq >= 6000 -> false
            else -> (bandIdxHint == 2)
        }
        val normalized = if (!isAm && rawFreq >= 60000) rawFreq / 10 else rawFreq
        return normalized to isAm
    }

    private fun applyLiveFrequencyFromHardware(rawFreq: Int, rdsPsInline: String) {
        val (freq, isAm) = normalizeHardwareFrequency(rawFreq)
        val bandLabel = when {
            isAm -> "AM1"
            currentBandIndex == 1 -> "FM2"
            else -> "FM1"
        }
        val prev = _radioState.value
        val freqChanged = prev.frequencyRaw != freq || prev.isAmBand != isAm
        val matchingPreset = prev.presets.indexOfFirst { it.frequencyRaw == freq }
        val newPs = when {
            rdsPsInline.isNotBlank() -> rdsPsInline
            freqChanged -> ""
            else -> prev.rdsPsName
        }

        _radioState.update { cur ->
            cur.copy(
                isHardwareConnected = true,
                frequencyRaw = freq,
                isAmBand = isAm,
                band = bandLabel,
                rdsPsName = newPs,
                rdsRadioText = if (freqChanged) "" else cur.rdsRadioText,
                rdsSongTitle = if (freqChanged) "" else cur.rdsSongTitle,
                rdsSongArtist = if (freqChanged) "" else cur.rdsSongArtist,
                animatedArtworkPath = if (freqChanged) null else cur.animatedArtworkPath,
                activePresetSlot = matchingPreset
            )
        }

        if (freqChanged) {
            resolveStationLogoForCurrent(bandLabel, freq, newPs)
        } else if (rdsPsInline.isNotBlank() && rdsPsInline != prev.rdsPsName) {
            updatePresetLabelIfMatched(freq, rdsPsInline)
            resolveStationLogoForCurrent(bandLabel, freq, rdsPsInline)
            checkRdsForSongMetadata(rdsPsInline, _radioState.value.rdsRadioText)
        }
    }

    private fun applyRdsPsName(ps: String) {
        val cur = _radioState.value
        val changed = cur.rdsPsName != ps
        _radioState.update { it.copy(isHardwareConnected = true, rdsPsName = ps) }
        if (changed) {
            updatePresetLabelIfMatched(cur.frequencyRaw, ps)
            resolveStationLogoForCurrent(cur.band, cur.frequencyRaw, ps)
            checkRdsForSongMetadata(ps, cur.rdsRadioText)
        }
    }

    /**
     * Exact status query sequence from `com.eckom.xtlibrary.b.h.b.a.run()`:
     * `0x0301 FF`, `0x0406 0`, `0x0401 FF`, `0x0404 FF` (query only — NEVER toggles RDS flags!).
     * Previously we also sent `write(0x0404, 1, 1)` here, which is the factory AF toggle (`e.ec()`):
     * it re-enabled Alternative Frequencies after every step/seek and made the tuner hop around.
     */
    private fun queryRadioHardwareStatus() {
        if (!twUtil.isOpened) return
        twUtil.write(MSG_SOURCE, 0xFF)
        twUtil.write(MSG_RADIO_RDS_RT, 0)
        twUtil.write(MSG_RADIO_STATE, 0xFF)
        twUtil.write(MSG_RADIO_RDS_FLAG, 0xFF)
    }

    private var afDisabledOnce = false

    /** Forces RDS AF OFF once (`write(0x0404, 1, 0)`, the "off" branch of factory `e.ec()`). */
    private fun ensureAfDisabled() {
        if (afDisabledOnce || !twUtil.isOpened) return
        afDisabledOnce = true
        twUtil.write(MSG_RADIO_RDS_FLAG, 1, 0)
    }

    fun start() {
        registerInternetCallback()
        if (!twUtil.isOpened) {
            // Exact constructor TWUtil(1) verified in com.eckom.xtlibrary.b.h.d.b.<clinit>
            val opened = twUtil.open(RADIO_CHANNELS, moduleId = RADIO_TW_MODULE_ID)
            if (opened) {
                twUtil.addHandler(HANDLER_NAME, radioHandler)
                _radioState.update { it.copy(isHardwareConnected = true) }
                ensureAfDisabled()
                queryRadioHardwareStatus()
                radioHandler.postDelayed({ queryRadioHardwareStatus() }, 350L)
            }
        }
        // Pre-warm GPS/city location cache in background so station lookup is instant!
        scope.launch {
            logoFetcher.resolveGeoContextIfNeeded()
            updateDebug()
        }
        updateDebug()
        if (hasInternetNow()) {
            syncPendingRadioLogosIfOnline()
        }
    }

    fun stop() {
        setRadioMediaSessionActive(false)
        runCatching { radioMediaSession?.release() }
        radioMediaSession = null
        if (isNetworkCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(internetCallback) }
            isNetworkCallbackRegistered = false
        }
        twUtil.close(HANDLER_NAME)
    }

    /**
     * Exact hardware Radio activation sequence verified from `com.tw.radio`:
     * 1) `TWUtil(1).write(0x9e11, 0xc0, 0x01)` -> switches Topway DSP/MCU audio source to Radio tuner!
     * 2) `TWUtil(1).write(0x9e00, 1)`          -> marks Radio service active on MCU (`ca(1)`)!
     * 3) `TWUtil(1).write(0x0401, 0xFF)`       -> requests current live frequency, band & RDS!
     */
    fun activateRadioSource() {
        if (!twUtil.isOpened) start()
        lastSourceCode = 1
        _radioState.update { it.copy(isRadioAudioActive = true) }
        setRadioMediaSessionActive(true)
        if (twUtil.isOpened) {
            twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
            twUtil.write(MSG_RADIO_SERVICE, 1)
            ensureAfDisabled()
            queryRadioHardwareStatus()
            radioHandler.postDelayed({ queryRadioHardwareStatus() }, 240L)
        } else {
            commandRepository.radioOpenChannel(_radioState.value.formattedFrequency)
        }
        val cur = _radioState.value
        resolveStationLogoForCurrent(cur.band, cur.frequencyRaw, cur.rdsPsName)
        updateDebug()
    }

    /** Leaves Radio active UI mode and releases hardware Radio audio cleanly (`0x9e11, 0xc0, 0x81`). */
    fun setRadioUiActive(active: Boolean) {
        if (active) {
            activateRadioSource()
        } else {
            setRadioMediaSessionActive(false)
            if (twUtil.isOpened && _radioState.value.isRadioAudioActive) {
                twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x81)
                twUtil.write(MSG_RADIO_SERVICE, 0)
            }
            _radioState.update { it.copy(isRadioAudioActive = false) }
            updateDebug()
        }
    }

    fun seekNext() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            if (!_radioState.value.isRadioAudioActive) {
                twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
                twUtil.write(MSG_RADIO_SERVICE, 1)
            }
            // Verified on real TS10 hardware: (0x0401, 1, 0) = auto-seek UP (sweep forward)
            twUtil.write(MSG_RADIO_STATE, 1, 0)
        } else {
            commandRepository.radioSearchNext()
            stepFrequencyLocally(+1)
        }
    }

    fun seekPrevious() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            if (!_radioState.value.isRadioAudioActive) {
                twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
                twUtil.write(MSG_RADIO_SERVICE, 1)
            }
            // Verified on real TS10 hardware: (0x0401, 1, 1) = auto-seek DOWN (sweep backward)
            twUtil.write(MSG_RADIO_STATE, 1, 1)
        } else {
            commandRepository.radioSearchPrevious()
            stepFrequencyLocally(-1)
        }
    }

    fun stepNext() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            // Verified on real TS10 hardware: (0x0401, 2, 0) = manual step UP (+0.1 MHz / +10 kHz)
            twUtil.write(MSG_RADIO_STATE, 2, 0)
        } else {
            commandRepository.radioNext()
            tuneToFrequency(computeSteppedFrequency(+1))
        }
    }

    fun stepPrevious() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            // Verified on real TS10 hardware: (0x0401, 2, 1) = manual step DOWN (-0.1 MHz / -10 kHz)
            twUtil.write(MSG_RADIO_STATE, 2, 1)
        } else {
            commandRepository.radioPrevious()
            tuneToFrequency(computeSteppedFrequency(-1))
        }
    }

    fun toggleBand() {
        if (!twUtil.isOpened) start()
        val cur = _radioState.value
        val nextIsAm = !cur.isAmBand
        val nextBandIdx = if (nextIsAm) 2 else 0 // Verified in e.sa(int): 0=FM1, 1=FM2, 2=AM!
        val nextBand = bandLabelForIndex(nextBandIdx)
        val bandPresets = presetsListForBand(nextBandIdx).toList()
        val nextFreq = bandPresets.firstOrNull()?.frequencyRaw ?: if (nextIsAm) 1020 else 9810
        currentBandIndex = nextBandIdx
        if (twUtil.isOpened) {
            twUtil.write(MSG_RADIO_STATE, 5, nextBandIdx)
            radioHandler.postDelayed({ queryRadioHardwareStatus() }, 240L)
        } else {
            commandRepository.radioBandChange()
        }
        _radioState.update {
            it.copy(
                isAmBand = nextIsAm,
                band = nextBand,
                frequencyRaw = nextFreq,
                presets = bandPresets,
                rdsPsName = "",
                rdsRadioText = "",
                rdsSongTitle = "",
                rdsSongArtist = "",
                animatedArtworkPath = null
            )
        }
        resolveStationLogoForCurrent(nextBand, nextFreq, "")
    }

    fun tuneToFrequency(freqRaw: Int) {
        if (!twUtil.isOpened) start()
        val cur = _radioState.value
        val clamped = if (cur.isAmBand) {
            ((freqRaw / RadioState.AM_STEP_KHZ) * RadioState.AM_STEP_KHZ)
                .coerceIn(RadioState.AM_MIN_KHZ, RadioState.AM_MAX_KHZ)
        } else {
            ((freqRaw / RadioState.FM_STEP_10KHZ) * RadioState.FM_STEP_10KHZ)
                .coerceIn(RadioState.FM_MIN_10KHZ, RadioState.FM_MAX_10KHZ)
        }
        if (twUtil.isOpened) {
            if (!cur.isRadioAudioActive) {
                twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
                twUtil.write(MSG_RADIO_SERVICE, 1)
            }
            // Exact RadioModel.ta(freq): write(0x0402, 0xFF, freqRaw) — instant direct tune, zero scan!
            twUtil.write(MSG_RADIO_FREQ, 0xFF, clamped)
        } else {
            commandRepository.radioOpenChannel(RadioState.formatFrequency(cur.band, clamped))
        }
        val matchingSlot = cur.presets.indexOfFirst { it.frequencyRaw == clamped }
        _radioState.update {
            it.copy(
                frequencyRaw = clamped,
                rdsPsName = "",
                rdsRadioText = "",
                rdsSongTitle = "",
                rdsSongArtist = "",
                animatedArtworkPath = null,
                activePresetSlot = matchingSlot
            )
        }
        resolveStationLogoForCurrent(cur.band, clamped, "")
    }

    fun tuneByFraction(fraction: Float) {
        val cur = _radioState.value
        val target = if (cur.isAmBand) {
            RadioState.AM_MIN_KHZ + (fraction.coerceIn(0f, 1f) * (RadioState.AM_MAX_KHZ - RadioState.AM_MIN_KHZ)).toInt()
        } else {
            RadioState.FM_MIN_10KHZ + (fraction.coerceIn(0f, 1f) * (RadioState.FM_MAX_10KHZ - RadioState.FM_MIN_10KHZ)).toInt()
        }
        tuneToFrequency(target)
    }

    /** Cycles forward through the active band's 6 saved presets (matches SWC Next). */
    fun selectNextPreset() {
        val presets = _radioState.value.presets
        if (presets.isEmpty()) return
        val curIdx = _radioState.value.activePresetSlot
        val nextSlot = if (curIdx in presets.indices) (curIdx + 1) % presets.size else 0
        selectPreset(nextSlot)
    }

    /** Cycles backward through the active band's 6 saved presets (matches SWC Prev). */
    fun selectPreviousPreset() {
        val presets = _radioState.value.presets
        if (presets.isEmpty()) return
        val curIdx = _radioState.value.activePresetSlot
        val prevSlot = if (curIdx in presets.indices) (curIdx - 1 + presets.size) % presets.size else presets.lastIndex
        selectPreset(prevSlot)
    }

    /**
     * Tunes DIRECTLY to the saved preset's exact frequency via `TWUtil(1).write(0x0402, 0xFF, freqRaw)`.
     * Instant recall with ZERO scanning, 100% reliable on TS10, and 100% coherent with steering wheel!
     */
    fun selectPreset(slot: Int) {
        if (!twUtil.isOpened) start()
        val cur = _radioState.value
        val preset = cur.presets.getOrNull(slot) ?: return
        val isAm = preset.band.startsWith("AM", ignoreCase = true)
        val targetBandIdx = when {
            isAm -> 2
            preset.band.equals("FM2", ignoreCase = true) -> 1
            else -> 0
        }
        _radioState.update {
            it.copy(
                isAmBand = isAm,
                band = preset.band,
                frequencyRaw = preset.frequencyRaw,
                rdsPsName = preset.label,
                rdsRadioText = "",
                rdsSongTitle = "",
                rdsSongArtist = "",
                animatedArtworkPath = null,
                activePresetSlot = slot
            )
        }
        if (twUtil.isOpened) {
            if (!cur.isRadioAudioActive) {
                twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
                twUtil.write(MSG_RADIO_SERVICE, 1)
            }
            if (currentBandIndex != targetBandIdx) {
                currentBandIndex = targetBandIdx
                twUtil.write(MSG_RADIO_STATE, 5, targetBandIdx)
                radioHandler.postDelayed({
                    twUtil.write(MSG_RADIO_FREQ, 0xFF, preset.frequencyRaw)
                }, 120L)
            } else {
                // Direct frequency tune: instant, zero scan, works for every saved memory!
                twUtil.write(MSG_RADIO_FREQ, 0xFF, preset.frequencyRaw)
            }
        } else {
            commandRepository.radioSetChannel(slot)
            commandRepository.radioOpenChannel(preset.formattedFrequency)
        }
        resolveStationLogoForCurrent(preset.band, preset.frequencyRaw, preset.label)
    }

    /**
     * Saves the currently tuned frequency + station name into preset `slot` permanently in SharedPreferences
     * (and also mirrors to MCU slot via `0x0401, 8, slot`) so screen taps & steering wheel match 100%!
     */
    fun saveCurrentToPreset(slot: Int) {
        val cur = _radioState.value
        val bandList = presetsListForBand(currentBandIndex)
        if (slot !in bandList.indices) return
        val newPreset = RadioPreset(
            slot = slot,
            band = cur.band,
            frequencyRaw = cur.frequencyRaw,
            label = cur.rdsPsName
        )
        bandList[slot] = newPreset
        _radioState.update { it.copy(presets = bandList.toList(), activePresetSlot = slot) }
        persistPresetsForBand(currentBandIndex, bandList, markUserSavedSlot = slot)
        if (twUtil.isOpened) {
            twUtil.write(MSG_RADIO_STATE, 8, slot)
        }
    }

    fun syncPendingRadioLogosIfOnline() {
        if (!hasInternetNow()) {
            MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = false)
            return
        }
        if (logoSyncJob?.isActive == true) return
        logoSyncJob = scope.launch {
            val pending = radioCacheDao.getPendingStations()
            for (entry in pending) {
                if (!isActive || !hasInternetNow()) break
                when (val outcome = logoFetcher.fetchAndCacheStationLogo(
                    stationKey = entry.stationKey,
                    stationName = entry.stationName,
                    band = entry.band,
                    frequencyRaw = entry.frequencyKhzOr10Khz
                )) {
                    is RadioLogoResult.Success -> {
                        radioCacheDao.updateResolvedStation(
                            stationKey = entry.stationKey,
                            status = RadioCacheStatus.CACHED,
                            localPath = outcome.localFilePath,
                            resolvedName = outcome.resolvedStationName
                        )
                    }
                    is RadioLogoResult.Unavailable -> {
                        radioCacheDao.updateResolvedStation(
                            stationKey = entry.stationKey,
                            status = RadioCacheStatus.UNAVAILABLE,
                            localPath = null,
                            resolvedName = null
                        )
                    }
                    is RadioLogoResult.TransientError -> {
                        MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                    }
                }
            }
        }
    }

    private fun isMeaningfulStationName(name: String?): Boolean {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.length < 3) return false
        return !trimmed.matches(Regex("^\\d+([.,]\\d+)?\\s*(fm|am|mhz|khz)?$", RegexOption.IGNORE_CASE))
    }

    /**
     * Resolves station name & logo strictly offline-first from Room (`RadioStationCacheEntity`) by
     * GPS city + frequency (e.g. `101.7 FM` + `Aguascalientes` -> `"Magia 101"` + HD logo).
     * When online, resolves the CURRENT frequency immediately without waiting behind older queued items;
     * when offline, queues `PENDING` in Room to auto-sync once internet returns.
     */
    private fun resolveStationLogoForCurrent(band: String, freqRaw: Int, rdsName: String) {
        if (freqRaw <= 0) return
        val cleanBand = if (band.uppercase(Locale.US).startsWith("AM")) "AM" else "FM"
        val lastGeo = logoFetcher.getLastKnownGeoContext()
        val keyHint = rdsName.ifBlank { lastGeo.displayRegion }
        val key = RadioStationCacheEntity.buildKey(cleanBand, freqRaw, keyHint)
        logoObserverJob?.cancel()

        scope.launch {
            val existing = radioCacheDao.getByKey(key)
                ?: radioCacheDao.getLatestCachedByFrequency(cleanBand, freqRaw)

            if (existing != null && existing.status == RadioCacheStatus.CACHED) {
                val bmp = existing.logoLocalPath
                    ?.takeIf { it.isNotBlank() && File(it).exists() }
                    ?.let { BitmapFactory.decodeFile(it) }
                val savedName = existing.stationName.takeIf { isMeaningfulStationName(it) }
                if (_radioState.value.frequencyRaw == freqRaw) {
                    _radioState.update { cur ->
                        cur.copy(
                            stationLogoBitmap = bmp ?: cur.stationLogoBitmap,
                            rdsPsName = cur.rdsPsName.ifBlank { savedName.orEmpty() }
                        )
                    }
                    if (!savedName.isNullOrBlank()) {
                        updatePresetLabelIfMatched(freqRaw, savedName)
                    }
                    updateDebug()
                }
                if (bmp != null && !savedName.isNullOrBlank()) return@launch
            } else {
                _radioState.update { it.copy(stationLogoBitmap = null) }
            }

            radioCacheDao.insertIfAbsent(
                RadioStationCacheEntity(
                    stationKey = key,
                    frequencyKhzOr10Khz = freqRaw,
                    band = cleanBand,
                    stationName = rdsName.ifBlank { RadioState.formatFrequency(cleanBand, freqRaw) },
                    status = RadioCacheStatus.PENDING,
                    logoLocalPath = null
                )
            )

            if (hasInternetNow()) {
                // Immediately resolve THIS frequency by GPS city + frequency!
                when (val outcome = logoFetcher.fetchAndCacheStationLogo(
                    stationKey = key,
                    stationName = rdsName,
                    band = cleanBand,
                    frequencyRaw = freqRaw
                )) {
                    is RadioLogoResult.Success -> {
                        radioCacheDao.updateResolvedStation(
                            stationKey = key,
                            status = RadioCacheStatus.CACHED,
                            localPath = outcome.localFilePath,
                            resolvedName = outcome.resolvedStationName
                        )
                        val bmp = outcome.localFilePath
                            ?.takeIf { File(it).exists() }
                            ?.let { BitmapFactory.decodeFile(it) }
                        val resolvedName = outcome.resolvedStationName?.takeIf { isMeaningfulStationName(it) }
                        if (_radioState.value.frequencyRaw == freqRaw) {
                            _radioState.update { cur ->
                                cur.copy(
                                    stationLogoBitmap = bmp ?: cur.stationLogoBitmap,
                                    rdsPsName = cur.rdsPsName.ifBlank { resolvedName.orEmpty() }
                                )
                            }
                            if (!resolvedName.isNullOrBlank()) {
                                updatePresetLabelIfMatched(freqRaw, resolvedName)
                            }
                            updateDebug()
                        }
                    }
                    is RadioLogoResult.Unavailable -> {
                        radioCacheDao.updateResolvedStation(key, RadioCacheStatus.UNAVAILABLE, null, null)
                    }
                    is RadioLogoResult.TransientError -> {
                        MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                    }
                }
                syncPendingRadioLogosIfOnline()
            } else {
                MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = false)
            }
        }

        logoObserverJob = scope.launch {
            radioCacheDao.observeByKey(key).collect { entry ->
                if (entry == null || entry.status != RadioCacheStatus.CACHED) return@collect
                if (_radioState.value.frequencyRaw != freqRaw) return@collect
                val bmp = entry.logoLocalPath
                    ?.takeIf { it.isNotBlank() && File(it).exists() }
                    ?.let { BitmapFactory.decodeFile(it) }
                val resolvedName = entry.stationName.takeIf { isMeaningfulStationName(it) }
                _radioState.update { cur ->
                    cur.copy(
                        stationLogoBitmap = bmp ?: cur.stationLogoBitmap,
                        rdsPsName = cur.rdsPsName.ifBlank { resolvedName.orEmpty() }
                    )
                }
            }
        }
    }

    /**
     * Parses RDS RadioText / PS for song info (e.g. "Coldplay - Viva La Vida") and feeds it into
     * the offline-first Apple Music animated + static HD cover cache!
     */
    private fun checkRdsForSongMetadata(rdsPs: String, rdsRt: String) {
        val parsed = parseRdsArtistAndTitle(rdsRt) ?: parseRdsArtistAndTitle(rdsPs) ?: return
        val (artist, title) = parsed
        val cur = _radioState.value
        if (cur.rdsSongArtist.equals(artist, ignoreCase = true) &&
            cur.rdsSongTitle.equals(title, ignoreCase = true)
        ) {
            return
        }

        _radioState.update {
            it.copy(
                rdsSongArtist = artist,
                rdsSongTitle = title,
                animatedArtworkPath = null
            )
        }

        val trackKey = TrackCacheEntity.buildKey(artist, title)
        rdsTrackObserverJob?.cancel()

        scope.launch {
            val existing = trackCacheDao.getByKey(trackKey)
            val needsFetch = when {
                existing == null -> {
                    trackCacheDao.insertIfAbsent(
                        TrackCacheEntity(
                            trackKey = trackKey,
                            title = title,
                            artist = artist,
                            album = "",
                            status = TrackCacheStatus.PENDING,
                            localFilePath = null,
                            staticCoverLocalPath = null
                        )
                    )
                    true
                }
                existing.status == TrackCacheStatus.CACHED &&
                    !existing.localFilePath.isNullOrBlank() &&
                    File(existing.localFilePath).exists() -> {
                    _radioState.update { it.copy(animatedArtworkPath = existing.localFilePath) }
                    false
                }
                existing.status == TrackCacheStatus.STATIC_ONLY &&
                    !existing.staticCoverLocalPath.isNullOrBlank() &&
                    File(existing.staticCoverLocalPath).exists() -> {
                    val bmp = BitmapFactory.decodeFile(existing.staticCoverLocalPath)
                    if (bmp != null) {
                        _radioState.update { it.copy(stationLogoBitmap = bmp) }
                    }
                    false
                }
                existing.status == TrackCacheStatus.PENDING -> true
                else -> false
            }

            if (needsFetch) {
                if (hasInternetNow()) {
                    when (val res = motionFetcher.fetchAndCache(trackKey, title, artist, "")) {
                        is MotionArtworkResult.AnimatedAndStatic -> {
                            trackCacheDao.updateArtwork(
                                trackKey = trackKey,
                                status = TrackCacheStatus.CACHED,
                                localFilePath = res.motionFilePath,
                                staticCoverLocalPath = res.staticCoverPath
                            )
                        }
                        is MotionArtworkResult.StaticOnly -> {
                            trackCacheDao.updateArtwork(
                                trackKey = trackKey,
                                status = TrackCacheStatus.STATIC_ONLY,
                                localFilePath = null,
                                staticCoverLocalPath = res.staticCoverPath
                            )
                        }
                        is MotionArtworkResult.Unavailable -> {
                            trackCacheDao.updateArtwork(trackKey, TrackCacheStatus.UNAVAILABLE, null, null)
                        }
                        is MotionArtworkResult.TransientError -> {
                            MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                        }
                    }
                } else {
                    MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                }
            }
        }

        rdsTrackObserverJob = scope.launch {
            trackCacheDao.observeByKey(trackKey).collect { entry ->
                if (entry == null) return@collect
                if (!_radioState.value.rdsSongTitle.equals(title, ignoreCase = true)) return@collect
                val mp4Path = entry.localFilePath
                if (entry.status == TrackCacheStatus.CACHED && !mp4Path.isNullOrBlank() && File(mp4Path).exists()) {
                    _radioState.update { it.copy(animatedArtworkPath = mp4Path) }
                } else {
                    val jpgPath = entry.staticCoverLocalPath
                    if (!jpgPath.isNullOrBlank() && File(jpgPath).exists()) {
                        val bmp = BitmapFactory.decodeFile(jpgPath)
                        if (bmp != null) {
                            _radioState.update { it.copy(stationLogoBitmap = bmp) }
                        }
                    }
                }
            }
        }
    }

    private fun parseRdsArtistAndTitle(raw: String): Pair<String, String>? {
        val cleaned = raw
            .replace(Regex("^(ahora suena|now playing|playing|sonando)\\s*[:\\-]\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.length < 5) return null
        val separators = listOf(" - ", " – ", " — ", " / ", " | ")
        for (sep in separators) {
            val idx = cleaned.indexOf(sep)
            if (idx in 2..(cleaned.length - sep.length - 2)) {
                val left = cleaned.substring(0, idx).trim()
                val right = cleaned.substring(idx + sep.length).trim()
                if (left.length >= 2 && right.length >= 2 &&
                    !left.matches(Regex("^\\d+([.,]\\d+)?\\s*(fm|am|mhz|khz)?$", RegexOption.IGNORE_CASE))
                ) {
                    return left to right
                }
            }
        }
        return null
    }

    private fun computeSteppedFrequency(direction: Int): Int {
        val cur = _radioState.value
        return if (cur.isAmBand) {
            val next = cur.frequencyRaw + direction * RadioState.AM_STEP_KHZ
            if (next > RadioState.AM_MAX_KHZ) RadioState.AM_MIN_KHZ
            else if (next < RadioState.AM_MIN_KHZ) RadioState.AM_MAX_KHZ
            else next
        } else {
            val next = cur.frequencyRaw + direction * RadioState.FM_STEP_10KHZ
            if (next > RadioState.FM_MAX_10KHZ) RadioState.FM_MIN_10KHZ
            else if (next < RadioState.FM_MIN_10KHZ) RadioState.FM_MAX_10KHZ
            else next
        }
    }

    private fun stepFrequencyLocally(direction: Int) {
        tuneToFrequency(computeSteppedFrequency(direction))
    }

    private fun updatePresetLabelIfMatched(freqRaw: Int, label: String) {
        val list = presetsListForBand(currentBandIndex)
        val idx = list.indexOfFirst { it.frequencyRaw == freqRaw }
        if (idx >= 0 && list[idx].label != label) {
            list[idx] = list[idx].copy(label = label)
            _radioState.update { it.copy(presets = list.toList()) }
            persistPresetsForBand(currentBandIndex, list)
        }
    }

    private fun loadSavedPresets(): List<RadioPreset> = loadSavedPresetsForBand(0)

    private fun loadSavedPresetsForBand(bandIdx: Int): List<RadioPreset> {
        val prefix = if (bandIdx == 0) "preset_" else "preset_b${bandIdx}_"
        val defaults = when (bandIdx) {
            1 -> RadioState.DEFAULT_FM_PRESETS.map { it.copy(band = "FM2") }
            2 -> listOf(540, 620, 740, 1020, 1170, 1370).mapIndexed { i, f ->
                RadioPreset(slot = i, band = "AM1", frequencyRaw = f, label = "")
            }
            else -> RadioState.DEFAULT_FM_PRESETS
        }
        return defaults.map { def ->
            val freq = presetPrefs.getInt("${prefix}${def.slot}_freq", def.frequencyRaw)
            val band = presetPrefs.getString("${prefix}${def.slot}_band", def.band) ?: def.band
            val label = presetPrefs.getString("${prefix}${def.slot}_label", def.label) ?: ""
            RadioPreset(def.slot, band, freq, label)
        }
    }

    private fun isUserSavedPreset(bandIdx: Int, slot: Int): Boolean {
        val prefix = if (bandIdx == 0) "preset_" else "preset_b${bandIdx}_"
        return presetPrefs.getBoolean("${prefix}${slot}_user_saved", false)
    }

    private fun persistPresetsForBand(bandIdx: Int, presets: List<RadioPreset>, markUserSavedSlot: Int = -1) {
        val prefix = if (bandIdx == 0) "preset_" else "preset_b${bandIdx}_"
        val ed = presetPrefs.edit()
        presets.forEach { p ->
            ed.putInt("${prefix}${p.slot}_freq", p.frequencyRaw)
            ed.putString("${prefix}${p.slot}_band", p.band)
            ed.putString("${prefix}${p.slot}_label", p.label)
        }
        if (markUserSavedSlot >= 0) {
            ed.putBoolean("${prefix}${markUserSavedSlot}_user_saved", true)
        }
        ed.apply()
    }

    private fun persistPresets(presets: List<RadioPreset>) {
        persistPresetsForBand(0, presets)
    }

    private fun registerInternetCallback() {
        if (isNetworkCallbackRegistered) return
        val cm = connectivityManager ?: return
        try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, internetCallback)
            isNetworkCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun hasInternetNow(): Boolean {
        val cm = connectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun updateDebug() {
        val s = _radioState.value
        val geo = logoFetcher.getLastKnownGeoContext()
        _radioDebug.value = buildString {
            append(if (twUtil.isOpened) "Radio TWUtil(1) OK" else "Radio TWUtil OFF (${twUtil.lastError ?: "N/A"})")
            append(" | pkts=$radioPacketCount src=$lastSourceCode 401=$lastRaw401$lastSwcDebug")
            if (geo.displayRegion.isNotBlank()) append(" GPS=${geo.displayRegion}")
            append(" | ${s.band} ${s.formattedFrequency}")
            if (s.rdsPsName.isNotBlank()) append(" PS='${s.rdsPsName}'")
            if (s.rdsRadioText.isNotBlank()) append(" RT='${s.rdsRadioText.take(28)}'")
        }
    }
}
