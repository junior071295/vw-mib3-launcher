package com.vw.mib3.launcher.data.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class AutoEqTarget(
    val id: String,
    val label: String,
    val targetDb: List<Float> // 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz
) {
    // Harman-inspired automotive target curves (warm, smooth, zero harshness)
    VW_BALANCED(
        id = "vw_balanced",
        label = "VW Equilibrado",
        targetDb = listOf(1.5f, 2.0f, 1.2f, 0.3f, 0.0f, 0.0f, 0.0f, -0.3f, -0.8f, -1.5f)
    ),
    GTI_BASS(
        id = "gti_bass",
        label = "GTI Bass",
        targetDb = listOf(2.5f, 3.2f, 2.0f, 0.5f, -0.4f, 0.0f, 0.3f, 0.6f, 0.8f, 0.2f)
    ),
    VOCAL_CLARITY(
        id = "vocal_clarity",
        label = "Voces Claras",
        targetDb = listOf(0.2f, 0.8f, 0.4f, 0.0f, 0.5f, 1.4f, 1.8f, 1.2f, 0.5f, -0.2f)
    );

    companion object {
        fun fromId(id: String?): AutoEqTarget = entries.firstOrNull { it.id == id } ?: VW_BALANCED
    }
}

data class CabinAutoEqState(
    val isEnabled: Boolean = false,
    val isCalibrating: Boolean = false,
    val activeBandIndex: Int = -1,
    val activePassIndex: Int = 0, // 0 = idle, 1 = Suave (-12dB), 2 = Medio (-6dB), 3 = Alto (-1dB)
    val totalPasses: Int = 3,
    val progress: Float = 0f,
    val statusMessage: String = "Pon volumen medio-alto y pulsa Calibrar (barrido en 3 intensidades)",
    val selectedTarget: AutoEqTarget = AutoEqTarget.VW_BALANCED,
    val liveSpectrumDb: List<Float> = List(10) { -65f },
    val measuredCurveDb: List<Float> = List(10) { 0f },
    val saturationScore: List<Float> = List(10) { 0f }, // 0.0 (clean) .. 1.0 (heavy saturation/THD)
    val appliedGainsDb: List<Float> = List(10) { 0f },
    val hasCalibration: Boolean = false,
    val dspChipLabel: String = "Detectando DSP..."
)

/**
 * Multi-Level Automotive Cabin Auto-EQ & Speaker Saturation Analyzer:
 *
 * Performs a 3-intensity stepped warble-tone sweep (31 Hz → 16 kHz) through the car speakers:
 * - **Noise floor scan (0.6 s)**: Measures ambient cabin noise per band so noisy bands aren't over-corrected.
 * - **Pass 1 — Low (-12 dBFS)**: Pure linear-region acoustic response (zero speaker/mic clipping).
 * - **Pass 2 — Medium (-6 dBFS)**: High-SNR acoustic response + linearity check (+6 dB expected).
 * - **Pass 3 — High (-1 dBFS)**: Speaker stress test measuring BOTH:
 *     1. **Dynamic compression** (expected +5 dB rise vs measured rise), and
 *     2. **Harmonic distortion (2nd + 3rd harmonic THD)** via 4096-point Hann FFT!
 *
 * Computes a **cut-biased, headroom-safe, saturation-protected** 10-band correction curve and
 * programs the Topway TS10 hardware DSP chip directly (equalizing Radio FM/AM, Bluetooth, ZLink & Apps).
 */
