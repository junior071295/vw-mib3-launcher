package com.vw.mib3.launcher.data.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.vw.mib3.launcher.data.topway.TopwayCommandRepository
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class AutoEqTarget(
    val id: String,
    val label: String,
    val targetDb: List<Float> // 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz
) {
    // Harman-inspired automotive target curves (warm, smooth, zero harshness)
    VW_BALANCED(
        id = "vw_balanced",
        label = "VW Equilibrado",
        targetDb = listOf(1.2f, 1.8f, 1.2f, 0.3f, 0.0f, 0.0f, 0.0f, -0.3f, -0.8f, -1.5f)
    ),
    GTI_BASS(
        id = "gti_bass",
        label = "GTI Bass",
        targetDb = listOf(2.2f, 3.0f, 2.0f, 0.5f, -0.4f, 0.0f, 0.3f, 0.5f, 0.8f, 0.0f)
    ),
    VOCAL_CLARITY(
        id = "vocal_clarity",
        label = "Voces Claras",
        targetDb = listOf(0.0f, 0.6f, 0.4f, 0.0f, 0.5f, 1.4f, 1.8f, 1.2f, 0.4f, -0.4f)
    );

    companion object {
        fun fromId(id: String?): AutoEqTarget = entries.firstOrNull { it.id == id } ?: VW_BALANCED
    }
}

data class CabinAutoEqState(
    val isEnabled: Boolean = false,
    val isDynamicVolumeEq: Boolean = true,
    val isCalibrating: Boolean = false,
    val activeBandIndex: Int = -1,
    val activePassIndex: Int = 0, // 0 = idle, 1..4 = FL/FR/RL/RR, 5..9 = 5 volume steps
    val totalPasses: Int = 9,
    val activeChannelLabel: String = "",
    val progress: Float = 0f,
    val currentSystemVolume: Int = -1,
    val maxSystemVolume: Int = 36,
    val dynamicModeLabel: String = "Equilibrado",
    val statusMessage: String = "Estaciona en silencio y pulsa Calibrar (4 canales + 5 volúmenes)",
    val selectedTarget: AutoEqTarget = AutoEqTarget.VW_BALANCED,
    val liveSpectrumDb: List<Float> = List(10) { -65f },
    val measuredCurveDb: List<Float> = List(10) { 0f },
    val saturationScore: List<Float> = List(10) { 0f }, // 0.0 (clean) .. 1.0 (heavy saturation/THD)
    val saturationOnsetFrac: List<Float> = List(10) { 0.85f }, // Volume % where saturation starts
    val baseGainsDb: List<Float> = List(10) { 0f }, // Calibrated/manual base curve @ medium volume
    val appliedGainsDb: List<Float> = List(10) { 0f }, // Live curve currently active on hardware DSP
    val hasCalibration: Boolean = false,
    val dspChipLabel: String = "Detectando DSP..."
)

/**
 * 4-Channel + 5-Step Real-Volume Automotive Cabin Auto-EQ & Live Dynamic Volume EQ Engine:
 *
 * 1. **Phase 1 — 4-Channel Speaker-by-Speaker Isolation (`FL → FR → RL → RR`)**:
 *    - Isolates each door speaker via ROHM BU32107 hardware Fader/Balance (`0x0101, 42/43`) + Stereo L/R
 *      `AudioTrack` panning to eliminate inter-speaker comb-filtering at the cabin microphone.
 * 2. **Phase 2 — 5-Step Real System Volume Saturation Scan (`25% → 45% → 65% → 82% → 95%`)**:
 *    - Steps real TS10 hardware volume via `TopwayCommandRepository.setVolumeValue()`, measuring
 *      per-band compression & 2nd/3rd harmonic THD (with automatic 95% speaker protection).
 *    - ALWAYS restores original volume and Fader/Balance in `finally {}`.
 * 3. **Live System Volume Supervision (Dynamic EQ)**:
 *    - Continuously monitors TS10 volume (`onSystemVolume` + `AudioManager`) and smoothly morphs the
 *      ROHM BU32107 10-band EQ between low-volume *Loudness Suave*, mid-volume *Óptimo*, and
 *      high/max-volume *Anti-Saturación*.
 */
