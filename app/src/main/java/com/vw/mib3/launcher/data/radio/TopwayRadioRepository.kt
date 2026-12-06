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
import android.util.Log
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
 * Protocol decoded directly from factory `com.tw.radio.apk` (`RadioModel` / `TWUtil`) &
 * `com.tw.service.xt.apk` (`ITWCommandAidl`):
 * - Opens `TWUtil` channels `[0x0109, 0x010a, 0x0301, 0x0401, 0x0402, 0x0404, 0x0405, 0x0406, 0x9e00, 0x9e01]`
 * - Receives:
 *     * `0x0402` -> `arg2` = frequency (10kHz for FM e.g. 9810 = 98.1 MHz; kHz for AM),
 *                   `arg1 & 0xFF` = band/preset slot, `(arg1 >> 16) & 0xFFFF` = RDS PI
 *     * `0x0405` -> `obj as String` = RDS PS (station name)
 *     * `0x0406` -> `obj as String` or `arg2` = RDS RT (RadioText / current song)
 *     * `0x0301` -> `arg1` = Topway hardware audio source (`1` = Radio, `2` = BT/Media, etc.)
 * - Offline-first RDS Artwork & Logo Cache:
 *     * If RDS contains `"Artist - Song"` -> runs through the Apple Music animated cover pipeline
 *       (`TrackCacheDao` + `MotionArtworkFetcher`) and caches `.mp4` locally for offline reuse!
 *     * For the station itself (PS name / frequency) -> fetches & caches station logo permanently in
 *       `RadioStationCacheDao` + `filesDir/radio_logos/` (auto-syncs all `PENDING` stations on Wi-Fi!).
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
        private const val MSG_SOURCE = 0x0301
        private const val MSG_RADIO_STATE = 0x0401
        private const val MSG_RADIO_FREQ = 0x0402
        private const val MSG_RADIO_RDS_FLAG = 0x0404
        private const val MSG_RADIO_RDS_PS = 0x0405
        private const val MSG_RADIO_RDS_RT = 0x0406
        private const val MSG_RADIO_SERVICE = 0x9e00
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

    private var logoObserverJob: Job? = null
    private var rdsTrackObserverJob: Job? = null
    private var wifiLogoSyncJob: Job? = null
    private var isWifiCallbackRegistered = false
    private var radioPacketCount = 0
    private var lastSourceCode = -1

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            syncPendingRadioLogosIfWifi()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                syncPendingRadioLogosIfWifi()
            }
        }
    }

    private val radioHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_SOURCE -> {
                    lastSourceCode = msg.arg1
                    val isRadioSrc = (msg.arg1 == 1)
                    _radioState.update { it.copy(isRadioAudioActive = isRadioSrc) }
                    updateDebug()
                }

                MSG_RADIO_FREQ -> {
                    radioPacketCount++
                    val freq = msg.arg2
                    val slotOrBand = msg.arg1 and 0xFF
                    val piCode = (msg.arg1 ushr 16) and 0xFFFF
                    if (freq > 0) {
                        val isAm = freq in RadioState.AM_MIN_KHZ..RadioState.AM_MAX_KHZ
                        val bandLabel = when {
                            isAm -> if (slotOrBand >= 24) "AM2" else "AM1"
                            slotOrBand in 0..5 -> "FM1"
                            slotOrBand in 6..11 -> "FM2"
                            slotOrBand in 12..17 -> "FM3"
                            else -> if (_radioState.value.isAmBand) "FM1" else _radioState.value.band
                        }
                        val prevFreq = _radioState.value.frequencyRaw
                        val freqChanged = prevFreq != freq
                        val matchingPreset = _radioState.value.presets.indexOfFirst { it.frequencyRaw == freq }
                        _radioState.update { cur ->
                            cur.copy(
                                isHardwareConnected = true,
                                frequencyRaw = freq,
                                isAmBand = isAm,
                                band = bandLabel,
                                rdsPiHex = if (piCode > 0) "%04X".format(piCode) else cur.rdsPiHex,
                                rdsPsName = if (freqChanged) "" else cur.rdsPsName,
                                rdsRadioText = if (freqChanged) "" else cur.rdsRadioText,
                                rdsSongTitle = if (freqChanged) "" else cur.rdsSongTitle,
                                rdsSongArtist = if (freqChanged) "" else cur.rdsSongArtist,
                                animatedArtworkPath = if (freqChanged) null else cur.animatedArtworkPath,
                                activePresetSlot = matchingPreset
                            )
                        }
                        if (freqChanged) {
                            resolveStationLogoForCurrent(bandLabel, freq, "")
                        }
                        updateDebug()
                    }
                }

                MSG_RADIO_RDS_PS -> {
                    radioPacketCount++
                    val ps = (msg.obj as? String)?.trim().orEmpty()
                    if (ps.isNotBlank()) {
                        val cur = _radioState.value
                        val changed = cur.rdsPsName != ps
                        _radioState.update { it.copy(isHardwareConnected = true, rdsPsName = ps) }
                        if (changed) {
                            updatePresetLabelIfMatched(cur.frequencyRaw, ps)
                            resolveStationLogoForCurrent(cur.band, cur.frequencyRaw, ps)
                            checkRdsForSongMetadata(ps, cur.rdsRadioText)
                        }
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

                MSG_RADIO_STATE -> {
                    radioPacketCount++
                    _radioState.update { it.copy(isHardwareConnected = true) }
                    updateDebug()
                }
            }
        }
    }

    fun start() {
        registerWifiCallback()
        if (!twUtil.isOpened) {
            // Exact constructor TWUtil(1) verified in com.eckom.xtlibrary.b.h.d.b.<clinit>
            val opened = twUtil.open(RADIO_CHANNELS, moduleId = RADIO_TW_MODULE_ID)
            if (opened) {
                twUtil.addHandler(HANDLER_NAME, radioHandler)
                _radioState.update { it.copy(isHardwareConnected = true) }
                twUtil.write(MSG_RADIO_STATE, 0, 0)
            }
        }
        updateDebug()
        if (isOnWifiNow()) {
            syncPendingRadioLogosIfWifi()
        }
    }

    fun stop() {
        if (isWifiCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(wifiCallback) }
            isWifiCallbackRegistered = false
        }
        twUtil.close(HANDLER_NAME)
    }

    /**
     * Exact hardware Radio activation sequence verified from com.tw.radio RadioModel.onResume():
     * 1) TWUtil(1).write(0x9e11, 0xc0, 0x01) -> switches Topway DSP/MCU audio source to Radio tuner!
     * 2) TWUtil(1).write(0x9e00, 1)          -> marks Radio UI/service active on MCU!
     * 3) TWUtil(1).write(0x0401, 0, 0)       -> requests current frequency, band & RDS!
     */
    fun activateRadioSource() {
        if (!twUtil.isOpened) start()
        _radioState.update { it.copy(isRadioAudioActive = true) }
        if (twUtil.isOpened) {
            twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
            twUtil.write(MSG_RADIO_SERVICE, 1)
            twUtil.write(MSG_RADIO_STATE, 0, 0)
            radioHandler.postDelayed({
                if (twUtil.isOpened) {
                    twUtil.write(MSG_RADIO_STATE, 0, 0)
                }
            }, 220L)
        }
        commandRepository.radioOpenChannel(_radioState.value.formattedFrequency)
        updateDebug()
    }

    /** Leaves Radio active UI mode and releases hardware Radio audio cleanly (`0x9e11, 0xc0, 0x81`). */
    fun setRadioUiActive(active: Boolean) {
        if (active) {
            activateRadioSource()
        } else {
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
            twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
            twUtil.write(MSG_RADIO_STATE, 2, 1)
        }
        commandRepository.radioSearchNext()
        if (!twUtil.isOpened) stepFrequencyLocally(+1)
    }

    fun seekPrevious() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            twUtil.write(MSG_AUDIO_SOURCE_SWITCH, 0xc0, 0x01)
            twUtil.write(MSG_RADIO_STATE, 2, 0)
        }
        commandRepository.radioSearchPrevious()
        if (!twUtil.isOpened) stepFrequencyLocally(-1)
    }

    fun stepNext() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            // Exact RadioModel.ac() step-up command: write(0x0401, 1, 1)
            twUtil.write(MSG_RADIO_STATE, 1, 1)
        } else {
            tuneToFrequency(computeSteppedFrequency(+1))
        }
        commandRepository.radioNext()
    }

    fun stepPrevious() {
        if (!twUtil.isOpened) start()
        if (twUtil.isOpened) {
            // Exact RadioModel._b() step-down command: write(0x0401, 1, 0)
            twUtil.write(MSG_RADIO_STATE, 1, 0)
        } else {
            tuneToFrequency(computeSteppedFrequency(-1))
        }
        commandRepository.radioPrevious()
    }

    fun toggleBand() {
        if (!twUtil.isOpened) start()
        val cur = _radioState.value
        val nextIsAm = !cur.isAmBand
        val nextBand = if (nextIsAm) "AM1" else "FM1"
        val nextFreq = if (nextIsAm) 1020 else 9810
        if (twUtil.isOpened) {
            // Exact RadioModel.sa() band switch: write(0x0401, 5, bandIndex)
            twUtil.write(MSG_RADIO_STATE, 5, if (nextIsAm) 3 else 0)
        }
        commandRepository.radioBandChange()
        _radioState.update {
            it.copy(
                isAmBand = nextIsAm,
                band = nextBand,
                frequencyRaw = nextFreq,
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
        val cur = _radioState.value
        val clamped = if (cur.isAmBand) {
            ((freqRaw / RadioState.AM_STEP_KHZ) * RadioState.AM_STEP_KHZ)
                .coerceIn(RadioState.AM_MIN_KHZ, RadioState.AM_MAX_KHZ)
        } else {
            ((freqRaw / RadioState.FM_STEP_10KHZ) * RadioState.FM_STEP_10KHZ)
                .coerceIn(RadioState.FM_MIN_10KHZ, RadioState.FM_MAX_10KHZ)
        }
        if (twUtil.isOpened) {
            twUtil.write(MSG_RADIO_FREQ, 0xFF, clamped)
        }
        commandRepository.radioOpenChannel(RadioState.formatFrequency(cur.band, clamped))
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

    fun selectPreset(slot: Int) {
        val preset = _radioState.value.presets.getOrNull(slot) ?: return
        val isAm = preset.band.startsWith("AM", ignoreCase = true)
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
            twUtil.write(MSG_RADIO_FREQ, slot, preset.frequencyRaw)
        }
        commandRepository.radioSetChannel(slot)
        commandRepository.radioOpenChannel(preset.formattedFrequency)
        resolveStationLogoForCurrent(preset.band, preset.frequencyRaw, preset.label)
    }

    fun saveCurrentToPreset(slot: Int) {
        val cur = _radioState.value
        val updated = cur.presets.toMutableList()
        if (slot !in updated.indices) return
        val newPreset = RadioPreset(
            slot = slot,
            band = cur.band,
            frequencyRaw = cur.frequencyRaw,
            label = cur.rdsPsName
        )
        updated[slot] = newPreset
        _radioState.update { it.copy(presets = updated, activePresetSlot = slot) }
        persistPresets(updated)
    }

    fun syncPendingRadioLogosIfWifi() {
        if (!isOnWifiNow()) {
            MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = false)
            return
        }
        if (wifiLogoSyncJob?.isActive == true) return
        wifiLogoSyncJob = scope.launch {
            val pending = radioCacheDao.getPendingStations()
            for (entry in pending) {
                if (!isActive || !isOnWifiNow()) break
                when (val outcome = logoFetcher.fetchAndCacheStationLogo(
                    stationKey = entry.stationKey,
                    stationName = entry.stationName,
                    band = entry.band,
                    frequencyRaw = entry.frequencyKhzOr10Khz
                )) {
                    is RadioLogoResult.Success -> {
                        radioCacheDao.updateStatus(entry.stationKey, RadioCacheStatus.CACHED, outcome.localFilePath)
                    }
                    is RadioLogoResult.Unavailable -> {
                        radioCacheDao.updateStatus(entry.stationKey, RadioCacheStatus.UNAVAILABLE, null)
                    }
                    is RadioLogoResult.TransientError -> {
                        MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = true)
                    }
                }
            }
        }
    }

    /**
     * Resolves station logo strictly offline-first from Room (`RadioStationCacheEntity`) and queues
     * `PENDING` when offline so it downloads automatically as soon as Wi-Fi connects.
     */
    private fun resolveStationLogoForCurrent(band: String, freqRaw: Int, rdsName: String) {
        val cleanBand = if (band.uppercase(Locale.US).startsWith("AM")) "AM" else "FM"
        val key = RadioStationCacheEntity.buildKey(cleanBand, freqRaw, rdsName)
        logoObserverJob?.cancel()

        scope.launch {
            val existing = radioCacheDao.getByKey(key)
                ?: radioCacheDao.getLatestCachedByFrequency(cleanBand, freqRaw)

            if (existing != null && existing.status == RadioCacheStatus.CACHED && !existing.logoLocalPath.isNullOrBlank()) {
                val file = File(existing.logoLocalPath)
                if (file.exists()) {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        _radioState.update { it.copy(stationLogoBitmap = bmp) }
                        return@launch
                    }
                }
            } else {
                _radioState.update { it.copy(stationLogoBitmap = null) }
            }

            if (rdsName.isNotBlank() || freqRaw > 0) {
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
                if (isOnWifiNow()) {
                    syncPendingRadioLogosIfWifi()
                } else {
                    MotionArtworkWorker.enqueueWifiOnlySync(context, replaceExisting = false)
                }
            }
        }

        logoObserverJob = scope.launch {
            radioCacheDao.observeByKey(key).collect { entry ->
                val path = entry?.logoLocalPath
                if (entry?.status == RadioCacheStatus.CACHED && !path.isNullOrBlank() && File(path).exists()) {
                    val bmp = BitmapFactory.decodeFile(path)
                    if (bmp != null && _radioState.value.frequencyRaw == freqRaw) {
                        _radioState.update { it.copy(stationLogoBitmap = bmp) }
                    }
                }
            }
        }
    }

    /**
     * Parses RDS RadioText / PS for song info (e.g. "Coldplay - Viva La Vida", "Now: Artist / Song")
     * and feeds it into the offline-first Apple Music Animated Cover cache!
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
                            localFilePath = null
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
                existing.status == TrackCacheStatus.PENDING -> true
                else -> false
            }

            if (needsFetch) {
                if (isOnWifiNow()) {
                    when (val res = motionFetcher.fetchAndCache(trackKey, title, artist, "")) {
                        is MotionArtworkResult.Success -> {
                            trackCacheDao.updateStatus(trackKey, TrackCacheStatus.CACHED, res.localFilePath)
                        }
                        is MotionArtworkResult.Unavailable -> {
                            trackCacheDao.updateStatus(trackKey, TrackCacheStatus.UNAVAILABLE, null)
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
                val path = entry?.localFilePath
                val ok = entry?.status == TrackCacheStatus.CACHED &&
                    !path.isNullOrBlank() &&
                    File(path).exists()
                if (ok && _radioState.value.rdsSongTitle.equals(title, ignoreCase = true)) {
                    _radioState.update { it.copy(animatedArtworkPath = path) }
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
        val cur = _radioState.value.presets
        val idx = cur.indexOfFirst { it.frequencyRaw == freqRaw }
        if (idx >= 0 && cur[idx].label != label) {
            val copy = cur.toMutableList()
            copy[idx] = copy[idx].copy(label = label)
            _radioState.update { it.copy(presets = copy) }
            persistPresets(copy)
        }
    }

    private fun loadSavedPresets(): List<RadioPreset> {
        return RadioState.DEFAULT_FM_PRESETS.map { def ->
            val freq = presetPrefs.getInt("preset_${def.slot}_freq", def.frequencyRaw)
            val band = presetPrefs.getString("preset_${def.slot}_band", def.band) ?: def.band
            val label = presetPrefs.getString("preset_${def.slot}_label", def.label) ?: ""
            RadioPreset(def.slot, band, freq, label)
        }
    }

    private fun persistPresets(presets: List<RadioPreset>) {
        val ed = presetPrefs.edit()
        presets.forEach { p ->
            ed.putInt("preset_${p.slot}_freq", p.frequencyRaw)
            ed.putString("preset_${p.slot}_band", p.band)
            ed.putString("preset_${p.slot}_label", p.label)
        }
        ed.apply()
    }

    private fun registerWifiCallback() {
        if (isWifiCallbackRegistered) return
        val cm = connectivityManager ?: return
        try {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(req, wifiCallback)
            isWifiCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun isOnWifiNow(): Boolean {
        val cm = connectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun updateDebug() {
        val s = _radioState.value
        _radioDebug.value = buildString {
            append(if (twUtil.isOpened) "Radio TWUtil OK" else "Radio TWUtil OFF (${twUtil.lastError ?: "N/A"})")
            append(" | pkts=$radioPacketCount src=$lastSourceCode")
            append(" | ${s.band} ${s.formattedFrequency}")
            if (s.rdsPsName.isNotBlank()) append(" PS='${s.rdsPsName}'")
            if (s.rdsRadioText.isNotBlank()) append(" RT='${s.rdsRadioText.take(28)}'")
        }
    }
}