class CabinAutoEqEngine(
    private val context: Context,
    private val dspController: TopwayHardwareDspController
) {
    companion object {
        private const val TAG = "CabinAutoEqEngine"
        private const val SAMPLE_RATE = 44100
        private const val FFT_SIZE = 4096
        private const val MAX_CUT_DB = -6.0f
        private const val MAX_HEADROOM_PEAK_DB = 2.5f

        val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

        // Realistic automotive head-unit electret microphone roll-off compensation (dB).
        // Prevents the engine from mistaking mic low-cut / high-cut for missing cabin bass/treble.
        private val MIC_COMPENSATION_DB = floatArrayOf(
            -9.5f, -5.0f, -2.0f, -0.5f, 0.0f, 0.0f, 0.0f, -0.8f, -2.5f, -6.5f
        )

        // Safe per-band maximum boost ceilings (dB) to prevent door-speaker over-excursion & tweeter harshness
        private val MAX_BOOST_PER_BAND_DB = floatArrayOf(
            1.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.5f, 2.0f, 1.5f
        )

        private data class SweepPass(
            val index: Int,
            val label: String,
            val gainLinear: Double, // Relative amplitude multiplier (1.0 = -1 dBFS reference)
            val nominalDb: Double,
            val bandDurationMs: Long,
            val settleMs: Long
        )

        private val SWEEP_PASSES = listOf(
            SweepPass(1, "Nivel 1/3 · Suave (-12 dB)", 0.22, -12.0, 420L, 120L),
            SweepPass(2, "Nivel 2/3 · Medio (-6 dB)", 0.44, -6.0, 460L, 125L),
            SweepPass(3, "Nivel 3/3 · Alto / Saturación (-1 dB)", 0.78, -1.0, 460L, 125L)
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var calibrationJob: Job? = null

    private val _state = MutableStateFlow(CabinAutoEqState())
    val state: StateFlow<CabinAutoEqState> = _state.asStateFlow()

    init {
        scope.launch {
            dspController.dspStatus.collect { status ->
                _state.update { it.copy(dspChipLabel = status) }
            }
        }
    }

    fun startDsp() {
        dspController.start()
    }

    fun hydrateFromPrefs(
        enabled: Boolean,
        targetId: String,
        gainsDb: List<Float>,
        measuredDb: List<Float>
    ) {
        val target = AutoEqTarget.fromId(targetId)
        val cleanGains = if (gainsDb.size == 10) gainsDb else List(10) { 0f }
        val cleanMeasured = if (measuredDb.size == 10) measuredDb else List(10) { 0f }
        val hasCal = cleanGains.any { abs(it) > 0.05f } || cleanMeasured.any { abs(it) > 0.05f }
        _state.update {
            it.copy(
                isEnabled = enabled,
                selectedTarget = target,
                appliedGainsDb = cleanGains,
                measuredCurveDb = cleanMeasured,
                hasCalibration = hasCal
            )
        }
        dspController.apply10BandGains(cleanGains, enabled)
    }

    fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(isEnabled = enabled) }
        dspController.apply10BandGains(_state.value.appliedGainsDb, enabled)
    }

    fun setTarget(target: AutoEqTarget, onPersist: (List<Float>) -> Unit) {
        val cur = _state.value
        val updatedGains = if (cur.hasCalibration) {
            computeSaturationSafeEq(cur.measuredCurveDb, cur.saturationScore, target)
        } else {
            cur.appliedGainsDb
        }
        _state.update {
            it.copy(
                selectedTarget = target,
                appliedGainsDb = updatedGains
            )
        }
        if (cur.isEnabled) {
            dspController.apply10BandGains(updatedGains, true)
        }
        onPersist(updatedGains)
    }

    fun setBandGain(bandIndex: Int, gainDb: Float): List<Float> {
        val clamped = gainDb.coerceIn(-10.0f, 10.0f)
        val updated = _state.value.appliedGainsDb.toMutableList()
        if (bandIndex in updated.indices) {
            updated[bandIndex] = clamped
        }
        _state.update { it.copy(appliedGainsDb = updated, isEnabled = true) }
        dspController.apply10BandGains(updated, true)
        return updated
    }

    fun resetToFlat(): List<Float> {
        val flat = List(10) { 0f }
        _state.update {
            it.copy(
                appliedGainsDb = flat,
                measuredCurveDb = flat,
                saturationScore = flat,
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
                statusMessage = "Calibración cancelada"
            )
        }
        dspController.apply10BandGains(cur.appliedGainsDb, cur.isEnabled)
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
            try {
                // Flatten DSP during sweep so we measure the raw car cabin response
                dspController.apply10BandGains(List(10) { 0f }, false)
                val liveBands = MutableList(10) { -65f }
                _state.update {
                    it.copy(
                        isCalibrating = true,
                        activeBandIndex = -1,
                        activePassIndex = 0,
                        progress = 0f,
                        liveSpectrumDb = liveBands.toList(),
                        saturationScore = List(10) { 0f },
                        statusMessage = "Midiendo ruido ambiente de cabina..."
                    )
                }

                // 1. Setup AudioTrack for multi-intensity warble-tone playback
                val trackMinBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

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
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(trackMinBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                // 2. Setup AudioRecord for cabin microphone capture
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

                // --- Step 0: Measure ambient noise floor (~550 ms) ---
                val noiseFloorDb = DoubleArray(10) { -75.0 }
                val noiseStart = System.currentTimeMillis()
                val noiseSum = DoubleArray(10) { 0.0 }
                var noiseFrames = 0
                while (isActive && System.currentTimeMillis() - noiseStart < 550L) {
                    val read = audioRecord.read(pcmBuf, 0, FFT_SIZE)
                    if (read < FFT_SIZE) continue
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

                // Storage across all 3 passes: [passIndex 0..2][band 0..9]
                val passMeasuredDb = Array(SWEEP_PASSES.size) { DoubleArray(10) { -75.0 } }
                val passThdRatio = Array(SWEEP_PASSES.size) { DoubleArray(10) { 0.0 } }
                val passValid = Array(SWEEP_PASSES.size) { BooleanArray(10) { false } }
                val totalSteps = SWEEP_PASSES.size * 10
                var completedSteps = 0

                // --- Steps 1..3: Multi-Intensity Stepped Warble-Tone Sweep ---
                for ((pIdx, pass) in SWEEP_PASSES.withIndex()) {
                    if (!isActive) break
                    val totalSamplesPerBand = ((SAMPLE_RATE * pass.bandDurationMs) / 1000L).toInt()
                    val fadeSamples = (SAMPLE_RATE * 0.045).toInt()

                    for (b in 0 until 10) {
                        if (!isActive) break
                        val freqHz = TopwayHardwareDspController.BAND_FREQS_HZ[b].toDouble()
                        val label = BAND_LABELS[b]
                        _state.update {
                            it.copy(
                                activePassIndex = pass.index,
                                activeBandIndex = b,
                                progress = completedSteps.toFloat() / totalSteps.toFloat(),
                                statusMessage = "${pass.label} · $label Hz (${b + 1}/10)"
                            )
                        }

                        // Gentle ear-comfort taper at upper treble (still compensated accurately)
                        val comfortTaper = when {
                            freqHz <= 125.0 -> 1.0
                            freqHz <= 2000.0 -> 0.88
                            else -> 0.68
                        }
                        val amp = (pass.gainLinear * comfortTaper).coerceAtMost(0.92)
                        val ampRefDb = 20.0 * log10(comfortTaper)

                        val toneJob = launch(Dispatchers.IO) {
                            val chunk = ShortArray(1024)
                            var phase = 0.0
                            var sampleIdx = 0
                            while (isActive && sampleIdx < totalSamplesPerBand) {
                                val count = min(chunk.size, totalSamplesPerBand - sampleIdx)
                                for (i in 0 until count) {
                                    val n = sampleIdx + i
                                    val env = when {
                                        n < fadeSamples -> 0.5 * (1.0 - cos(PI * n / fadeSamples))
                                        n > totalSamplesPerBand - fadeSamples ->
                                            0.5 * (1.0 - cos(PI * (totalSamplesPerBand - n) / fadeSamples))
                                        else -> 1.0
                                    }
                                    val t = n.toDouble() / SAMPLE_RATE.toDouble()
                                    // ±6% FM warble at 6 Hz to average standing-wave nulls while keeping harmonics distinct
                                    val instFreq = freqHz * (1.0 + 0.06 * sin(2.0 * PI * 6.0 * t))
                                    phase += 2.0 * PI * instFreq / SAMPLE_RATE.toDouble()
                                    if (phase > 2.0 * PI) phase -= 2.0 * PI
                                    val sample = sin(phase) * amp * env
                                    chunk[i] = (sample * Short.MAX_VALUE)
                                        .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                }
                                audioTrack.write(chunk, 0, count)
                                sampleIdx += count
                            }
                        }

                        val bandStart = System.currentTimeMillis()
                        var sumDb = 0.0
                        var sumThd = 0.0
                        var frameCount = 0
                        while (isActive) {
                            val elapsed = System.currentTimeMillis() - bandStart
                            if (elapsed >= pass.bandDurationMs) break
                            val read = audioRecord.read(pcmBuf, 0, FFT_SIZE)
                            if (read < FFT_SIZE) continue

                            for (i in 0 until FFT_SIZE) {
                                real[i] = (pcmBuf[i] / 32768.0) * hann[i]
                                imag[i] = 0.0
                            }
                            fftRadix2(real, imag)

                            val fundPower = extractNarrowBandPower(real, imag, SAMPLE_RATE, freqHz)
                            val bandDb = 10.0 * log10(fundPower + 1e-12)
                            val normalizedFrameDb = bandDb - ampRefDb

                            // Measure 2nd & 3rd harmonic distortion (when inside Nyquist)
                            val harmPower = extractHarmonicPower(real, imag, SAMPLE_RATE, freqHz)
                            val thd = if (fundPower > 1e-9) {
                                kotlin.math.sqrt(harmPower / fundPower).coerceIn(0.0, 2.0)
                            } else 0.0

                            liveBands[b] = normalizedFrameDb.toFloat()
                            val subProgress = (elapsed.toFloat() / pass.bandDurationMs.toFloat()).coerceIn(0f, 1f)
                            _state.update {
                                it.copy(
                                    progress = (completedSteps + subProgress) / totalSteps.toFloat(),
                                    liveSpectrumDb = liveBands.toList()
                                )
                            }

                            if (elapsed >= pass.settleMs) {
                                sumDb += normalizedFrameDb
                                sumThd += thd
                                frameCount++
                            }
                        }

                        toneJob.join()
                        if (frameCount > 0) {
                            passMeasuredDb[pIdx][b] = sumDb / frameCount.toDouble()
                            passThdRatio[pIdx][b] = sumThd / frameCount.toDouble()
                            passValid[pIdx][b] = true
                            liveBands[b] = passMeasuredDb[pIdx][b].toFloat()
                        }
                        completedSteps++
                    }
                }

                // Verify we captured enough valid bands in Pass 2 (medium level)
                val validCount = passValid[1].count { it }
                if (validCount < 6) {
                    _state.update {
                        it.copy(
                            isCalibrating = false,
                            activeBandIndex = -1,
                            activePassIndex = 0,
                            progress = 0f,
                            statusMessage = "Muy poca señal del micrófono — sube un poco el volumen y reintenta"
                        )
                    }
                    return@launch
                }

                // --- Acoustic Fusion & Speaker Saturation Analysis ---
                // Expected dB deltas between passes:
                // Pass 2 vs Pass 1: 20*log10(0.44/0.22) = +6.02 dB
                // Pass 3 vs Pass 2: 20*log10(0.78/0.44) = +4.97 dB
                val expectedDeltaLowToMid = 20.0 * log10(SWEEP_PASSES[1].gainLinear / SWEEP_PASSES[0].gainLinear)
                val expectedDeltaMidToHigh = 20.0 * log10(SWEEP_PASSES[2].gainLinear / SWEEP_PASSES[1].gainLinear)

                val fusedBandDb = DoubleArray(10)
                val saturationScores = FloatArray(10)
                var saturatedBandCount = 0

                for (b in 0 until 10) {
                    val lowDb = passMeasuredDb[0][b]
                    val midDb = passMeasuredDb[1][b]
                    val highDb = passMeasuredDb[2][b]

                    // 1) Acoustic level: prefer Medium pass (highest clean SNR), blended with Low pass
                    //    (shifted up by +6 dB) whenever Low pass is > 6 dB above noise floor.
                    val lowSnr = lowDb - noiseFloorDb[b]
                    fusedBandDb[b] = if (passValid[0][b] && lowSnr > 6.0) {
                        (midDb * 0.65) + ((lowDb + expectedDeltaLowToMid) * 0.35)
                    } else {
                        midDb
                    }

                    // 2) Compression check (Pass 3 vs Pass 2):
                    //    If speaker/amp compresses at high drive, actual rise < expected +5.0 dB
                    val actualMidToHigh = highDb - midDb
                    val compressionDb = (expectedDeltaMidToHigh - actualMidToHigh).coerceAtLeast(0.0)

                    // 3) Harmonic distortion growth (THD at High vs Medium):
                    //    Only valid below ~6 kHz where 2nd/3rd harmonics are well inside Nyquist
                    val thdHigh = passThdRatio[2][b]
                    val thdMid = passThdRatio[1][b]
                    val thdGrowth = (thdHigh - thdMid).coerceAtLeast(0.0)
                    val thdScore = if (TopwayHardwareDspController.BAND_FREQS_HZ[b] <= 6000) {
                        ((thdHigh - 0.10) / 0.30).coerceIn(0.0, 1.0) * 0.6 +
                            (thdGrowth / 0.15).coerceIn(0.0, 1.0) * 0.4
                    } else 0.0

                    val compScore = ((compressionDb - 1.2) / 3.5).coerceIn(0.0, 1.0)
                    val sat = max(compScore, thdScore).toFloat().coerceIn(0f, 1f)
                    saturationScores[b] = sat
                    if (sat >= 0.35f) saturatedBandCount++

                    Log.i(
                        TAG,
                        "Band ${BAND_LABELS[b]} Hz: low=%.1f mid=%.1f high=%.1f dB | comp=%.1f dB | thd=%.2f->%.2f | sat=%.2f"
                            .format(lowDb, midDb, highDb, compressionDb, thdMid, thdHigh, sat)
                    )
                }

                // Normalize measured curve relative to cabin midrange mean (250 Hz .. 4 kHz)
                val refMid = (fusedBandDb[3] + fusedBandDb[4] + fusedBandDb[5] + fusedBandDb[6] + fusedBandDb[7]) / 5.0
                val measuredRelativeDb = List(10) { b ->
                    ((fusedBandDb[b] - refMid).toFloat() - MIC_COMPENSATION_DB[b]).coerceIn(-12f, 12f)
                }

                val target = _state.value.selectedTarget
                val satList = saturationScores.toList()
                val finalGains = computeSaturationSafeEq(measuredRelativeDb, satList, target)

                dspController.apply10BandGains(finalGains, true)
                val satNote = if (saturatedBandCount > 0) {
                    " · $saturatedBandCount banda(s) protegidas contra saturación"
                } else {
                    " · Altavoces limpios sin saturación"
                }
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        activeBandIndex = -1,
                        activePassIndex = 0,
                        isEnabled = true,
                        progress = 1f,
                        measuredCurveDb = measuredRelativeDb,
                        saturationScore = satList,
                        appliedGainsDb = finalGains,
                        hasCalibration = true,
                        statusMessage = "Calibrado en 3 intensidades$satNote"
                    )
                }
                onCompleted(finalGains, measuredRelativeDb)
            } catch (e: Exception) {
                Log.w(TAG, "Calibration failed", e)
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        activeBandIndex = -1,
                        activePassIndex = 0,
                        progress = 0f,
                        statusMessage = "Error al calibrar: ${e.localizedMessage ?: "micrófono ocupado"}"
                    )
                }
            } finally {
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
     * Computes a **musical, cut-biased, saturation-protected** 10-band EQ curve:
     * 1. Gentle 55% acoustic correction (eliminates harsh/hollow over-correction of narrow cabin nulls).
     * 2. Per-band boost ceiling reduced dynamically by measured speaker saturation/THD (`saturationScore`).
     * 3. Protective attenuation (`-0.5..-2.0 dB`) on strongly distorting bands (`sat > 0.5`).
     * 4. 3-tap musical smoothing (`0.22, 0.56, 0.22`) so adjacent bands blend smoothly with zero phase ringing.
     * 5. Headroom normalization so peak boost never exceeds `+2.5 dB` (zero DSP/amp clipping!).
     */
    private fun computeSaturationSafeEq(
        measuredDb: List<Float>,
        saturationScore: List<Float>,
        target: AutoEqTarget
    ): List<Float> {
        val raw = FloatArray(10) { i ->
            val err = target.targetDb[i] - measuredDb[i]
            val sat = saturationScore.getOrElse(i) { 0f }.coerceIn(0f, 1f)
            // Cut-biased: 65% strength on cutting peaks, 45% strength on boosting dips
            val strength = if (err < 0f) 0.65f else 0.45f
            val baseGain = err * strength
            // Reduce max allowed boost proportionally when speaker saturation/THD was detected
            val satProtectedMaxBoost = (MAX_BOOST_PER_BAND_DB[i] * (1.0f - sat * 0.9f)).coerceAtLeast(0f)
            // If saturation is heavy (>0.5), apply a protective cut so the speaker stays clean at high volume
            val satProtectiveCut = if (sat > 0.5f) -((sat - 0.5f) * 3.5f) else 0f
            (baseGain + satProtectiveCut).coerceIn(MAX_CUT_DB, satProtectedMaxBoost)
        }

        // 3-tap smooth musical curve (0.22, 0.56, 0.22)
        val smoothed = FloatArray(10) { i ->
            val prev = raw[max(0, i - 1)]
            val curr = raw[i]
            val next = raw[min(9, i + 1)]
            prev * 0.22f + curr * 0.56f + next * 0.22f
        }

        // Headroom protection: shift down if any band exceeds +2.5 dB so hardware DSP never clips
        val peak = smoothed.maxOrNull() ?: 0f
        val headroomShift = if (peak > MAX_HEADROOM_PEAK_DB) peak - MAX_HEADROOM_PEAK_DB else 0f

        return List(10) { i ->
            val finalDb = (smoothed[i] - headroomShift).coerceIn(MAX_CUT_DB, MAX_HEADROOM_PEAK_DB)
            ((finalDb * 2f).toInt() / 2f) // 0.5 dB step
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

    /**
     * Sums 2nd (`2*f`) and 3rd (`3*f`) harmonic FFT power for THD/speaker-saturation detection.
     */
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