class CabinAutoEqEngine(
    private val context: Context,
    private val dspController: TopwayHardwareDspController,
    private val commandRepository: TopwayCommandRepository
) {
    companion object {
        private const val TAG = "CabinAutoEqEngine"
        private const val SAMPLE_RATE = 44100
        private const val FFT_SIZE = 4096
        private const val MAX_CUT_DB = -6.5f
        private const val MAX_HEADROOM_PEAK_DB = 2.5f
        private const val DYN_PREFS_NAME = "vw_autoeq_dynamic_v1"

        val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

        // Realistic automotive head-unit electret mic roll-off compensation (dB)
        private val MIC_COMPENSATION_DB = floatArrayOf(
            -9.5f, -5.0f, -2.0f, -0.5f, 0.0f, 0.0f, 0.0f, -0.8f, -2.5f, -6.5f
        )

        // Trust weight for mic frequency response per band:
        // Voice electret mics are accurate in 125 Hz..4 kHz, less accurate at extreme sub-bass & 16 kHz.
        private val MIC_TRUST_WEIGHT = floatArrayOf(
            0.25f, 0.50f, 0.85f, 1.0f, 1.0f, 1.0f, 1.0f, 0.90f, 0.60f, 0.30f
        )

        // Safe per-band maximum boost ceilings (dB) at medium volume
        private val MAX_BOOST_PER_BAND_DB = floatArrayOf(
            1.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.0f, 1.5f
        )

        // Gentle Fletcher-Munson loudness contour added progressively below 38% volume
        private val LOW_VOL_LOUDNESS_DB = floatArrayOf(
            1.0f, 2.0f, 1.4f, 0.4f, 0.0f, 0.0f, 0.0f, 0.4f, 1.0f, 1.2f
        )

        // Default high-volume excursion protection weights (strongest on sub-bass/mid-bass door speakers)
        private val HIGH_VOL_EXCURSION_CUT_DB = floatArrayOf(
            -4.5f, -3.8f, -2.2f, -1.0f, -0.5f, -0.5f, -0.8f, -1.2f, -1.5f, -1.5f
        )

        private data class SpeakerChannel(
            val index: Int,
            val code: String,
            val label: String,
            val fader: Int,    // ROHM 0=Front, 9=Center, 18=Rear
            val balance: Int,  // ROHM 0=Left, 9=Center, 18=Right
            val leftGain: Double,
            val rightGain: Double
        )

        private val SPEAKER_CHANNELS = listOf(
            SpeakerChannel(1, "FL", "Frontal Izq.", fader = 0, balance = 0, leftGain = 1.0, rightGain = 0.0),
            SpeakerChannel(2, "FR", "Frontal Der.", fader = 0, balance = 18, leftGain = 0.0, rightGain = 1.0),
            SpeakerChannel(3, "RL", "Trasera Izq.", fader = 18, balance = 0, leftGain = 1.0, rightGain = 0.0),
            SpeakerChannel(4, "RR", "Trasera Der.", fader = 18, balance = 18, leftGain = 0.0, rightGain = 1.0)
        )

        private data class VolumeStep(
            val index: Int,
            val label: String,
            val volumeFraction: Float, // 0.25 .. 0.95 of real system maxVolume
            val digitalAmp: Double,    // Clean digital headroom
            val bandDurationMs: Long,
            val settleMs: Long
        )

        // 5 real system volume steps (25% -> 85% with -6 dBFS sine = same continuous RMS power as 100% music,
        // avoiding TS10 12V amp brownout / thermal protection during continuous sine tones!)
        private val VOLUME_STEPS = listOf(
            VolumeStep(1, "Vol 1/5 · 25% (Suave)", 0.25f, 0.35, 290L, 85L),
            VolumeStep(2, "Vol 2/5 · 42% (Normal)", 0.42f, 0.38, 300L, 90L),
            VolumeStep(3, "Vol 3/5 · 58% (Medio-Alto)", 0.58f, 0.42, 300L, 90L),
            VolumeStep(4, "Vol 4/5 · 72% (Alto)", 0.72f, 0.45, 300L, 90L),
            VolumeStep(5, "Vol 5/5 · 85% (Máximo seguro)", 0.85f, 0.48, 290L, 90L)
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val dynPrefs = context.getSharedPreferences(DYN_PREFS_NAME, Context.MODE_PRIVATE)
    private var calibrationJob: Job? = null
    private var dynamicApplyJob: Job? = null
    private var volumeReceiverRegistered = false

    private val _state = MutableStateFlow(CabinAutoEqState())
    val state: StateFlow<CabinAutoEqState> = _state.asStateFlow()

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val am = audioManager ?: return
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxV = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(15)
            onObservedSystemVolume(cur, maxV)
        }
    }

    init {
        loadDynamicPrefs()
        val initMax = 30
        val initVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 15
        _state.update { it.copy(currentSystemVolume = initVol, maxSystemVolume = initMax) }

        scope.launch {
            dspController.dspStatus.collect { status ->
                _state.update { it.copy(dspChipLabel = status) }
            }
        }
        // Observe DIRECT Topway TS10 MCU hardware volume (TWUtil 0x0203)
        scope.launch {
            dspController.systemVolume.collect { vol ->
                if (vol >= 0) {
                    val maxV = max(_state.value.maxSystemVolume, max(30, vol))
                    onObservedSystemVolume(vol, maxV)
                }
            }
        }
        // Secondary observer via com.tw.service.xt AIDL
        scope.launch {
            commandRepository.state.collect { cmdState ->
                if (cmdState.systemVolume >= 0) {
                    val maxV = max(_state.value.maxSystemVolume, max(30, cmdState.systemVolume))
                    onObservedSystemVolume(cmdState.systemVolume, maxV)
                }
            }
        }
        registerVolumeReceiver()
    }

    private fun registerVolumeReceiver() {
        if (volumeReceiverRegistered) return
        try {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(volumeReceiver, filter)
            }
            volumeReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun loadDynamicPrefs() {
        val dynEnabled = dynPrefs.getBoolean("dynamic_vol_eq", true)
        val satCsv = dynPrefs.getString("sat_scores", null)
        val onsetCsv = dynPrefs.getString("sat_onsets", null)
        val satList = satCsv?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 10 }
            ?: List(10) { 0f }
        val onsetList = onsetCsv?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 10 }
            ?: List(10) { 0.85f }
        _state.update {
            it.copy(
                isDynamicVolumeEq = dynEnabled,
                saturationScore = satList,
                saturationOnsetFrac = onsetList
            )
        }
    }

    private fun saveDynamicPrefs(
        dynEnabled: Boolean = _state.value.isDynamicVolumeEq,
        satList: List<Float> = _state.value.saturationScore,
        onsetList: List<Float> = _state.value.saturationOnsetFrac
    ) {
        dynPrefs.edit()
            .putBoolean("dynamic_vol_eq", dynEnabled)
            .putString("sat_scores", satList.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) })
            .putString("sat_onsets", onsetList.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) })
            .apply()
    }

    fun startDsp() {
        dspController.start()
        commandRepository.requestVolume()
    }

    private fun onObservedSystemVolume(volume: Int, maxVol: Int) {
        val prev = _state.value
        val changed = volume != prev.currentSystemVolume || maxVol != prev.maxSystemVolume
        if (!changed) return

        val volFrac = (volume.toFloat() / maxVol.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val modeLabel = when {
            !prev.isDynamicVolumeEq -> "Fijo"
            volume <= 0 -> "Silencio"
            volFrac < 0.38f -> "Loudness Suave"
            volFrac <= 0.65f -> "Óptimo"
            else -> "Anti-Saturación"
        }

        if (prev.isCalibrating) {
            _state.update {
                it.copy(currentSystemVolume = volume, maxSystemVolume = maxVol, dynamicModeLabel = modeLabel)
            }
            return
        }

        val liveGains = if (prev.isDynamicVolumeEq && prev.isEnabled) {
            computeDynamicGainsAtVolume(
                baseGainsDb = prev.baseGainsDb,
                saturationScore = prev.saturationScore,
                saturationOnsetFrac = prev.saturationOnsetFrac,
                volFrac = volFrac,
                isMuted = volume <= 0
            )
        } else {
            prev.baseGainsDb
        }

        _state.update {
            it.copy(
                currentSystemVolume = volume,
                maxSystemVolume = maxVol,
                dynamicModeLabel = modeLabel,
                appliedGainsDb = liveGains
            )
        }

        if (prev.isEnabled && prev.isDynamicVolumeEq) {
            // Debounce rapid volume knob turns so we send one crisp update to ROHM DSP
            dynamicApplyJob?.cancel()
            dynamicApplyJob = scope.launch {
                delay(45L)
                val latest = _state.value
                if (!latest.isCalibrating && latest.isEnabled) {
                    dspController.apply10BandGains(latest.appliedGainsDb, true)
                }
            }
        }
    }

    fun setDynamicVolumeEq(enabled: Boolean) {
        saveDynamicPrefs(dynEnabled = enabled)
        val cur = _state.value
        val volFrac = (cur.currentSystemVolume.coerceAtLeast(0).toFloat() /
            cur.maxSystemVolume.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val liveGains = if (enabled && cur.isEnabled) {
            computeDynamicGainsAtVolume(
                baseGainsDb = cur.baseGainsDb,
                saturationScore = cur.saturationScore,
                saturationOnsetFrac = cur.saturationOnsetFrac,
                volFrac = volFrac,
                isMuted = cur.currentSystemVolume <= 0
            )
        } else {
            cur.baseGainsDb
        }
        val modeLabel = if (!enabled) "Fijo" else when {
            volFrac < 0.38f -> "Loudness Suave"
            volFrac <= 0.65f -> "Óptimo"
            else -> "Anti-Saturación"
        }
        _state.update {
            it.copy(
                isDynamicVolumeEq = enabled,
                dynamicModeLabel = modeLabel,
                appliedGainsDb = liveGains
            )
        }
        if (cur.isEnabled) {
            dspController.apply10BandGains(liveGains, true)
        }
    }

    fun hydrateFromPrefs(
        enabled: Boolean,
        targetId: String,
        gainsDb: List<Float>,
        measuredDb: List<Float>
    ) {
        val target = AutoEqTarget.fromId(targetId)
        val cleanBase = if (gainsDb.size == 10) gainsDb else List(10) { 0f }
        val cleanMeasured = if (measuredDb.size == 10) measuredDb else List(10) { 0f }
        val hasCal = cleanBase.any { abs(it) > 0.05f } || cleanMeasured.any { abs(it) > 0.05f }
        val cur = _state.value
        val volFrac = (cur.currentSystemVolume.coerceAtLeast(0).toFloat() /
            cur.maxSystemVolume.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val liveGains = if (enabled && cur.isDynamicVolumeEq) {
            computeDynamicGainsAtVolume(
                baseGainsDb = cleanBase,
                saturationScore = cur.saturationScore,
                saturationOnsetFrac = cur.saturationOnsetFrac,
                volFrac = volFrac,
                isMuted = cur.currentSystemVolume <= 0
            )
        } else {
            cleanBase
        }
        _state.update {
            it.copy(
                isEnabled = enabled,
                selectedTarget = target,
                baseGainsDb = cleanBase,
                appliedGainsDb = liveGains,
                measuredCurveDb = cleanMeasured,
                hasCalibration = hasCal
            )
        }
        dspController.apply10BandGains(liveGains, enabled)
    }

    fun setEnabled(enabled: Boolean) {
        val cur = _state.value
        val volFrac = (cur.currentSystemVolume.coerceAtLeast(0).toFloat() /
            cur.maxSystemVolume.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val liveGains = if (enabled && cur.isDynamicVolumeEq) {
            computeDynamicGainsAtVolume(
                baseGainsDb = cur.baseGainsDb,
                saturationScore = cur.saturationScore,
                saturationOnsetFrac = cur.saturationOnsetFrac,
                volFrac = volFrac,
                isMuted = cur.currentSystemVolume <= 0
            )
        } else {
            cur.baseGainsDb
        }
        _state.update { it.copy(isEnabled = enabled, appliedGainsDb = liveGains) }
        dspController.apply10BandGains(liveGains, enabled)
    }

    fun setTarget(target: AutoEqTarget, onPersist: (List<Float>) -> Unit) {
        val cur = _state.value
        val updatedBase = if (cur.hasCalibration) {
            computeBaseAcousticEq(cur.measuredCurveDb, cur.saturationScore, target)
        } else {
            cur.baseGainsDb
        }
        val volFrac = (cur.currentSystemVolume.coerceAtLeast(0).toFloat() /
            cur.maxSystemVolume.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val liveGains = if (cur.isDynamicVolumeEq && cur.isEnabled) {
            computeDynamicGainsAtVolume(
                baseGainsDb = updatedBase,
                saturationScore = cur.saturationScore,
                saturationOnsetFrac = cur.saturationOnsetFrac,
                volFrac = volFrac,
                isMuted = cur.currentSystemVolume <= 0
            )
        } else {
            updatedBase
        }
        _state.update {
            it.copy(
                selectedTarget = target,
                baseGainsDb = updatedBase,
                appliedGainsDb = liveGains
            )
        }
        if (cur.isEnabled) {
            dspController.apply10BandGains(liveGains, true)
        }
        onPersist(updatedBase)
    }

    fun setBandGain(bandIndex: Int, gainDb: Float): List<Float> {
        val cur = _state.value
        val clamped = gainDb.coerceIn(-10.0f, 10.0f)
        // Adjust the base curve by the delta tapped by the user so Dynamic EQ keeps working around it
        val delta = clamped - cur.appliedGainsDb.getOrElse(bandIndex) { 0f }
        val updatedBase = cur.baseGainsDb.toMutableList()
        if (bandIndex in updatedBase.indices) {
            updatedBase[bandIndex] = (updatedBase[bandIndex] + delta).coerceIn(-10.0f, 10.0f)
        }
        val updatedApplied = cur.appliedGainsDb.toMutableList()
        if (bandIndex in updatedApplied.indices) {
            updatedApplied[bandIndex] = clamped
        }
        _state.update {
            it.copy(
                baseGainsDb = updatedBase,
                appliedGainsDb = updatedApplied,
                isEnabled = true
            )
        }
        dspController.apply10BandGains(updatedApplied, true)
        return updatedBase
    }

    fun resetToFlat(): List<Float> {
        val flat = List(10) { 0f }
        val defaultOnsets = List(10) { 0.85f }
        saveDynamicPrefs(satList = flat, onsetList = defaultOnsets)
        _state.update {
            it.copy(
                baseGainsDb = flat,
                appliedGainsDb = flat,
                measuredCurveDb = flat,
                saturationScore = flat,
                saturationOnsetFrac = defaultOnsets,
                hasCalibration = false,
                isEnabled = false,
                statusMessage = "Ecualizador restablecido a plano (0 dB)"
            )
        }
        dspController.apply10BandGains(flat, false)
        return flat
    }

    fun cancelCalibration() {
        calibrationJob?.cancel()
        calibrationJob = null
        val cur = _state.value
        _state.update {
            it.copy(
                isCalibrating = false,
                activeBandIndex = -1,
                activePassIndex = 0,
                progress = 0f,
                statusMessage = "Calibración cancelada (volumen restaurado)"
            )
        }
        dspController.apply10BandGains(cur.appliedGainsDb, cur.isEnabled)
    }

    private fun readCurrentSystemVolume(): Pair<Int, Int> {
        val mcuVol = dspController.systemVolume.value
        val cmdVol = commandRepository.state.value.systemVolume
        val amMax = (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 30).coerceAtLeast(15)
        val amVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 15
        val curVol = when {
            mcuVol >= 0 -> mcuVol
            cmdVol >= 0 -> cmdVol
            else -> amVol
        }
        val maxVol = max(30, max(curVol, if (mcuVol >= 0 || cmdVol >= 0) 30 else amMax))
        return curVol to maxVol
    }

    private fun setSystemVolume(targetVol: Int, maxVol: Int) {
        val clamped = targetVol.coerceIn(1, maxVol)
        // Call BOTH com.tw.service.xt AIDL (proven working on TS10!) AND direct TWUtil 0x0203
        val usedAidl = commandRepository.setVolumeValue(clamped)
        val usedDirectTw = dspController.setHardwareVolume(clamped)
        if (!usedAidl && !usedDirectTw) {
            try {
                val amMax = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: maxVol
                val amTarget = ((clamped.toFloat() / maxVol) * amMax).roundToInt().coerceIn(1, amMax)
                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, amTarget, 0)
            } catch (_: Throwable) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startCalibration(onCompleted: (gainsDb: List<Float>, measuredDb: List<Float>) -> Unit) {
        if (_state.value.isCalibrating) return
        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            _state.update {
                it.copy(statusMessage = "Falta permiso de Micrófono: actívalo arriba en Permisos")
            }
            return
        }

        calibrationJob?.cancel()
        calibrationJob = scope.launch {
            var audioTrack: AudioTrack? = null
            var audioRecord: AudioRecord? = null
            val (originalVol, maxVol) = readCurrentSystemVolume()
            val (origFader, origBalance) = dspController.getSavedFaderBalance()
            var volumeModified = false
            var faderModified = false
            try {
                // Flatten DSP during sweep so we measure true cabin acoustics + real speaker saturation
                dspController.apply10BandGains(List(10) { 0f }, false)
                val liveBands = MutableList(10) { -65f }
                val totalPassesCount = SPEAKER_CHANNELS.size + VOLUME_STEPS.size
                _state.update {
                    it.copy(
                        isCalibrating = true,
                        activeBandIndex = -1,
                        activePassIndex = 0,
                        totalPasses = totalPassesCount,
                        activeChannelLabel = "",
                        progress = 0f,
                        liveSpectrumDb = liveBands.toList(),
                        saturationScore = List(10) { 0f },
                        statusMessage = "Midiendo ruido ambiente de cabina..."
                    )
                }

                // Stereo AudioTrack so Phase 1 can physically isolate Left-only / Right-only per door speaker
                val trackMinBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(8192)

                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(trackMinBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                val recMinBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FFT_SIZE * 2)

                audioRecord = createCabinAudioRecord(recMinBuf * 2)
                if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    _state.update {
                        it.copy(
                            isCalibrating = false,
                            activeBandIndex = -1,
                            activePassIndex = 0,
                            activeChannelLabel = "",
                            statusMessage = "No se pudo abrir el micrófono de cabina"
                        )
                    }
                    return@launch
                }

                audioTrack.play()
                audioRecord.startRecording()

                val pcmBuf = ShortArray(FFT_SIZE)
                val real = DoubleArray(FFT_SIZE)
                val imag = DoubleArray(FFT_SIZE)
                val hann = DoubleArray(FFT_SIZE) { i ->
                    0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
                }

                // --- Step 0: Ambient noise floor (~450 ms, non-blocking!) ---
                val noiseFloorDb = DoubleArray(10) { -75.0 }
                val noiseStart = System.currentTimeMillis()
                val noiseSum = DoubleArray(10) { 0.0 }
                var noiseFrames = 0
                var noiseFilled = 0
                while (isActive && System.currentTimeMillis() - noiseStart < 450L) {
                    val read = audioRecord.read(
                        pcmBuf,
                        noiseFilled,
                        FFT_SIZE - noiseFilled,
                        AudioRecord.READ_NON_BLOCKING
                    )
                    if (read <= 0) {
                        delay(12L)
                        continue
                    }
                    noiseFilled += read
                    if (noiseFilled < FFT_SIZE) continue
                    noiseFilled = 0
                    for (i in 0 until FFT_SIZE) {
                        real[i] = (pcmBuf[i] / 32768.0) * hann[i]
                        imag[i] = 0.0
                    }
                    fftRadix2(real, imag)
                    for (b in 0 until 10) {
                        val f = TopwayHardwareDspController.BAND_FREQS_HZ[b].toDouble()
                        noiseSum[b] += extractNarrowBandDb(real, imag, SAMPLE_RATE, f)
                    }
                    noiseFrames++
                }
                if (noiseFrames > 0) {
                    for (b in 0 until 10) {
                        noiseFloorDb[b] = noiseSum[b] / noiseFrames.toDouble()
                    }
                }

                val totalBandSteps = totalPassesCount * 10
                var completedSteps = 0

                // =========================================================================
                // PHASE 1: 4-Channel Individual Speaker Isolation (FL -> FR -> RL -> RR)
                // Eliminates Left/Right & Front/Rear comb-filtering at the cabin microphone!
                // =========================================================================
                val chMeasuredDb = Array(SPEAKER_CHANNELS.size) { DoubleArray(10) { -75.0 } }
                val chValid = Array(SPEAKER_CHANNELS.size) { BooleanArray(10) { false } }
                val chCalVol = (maxVol * 0.50f).roundToInt().coerceIn(4, maxVol)
                setSystemVolume(chCalVol, maxVol)
                volumeModified = true
                delay(180L)

                val chBandDurationMs = 240L
                val chSettleMs = 80L
                val chTotalSamples = ((SAMPLE_RATE * chBandDurationMs) / 1000L).toInt()
                val chFadeSamples = (SAMPLE_RATE * 0.03).toInt()

                for ((cIdx, ch) in SPEAKER_CHANNELS.withIndex()) {
                    if (!isActive) break
                    dspController.setFaderBalance(ch.fader, ch.balance)
                    faderModified = true
                    delay(140L) // Let ROHM fader/balance mute ramp settle

                    for (b in 0 until 10) {
                        if (!isActive) break
                        val freqHz = TopwayHardwareDspController.BAND_FREQS_HZ[b].toDouble()
                        val label = BAND_LABELS[b]
                        _state.update {
                            it.copy(
                                activePassIndex = ch.index,
                                activeBandIndex = b,
                                activeChannelLabel = ch.code,
                                currentSystemVolume = chCalVol,
                                maxSystemVolume = maxVol,
                                progress = completedSteps.toFloat() / totalBandSteps.toFloat(),
                                statusMessage = "Canal ${ch.index}/4 · ${ch.label} (${ch.code}) · $label Hz"
                            )
                        }

                        val comfortTaper = when {
                            freqHz <= 125.0 -> 1.0
                            freqHz <= 2000.0 -> 0.88
                            else -> 0.65
                        }
                        val amp = (0.58 * comfortTaper).coerceAtMost(0.90)
                        val ampRefDb = 20.0 * log10(comfortTaper)

                        val toneJob = launch(Dispatchers.IO) {
                            try {
                                val stereoChunk = ShortArray(2048) // 1024 stereo frames
                                var phase = 0.0
                                var sampleIdx = 0
                                val toneDeadline = System.currentTimeMillis() + chBandDurationMs + 250L
                                while (isActive && sampleIdx < chTotalSamples && System.currentTimeMillis() < toneDeadline) {
                                    val frames = min(1024, chTotalSamples - sampleIdx)
                                    for (i in 0 until frames) {
                                        val n = sampleIdx + i
                                        val env = when {
                                            n < chFadeSamples -> 0.5 * (1.0 - cos(PI * n / chFadeSamples))
                                            n > chTotalSamples - chFadeSamples ->
                                                0.5 * (1.0 - cos(PI * (chTotalSamples - n) / chFadeSamples))
                                            else -> 1.0
                                        }
                                        val t = n.toDouble() / SAMPLE_RATE.toDouble()
                                        val instFreq = freqHz * (1.0 + 0.06 * sin(2.0 * PI * 6.0 * t))
                                        phase += 2.0 * PI * instFreq / SAMPLE_RATE.toDouble()
                                        if (phase > 2.0 * PI) phase -= 2.0 * PI
                                        val s = sin(phase) * amp * env
                                        val lPcm = (s * ch.leftGain * Short.MAX_VALUE)
                                            .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                        val rPcm = (s * ch.rightGain * Short.MAX_VALUE)
                                            .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                        stereoChunk[i * 2] = lPcm
                                        stereoChunk[i * 2 + 1] = rPcm
                                    }
                                    var offset = 0
                                    val totalShorts = frames * 2
                                    while (isActive && offset < totalShorts && System.currentTimeMillis() < toneDeadline) {
                                        val w = audioTrack.write(
                                            stereoChunk,
                                            offset,
                                            totalShorts - offset,
                                            AudioTrack.WRITE_NON_BLOCKING
                                        )
                                        if (w < 0) break
                                        if (w == 0) {
                                            delay(8L)
                                        } else {
                                            offset += w
                                        }
                                    }
                                    sampleIdx += frames
                                }
                            } catch (t: Throwable) {
                                Log.w(TAG, "Phase 1 toneJob interrupted", t)
                            }
                        }

                        val bandStart = System.currentTimeMillis()
                        var sumDb = 0.0
                        var frameCount = 0
                        var pcmFilled = 0
                        while (isActive) {
                            val elapsed = System.currentTimeMillis() - bandStart
                            if (elapsed >= chBandDurationMs) break
                            val read = audioRecord.read(
                                pcmBuf,
                                pcmFilled,
                                FFT_SIZE - pcmFilled,
                                AudioRecord.READ_NON_BLOCKING
                            )
                            if (read < 0) break
                            if (read == 0) {
                                delay(10L)
                                continue
                            }
                            pcmFilled += read
                            if (pcmFilled < FFT_SIZE) continue
                            pcmFilled = 0

                            for (i in 0 until FFT_SIZE) {
                                real[i] = (pcmBuf[i] / 32768.0) * hann[i]
                                imag[i] = 0.0
                            }
                            fftRadix2(real, imag)

                            val fundPower = extractNarrowBandPower(real, imag, SAMPLE_RATE, freqHz)
                            val normalizedFrameDb = (10.0 * log10(fundPower + 1e-12) - ampRefDb)
                                .takeIf { it.isFinite() } ?: -65.0
                            liveBands[b] = normalizedFrameDb.toFloat().coerceIn(-75f, 10f)
                            val subProgress = (elapsed.toFloat() / chBandDurationMs.toFloat()).coerceIn(0f, 1f)
                            _state.update {
                                it.copy(
                                    progress = (completedSteps + subProgress) / totalBandSteps.toFloat(),
                                    liveSpectrumDb = liveBands.toList()
                                )
                            }
                            if (elapsed >= chSettleMs) {
                                sumDb += normalizedFrameDb
                                frameCount++
                            }
                        }
                        if (withTimeoutOrNull(chBandDurationMs + 300L) { toneJob.join() } == null) {
                            toneJob.cancel()
                        }
                        if (frameCount > 0) {
                            val avg = (sumDb / frameCount.toDouble()).takeIf { it.isFinite() } ?: -65.0
                            chMeasuredDb[cIdx][b] = avg
                            chValid[cIdx][b] = true
                            liveBands[b] = avg.toFloat().coerceIn(-75f, 10f)
                        }
                        completedSteps++
                    }
                }

                // Restore user's Fader & Balance before Phase 2 (5-volume full-cabin saturation scan)
                dspController.setFaderBalance(origFader, origBalance)
                faderModified = false
                delay(140L)

                // =========================================================================
                // PHASE 2: 5-Step Real System Volume Saturation Scan (25% -> 45% -> 65% -> 82% -> 95%)
                // =========================================================================
                val numSteps = VOLUME_STEPS.size
                val stepMeasuredDb = Array(numSteps) { DoubleArray(10) { -75.0 } }
                val stepThdRatio = Array(numSteps) { DoubleArray(10) { 0.0 } }
                val stepValid = Array(numSteps) { BooleanArray(10) { false } }
                val bandProtectedSkip = BooleanArray(10) { false }

                for ((sIdx, step) in VOLUME_STEPS.withIndex()) {
                    if (!isActive) break
                    val targetSysVol = (maxVol * step.volumeFraction).roundToInt().coerceIn(2, maxVol)
                    setSystemVolume(targetSysVol, maxVol)
                    volumeModified = true
                    delay(200L) // Let MCU volume ramp settle cleanly

                    val totalSamplesPerBand = ((SAMPLE_RATE * step.bandDurationMs) / 1000L).toInt()
                    val fadeSamples = (SAMPLE_RATE * 0.035).toInt()

                    for (b in 0 until 10) {
                        if (!isActive) break
                        val freqHz = TopwayHardwareDspController.BAND_FREQS_HZ[b].toDouble()
                        val label = BAND_LABELS[b]

                        // Speaker protection: if this band already hit heavy saturation/THD at Step 4 (82%),
                        // skip testing it at Step 5 (95%) so we never abuse the door speakers!
                        if (sIdx == numSteps - 1 && bandProtectedSkip[b]) {
                            stepMeasuredDb[sIdx][b] = stepMeasuredDb[sIdx - 1][b]
                            stepThdRatio[sIdx][b] = max(stepThdRatio[sIdx - 1][b], 0.35)
                            stepValid[sIdx][b] = true
                            completedSteps++
                            continue
                        }

                        _state.update {
                            it.copy(
                                activePassIndex = SPEAKER_CHANNELS.size + step.index,
                                activeBandIndex = b,
                                activeChannelLabel = "4CH",
                                currentSystemVolume = targetSysVol,
                                maxSystemVolume = maxVol,
                                progress = completedSteps.toFloat() / totalBandSteps.toFloat(),
                                statusMessage = "${step.label} [Vol $targetSysVol/$maxVol] · $label Hz"
                            )
                        }

                        // Gentle ear + 12V amp safety taper (sub-bass at high steps uses 0.78x to prevent 12V brownout)
                        val comfortTaper = when {
                            freqHz <= 62.0 && sIdx >= 3 -> 0.78
                            freqHz <= 125.0 -> 0.92
                            freqHz <= 2000.0 -> 0.85
                            else -> 0.62
                        }
                        val amp = (step.digitalAmp * comfortTaper).coerceAtMost(0.75)
                        val ampRefDb = 20.0 * log10(comfortTaper)

                        val toneJob = launch(Dispatchers.IO) {
                            try {
                                val stereoChunk = ShortArray(2048)
                                var phase = 0.0
                                var sampleIdx = 0
                                val toneDeadline = System.currentTimeMillis() + step.bandDurationMs + 250L
                                while (isActive && sampleIdx < totalSamplesPerBand && System.currentTimeMillis() < toneDeadline) {
                                    val frames = min(1024, totalSamplesPerBand - sampleIdx)
                                    for (i in 0 until frames) {
                                        val n = sampleIdx + i
                                        val env = when {
                                            n < fadeSamples -> 0.5 * (1.0 - cos(PI * n / fadeSamples))
                                            n > totalSamplesPerBand - fadeSamples ->
                                                0.5 * (1.0 - cos(PI * (totalSamplesPerBand - n) / fadeSamples))
                                            else -> 1.0
                                        }
                                        val t = n.toDouble() / SAMPLE_RATE.toDouble()
                                        val instFreq = freqHz * (1.0 + 0.06 * sin(2.0 * PI * 6.0 * t))
                                        phase += 2.0 * PI * instFreq / SAMPLE_RATE.toDouble()
                                        if (phase > 2.0 * PI) phase -= 2.0 * PI
                                        val pcm = (sin(phase) * amp * env * Short.MAX_VALUE)
                                            .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                        stereoChunk[i * 2] = pcm
                                        stereoChunk[i * 2 + 1] = pcm
                                    }
                                    var offset = 0
                                    val totalShorts = frames * 2
                                    while (isActive && offset < totalShorts && System.currentTimeMillis() < toneDeadline) {
                                        val w = audioTrack.write(
                                            stereoChunk,
                                            offset,
                                            totalShorts - offset,
                                            AudioTrack.WRITE_NON_BLOCKING
                                        )
                                        if (w < 0) break
                                        if (w == 0) {
                                            delay(8L)
                                        } else {
                                            offset += w
                                        }
                                    }
                                    sampleIdx += frames
                                }
                            } catch (t: Throwable) {
                                Log.w(TAG, "Phase 2 toneJob interrupted", t)
                            }
                        }

                        val bandStart = System.currentTimeMillis()
                        var sumDb = 0.0
                        var sumThd = 0.0
                        var frameCount = 0
                        var pcmFilled = 0
                        while (isActive) {
                            val elapsed = System.currentTimeMillis() - bandStart
                            if (elapsed >= step.bandDurationMs) break
                            val read = audioRecord.read(
                                pcmBuf,
                                pcmFilled,
                                FFT_SIZE - pcmFilled,
                                AudioRecord.READ_NON_BLOCKING
                            )
                            if (read < 0) break
                            if (read == 0) {
                                delay(10L)
                                continue
                            }
                            pcmFilled += read
                            if (pcmFilled < FFT_SIZE) continue
                            pcmFilled = 0

                            for (i in 0 until FFT_SIZE) {
                                real[i] = (pcmBuf[i] / 32768.0) * hann[i]
                                imag[i] = 0.0
                            }
                            fftRadix2(real, imag)

                            val fundPower = extractNarrowBandPower(real, imag, SAMPLE_RATE, freqHz)
                            val bandDb = 10.0 * log10(fundPower + 1e-12)
                            val normalizedFrameDb = (bandDb - ampRefDb).takeIf { it.isFinite() } ?: -65.0

                            val harmPower = extractHarmonicPower(real, imag, SAMPLE_RATE, freqHz)
                            val thd = if (fundPower > 1e-9) {
                                sqrt((harmPower / fundPower).coerceAtLeast(0.0)).coerceIn(0.0, 2.0)
                            } else 0.0

                            liveBands[b] = normalizedFrameDb.toFloat().coerceIn(-75f, 10f)
                            val subProgress = (elapsed.toFloat() / step.bandDurationMs.toFloat()).coerceIn(0f, 1f)
                            _state.update {
                                it.copy(
                                    progress = (completedSteps + subProgress) / totalBandSteps.toFloat(),
                                    liveSpectrumDb = liveBands.toList()
                                )
                            }

                            if (elapsed >= step.settleMs) {
                                sumDb += normalizedFrameDb
                                sumThd += thd
                                frameCount++
                            }
                        }

                        if (withTimeoutOrNull(step.bandDurationMs + 300L) { toneJob.join() } == null) {
                            toneJob.cancel()
                        }
                        if (frameCount > 0) {
                            val avgDb = (sumDb / frameCount.toDouble()).takeIf { it.isFinite() } ?: -65.0
                            val avgThd = (sumThd / frameCount.toDouble()).takeIf { it.isFinite() } ?: 0.0
                            stepMeasuredDb[sIdx][b] = avgDb
                            stepThdRatio[sIdx][b] = avgThd
                            stepValid[sIdx][b] = true
                            liveBands[b] = avgDb.toFloat().coerceIn(-75f, 10f)

                            // Check at Step 4 (72%) whether this band is already saturating heavily
                            if (sIdx == numSteps - 2 && stepValid[sIdx - 1][b]) {
                                val riseDb = avgDb - stepMeasuredDb[sIdx - 1][b]
                                val heavyThd = TopwayHardwareDspController.BAND_FREQS_HZ[b] <= 6000 && avgThd > 0.28
                                val heavyComp = riseDb < 1.2
                                if (heavyThd || heavyComp) {
                                    bandProtectedSkip[b] = true
                                    Log.i(TAG, "Speaker protection: skipping ${label}Hz at 85% (rise=%.1f dB, THD=%.2f)".format(riseDb, avgThd))
                                }
                            }
                        }
                        completedSteps++
                        delay(35L) // Brief amp capacitor recharge between bands at high volume
                    }
                }

                // Verify we captured enough valid bands across ANY step or channel
                val anyValidBands = (0 until 10).count { b ->
                    stepValid.any { it[b] } || chValid.any { it[b] }
                }
                if (anyValidBands < 4) {
                    _state.update {
                        it.copy(
                            isCalibrating = false,
                            activeBandIndex = -1,
                            activePassIndex = 0,
                            activeChannelLabel = "",
                            progress = 0f,
                            statusMessage = "Muy poca señal del micrófono — revisa que no esté silenciado"
                        )
                    }
                    return@launch
                }

                // --- 4-Channel + 5-Step Acoustic Fusion & Saturation Analysis ---
                val fusedBandDb = DoubleArray(10)
                val saturationScores = FloatArray(10)
                val saturationOnsets = FloatArray(10) { 0.85f }
                var saturatedBandCount = 0

                val refStepRises = DoubleArray(numSteps - 1) { s ->
                    val midRises = (3..7).mapNotNull { b ->
                        if (stepValid[s][b] && stepValid[s + 1][b]) {
                            stepMeasuredDb[s + 1][b] - stepMeasuredDb[s][b]
                        } else null
                    }.sorted()
                    if (midRises.isNotEmpty()) midRises[midRises.size / 2].coerceAtLeast(1.5) else 4.0
                }

                for (b in 0 until 10) {
                    // 1a) Comb-filter-free average across FL/FR/RL/RR (front weighted 60%, rear 40%)
                    val chWeights = doubleArrayOf(0.30, 0.30, 0.20, 0.20)
                    var chSum = 0.0
                    var chW = 0.0
                    for (c in SPEAKER_CHANNELS.indices) {
                        if (chValid[c][b]) {
                            chSum += chMeasuredDb[c][b] * chWeights[c]
                            chW += chWeights[c]
                        }
                    }
                    val perChannelAvgDb = if (chW > 0.1) chSum / chW else null

                    // 1b) Full-cabin linear response from Step 1 (25%) + Step 2 (42%) + Step 3 (58%)
                    val d1 = stepMeasuredDb[0][b]
                    val d2 = stepMeasuredDb[1][b]
                    val d3 = stepMeasuredDb[2][b]
                    val lowSnr = d1 - noiseFloorDb[b]
                    val cabinCleanDb = when {
                        stepValid[0][b] && lowSnr > 6.0 && stepValid[2][b] ->
                            ((d1 + refStepRises[0]) * 0.25) + (d2 * 0.50) + ((d3 - refStepRises[1]) * 0.25)
                        stepValid[2][b] ->
                            (d2 * 0.65) + ((d3 - refStepRises[1]) * 0.35)
                        else -> d2
                    }

                    // Fuse 60% per-channel (zero comb-filtering) + 40% full-cabin clean response
                    fusedBandDb[b] = if (perChannelAvgDb != null) {
                        perChannelAvgDb * 0.60 + cabinCleanDb * 0.40
                    } else {
                        cabinCleanDb
                    }

                    // 2) Scan Steps 3, 4, 5 (58%, 72%, 85%) for compression vs median step rise AND THD growth
                    var maxSat = 0.0
                    var onsetFrac = 0.85f
                    val baseThd = stepThdRatio[1][b]
                    val freq = TopwayHardwareDspController.BAND_FREQS_HZ[b]

                    for (s in 2 until numSteps) {
                        if (!stepValid[s][b] || !stepValid[s - 1][b]) continue
                        val actualRise = stepMeasuredDb[s][b] - stepMeasuredDb[s - 1][b]
                        val expectedRise = refStepRises[s - 1]
                        val compressionDb = (expectedRise - actualRise).coerceAtLeast(0.0)

                        val thdNow = stepThdRatio[s][b]
                        val thdGrowth = (thdNow - baseThd).coerceAtLeast(0.0)
                        val thdScore = if (freq <= 6000) {
                            ((thdNow - 0.12) / 0.28).coerceIn(0.0, 1.0) * 0.55 +
                                (thdGrowth / 0.14).coerceIn(0.0, 1.0) * 0.45
                        } else 0.0

                        val compScore = ((compressionDb - 1.3) / 3.5).coerceIn(0.0, 1.0)
                        val stepSat = max(compScore, thdScore)
                        if (stepSat >= 0.35 && onsetFrac > VOLUME_STEPS[s].volumeFraction) {
                            onsetFrac = (VOLUME_STEPS[s].volumeFraction - 0.06f).coerceIn(0.50f, 0.85f)
                        }
                        if (stepSat > maxSat) maxSat = stepSat
                    }

                    if (bandProtectedSkip[b]) {
                        maxSat = max(maxSat, 0.85)
                        onsetFrac = min(onsetFrac, 0.68f)
                    }

                    saturationScores[b] = maxSat.toFloat().coerceIn(0f, 1f)
                    saturationOnsets[b] = onsetFrac
                    if (saturationScores[b] >= 0.35f) saturatedBandCount++
                }

                // Normalize measured curve relative to cabin midrange mean (250 Hz .. 4 kHz)
                val refMid = (fusedBandDb[3] + fusedBandDb[4] + fusedBandDb[5] + fusedBandDb[6] + fusedBandDb[7]) / 5.0
                val measuredRelativeDb = List(10) { b ->
                    val rel = ((fusedBandDb[b] - refMid).toFloat() - MIC_COMPENSATION_DB[b])
                    (if (rel.isFinite()) rel else 0f).coerceIn(-12f, 12f)
                }

                val target = _state.value.selectedTarget
                val satList = saturationScores.toList()
                val onsetList = saturationOnsets.toList()
                saveDynamicPrefs(satList = satList, onsetList = onsetList)

                val baseGains = computeBaseAcousticEq(measuredRelativeDb, satList, target)
                val restoreFrac = (originalVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
                val liveGains = if (_state.value.isDynamicVolumeEq) {
                    computeDynamicGainsAtVolume(baseGains, satList, onsetList, restoreFrac, originalVol <= 0)
                } else {
                    baseGains
                }

                // Restore user's original volume & Fader/Balance BEFORE applying final curve
                dspController.setFaderBalance(origFader, origBalance)
                faderModified = false
                setSystemVolume(originalVol, maxVol)
                volumeModified = false
                dspController.apply10BandGains(liveGains, true)

                val satNote = if (saturatedBandCount > 0) {
                    "$saturatedBandCount banda(s) protegidas"
                } else {
                    "Altavoces limpios hasta máximo"
                }
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        activeBandIndex = -1,
                        activePassIndex = 0,
                        activeChannelLabel = "",
                        isEnabled = true,
                        currentSystemVolume = originalVol,
                        maxSystemVolume = maxVol,
                        progress = 1f,
                        measuredCurveDb = measuredRelativeDb,
                        saturationScore = satList,
                        saturationOnsetFrac = onsetList,
                        baseGainsDb = baseGains,
                        appliedGainsDb = liveGains,
                        hasCalibration = true,
                        statusMessage = "Calibrado 4 canales + 5 volúmenes · $satNote"
                    )
                }
                onCompleted(baseGains, measuredRelativeDb)
            } catch (t: Throwable) {
                Log.w(TAG, "Calibration failed", t)
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        activeBandIndex = -1,
                        activePassIndex = 0,
                        activeChannelLabel = "",
                        progress = 0f,
                        statusMessage = "Error al calibrar: ${t.localizedMessage ?: t.javaClass.simpleName}"
                    )
                }
            } finally {
                if (faderModified) {
                    dspController.setFaderBalance(origFader, origBalance)
                }
                if (volumeModified) {
                    setSystemVolume(originalVol, maxVol)
                }
                try {
                    audioTrack?.stop()
                    audioTrack?.release()
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.stop()
                    audioRecord?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createCabinAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            try {
                val rec = AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
                rec.release()
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * Computes the clean medium-volume base 10-band curve:
     * - Weights mic measurements by `MIC_TRUST_WEIGHT` (full trust in 125 Hz..4 kHz, conservative at extremes).
     * - Cut-biased (60% cut / 40% boost), smoothed (0.22, 0.56, 0.22), headroom-capped at `+2.5 dB`.
     */
    private fun computeBaseAcousticEq(
        measuredDb: List<Float>,
        saturationScore: List<Float>,
        target: AutoEqTarget
    ): List<Float> {
        val raw = FloatArray(10) { i ->
            val err = (target.targetDb[i] - measuredDb[i]) * MIC_TRUST_WEIGHT[i]
            val targetOnly = target.targetDb[i] * (1f - MIC_TRUST_WEIGHT[i])
            val sat = saturationScore.getOrElse(i) { 0f }.coerceIn(0f, 1f)
            val strength = if (err < 0f) 0.60f else 0.40f
            val desired = (err * strength) + targetOnly
            val maxBoost = (MAX_BOOST_PER_BAND_DB[i] * (1.0f - sat * 0.7f)).coerceAtLeast(0f)
            desired.coerceIn(MAX_CUT_DB, maxBoost)
        }

        val smoothed = FloatArray(10) { i ->
            val prev = raw[max(0, i - 1)]
            val curr = raw[i]
            val next = raw[min(9, i + 1)]
            prev * 0.22f + curr * 0.56f + next * 0.22f
        }

        val peak = smoothed.maxOrNull() ?: 0f
        val headroomShift = if (peak > MAX_HEADROOM_PEAK_DB) peak - MAX_HEADROOM_PEAK_DB else 0f

        return List(10) { i ->
            val finalDb = (smoothed[i] - headroomShift).coerceIn(MAX_CUT_DB, MAX_HEADROOM_PEAK_DB)
            ((finalDb * 2f).toInt() / 2f)
        }
    }

    /**
     * Real-time volume-adaptive EQ morphing:
     * - Below 38% volume: gentle Fletcher-Munson loudness warmth.
     * - 38%..65% volume: exact calibrated base curve.
     * - Above 65% (or above each band's measured `saturationOnsetFrac`): progressive anti-saturation
     *   rollback & protective cut so speakers never distort even at 100% volume!
     */
    private fun computeDynamicGainsAtVolume(
        baseGainsDb: List<Float>,
        saturationScore: List<Float>,
        saturationOnsetFrac: List<Float>,
        volFrac: Float,
        isMuted: Boolean
    ): List<Float> {
        if (isMuted) return baseGainsDb

        // 1) Low-volume physiological loudness (0.0 at >=38% vol -> 1.0 at ~5% vol)
        val lowFactor = ((0.38f - volFrac) / 0.33f).coerceIn(0f, 1f)

        // 2) High-volume anti-saturation factor (per band based on its measured onset!)
        val raw = FloatArray(10) { i ->
            var g = baseGainsDb.getOrElse(i) { 0f }
            val sat = saturationScore.getOrElse(i) { 0f }.coerceIn(0f, 1f)
            val onset = saturationOnsetFrac.getOrElse(i) { 0.80f }.coerceIn(0.50f, 0.90f)

            // Low-volume warmth
            if (lowFactor > 0f) {
                g += LOW_VOL_LOUDNESS_DB[i] * lowFactor
            }

            // High-volume excursion + measured saturation protection
            val genericHigh = ((volFrac - 0.65f) / 0.35f).coerceIn(0f, 1f)
            val bandSatHigh = ((volFrac - onset) / (1.0f - onset).coerceAtLeast(0.10f)).coerceIn(0f, 1f)

            if (genericHigh > 0f || bandSatHigh > 0f) {
                // Roll back any positive boost first as volume climbs toward max
                if (g > 0f) {
                    val rollback = max(genericHigh * 0.75f, bandSatHigh)
                    g *= (1.0f - rollback).coerceAtLeast(0f)
                }
                // Apply smooth excursion protection + extra cut proportional to measured THD/compression
                val excursionCut = HIGH_VOL_EXCURSION_CUT_DB[i] * genericHigh * (0.45f + sat * 0.55f)
                val measuredSatCut = -3.2f * sat * bandSatHigh
                g += excursionCut + measuredSatCut
            }

            g.coerceIn(-9.0f, 4.0f)
        }

        // Prevent DSP clipping at high volume
        val maxAllowedPeak = if (volFrac > 0.70f) {
            (MAX_HEADROOM_PEAK_DB * (1f - ((volFrac - 0.70f) / 0.30f))).coerceAtLeast(0f)
        } else {
            3.5f
        }
        val peak = raw.maxOrNull() ?: 0f
        val shift = if (peak > maxAllowedPeak) peak - maxAllowedPeak else 0f

        return List(10) { i ->
            val v = (raw[i] - shift).coerceIn(-9.0f, maxAllowedPeak)
            ((v * 2f).toInt() / 2f)
        }
    }

    private fun extractNarrowBandPower(
        real: DoubleArray,
        imag: DoubleArray,
        sampleRate: Int,
        centerHz: Double
    ): Double {
        val n = real.size
        val binHz = sampleRate.toDouble() / n.toDouble()
        val half = n / 2
        val loBin = max(1, ((centerHz * 0.86) / binHz).toInt())
        val hiBin = min(half - 1, ((centerHz * 1.14) / binHz).toInt()).coerceAtLeast(loBin)

        var sumPower = 0.0
        for (k in loBin..hiBin) {
            sumPower += real[k] * real[k] + imag[k] * imag[k]
        }
        return sumPower
    }

    private fun extractNarrowBandDb(
        real: DoubleArray,
        imag: DoubleArray,
        sampleRate: Int,
        centerHz: Double
    ): Double = 10.0 * log10(extractNarrowBandPower(real, imag, sampleRate, centerHz) + 1e-12)

    private fun extractHarmonicPower(
        real: DoubleArray,
        imag: DoubleArray,
        sampleRate: Int,
        fundamentalHz: Double
    ): Double {
        val nyquist = sampleRate * 0.45
        var harmPower = 0.0
        val h2 = fundamentalHz * 2.0
        if (h2 < nyquist) {
            harmPower += extractNarrowBandPower(real, imag, sampleRate, h2)
        }
        val h3 = fundamentalHz * 3.0
        if (h3 < nyquist) {
            harmPower += extractNarrowBandPower(real, imag, sampleRate, h3)
        }
        return harmPower
    }

    private fun fftRadix2(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            var i = 0
            while (i < n) {
                var wR = 1.0
                var wI = 0.0
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wR - imag[i + k + half] * wI
                    val vI = real[i + k + half] * wI + imag[i + k + half] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }
}
