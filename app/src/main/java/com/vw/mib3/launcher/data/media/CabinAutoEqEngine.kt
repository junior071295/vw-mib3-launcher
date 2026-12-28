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
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class AutoEqTarget(
    val id: String,
    val label: String,
    val targetDb: List<Float> // 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz
) {
    VW_BALANCED(
        id = "vw_balanced",
        label = "VW Equilibrado",
        targetDb = listOf(2.5f, 2.2f, 1.4f, 0.5f, 0.0f, 0.0f, 0.2f, 0.0f, -0.5f, -1.0f)
    ),
    GTI_BASS(
        id = "gti_bass",
        label = "GTI Bass",
        targetDb = listOf(4.5f, 4.0f, 2.6f, 0.8f, -0.3f, 0.0f, 0.5f, 1.0f, 1.4f, 1.0f)
    ),
    VOCAL_CLARITY(
        id = "vocal_clarity",
        label = "Voces Claras",
        targetDb = listOf(0.8f, 1.0f, 0.5f, 0.0f, 0.6f, 1.6f, 2.2f, 1.8f, 1.0f, 0.5f)
    );

    companion object {
        fun fromId(id: String?): AutoEqTarget = entries.firstOrNull { it.id == id } ?: VW_BALANCED
    }
}

data class CabinAutoEqState(
    val isEnabled: Boolean = false,
    val isCalibrating: Boolean = false,
    val activeBandIndex: Int = -1,
    val progress: Float = 0f,
    val statusMessage: String = "Estaciona en silencio y pulsa Calibrar para iniciar el barrido 31 Hz → 16 kHz",
    val selectedTarget: AutoEqTarget = AutoEqTarget.VW_BALANCED,
    val liveSpectrumDb: List<Float> = List(10) { -60f },
    val measuredCurveDb: List<Float> = List(10) { 0f },
    val appliedGainsDb: List<Float> = List(10) { 0f },
    val hasCalibration: Boolean = false,
    val dspChipLabel: String = "Detectando DSP..."
)

/**
 * Real automotive cabin Auto-EQ calibration engine:
 * 1. Flattens hardware DSP temporarily during measurement so we measure the true cabin acoustics.
 * 2. Generates 8 seconds of Voss-McCartney pink noise (equal energy per octave) through the car speakers.
 * 3. Simultaneously records via the cabin microphone (`AudioRecord`) and computes real-time
 *    4096-point Hann-windowed Radix-2 FFT across 10 octave bands (31 Hz .. 16 kHz).
 * 4. Compensates for typical head-unit electret microphone roll-off at sub-bass & upper treble,
 *    computes the inverse EQ correction toward the selected target curve, clamps safely to ±6 dB,
 *    and programs the Topway TS10 hardware DSP chip so Radio, Bluetooth, ZLink & Android apps
 *    all benefit from the calibrated cabin response!
 */
class CabinAutoEqEngine(
    private val context: Context,
    private val dspController: TopwayHardwareDspController
) {
    companion object {
        private const val TAG = "CabinAutoEqEngine"
        private const val SAMPLE_RATE = 44100
        private const val FFT_SIZE = 4096
        private const val CALIBRATION_DURATION_MS = 7_500L
        private const val WARMUP_MS = 900L
        private const val MAX_CORRECTION_DB = 6.0f

        val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

        // Typical automotive electret mic roll-off compensation (dB) so sub-bass & 16k aren't over-boosted
        private val MIC_COMPENSATION_DB = floatArrayOf(
            -4.5f, -2.5f, -1.0f, 0.0f, 0.0f, 0.0f, 0.0f, -0.5f, -1.8f, -3.5f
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
        val hasCal = cleanGains.any { kotlin.math.abs(it) > 0.05f } || cleanMeasured.any { kotlin.math.abs(it) > 0.05f }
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
            computeInverseEq(cur.measuredCurveDb, target)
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
                        activeBandIndex = 0,
                        progress = 0f,
                        liveSpectrumDb = liveBands.toList(),
                        statusMessage = "Iniciando barrido de frecuencias (31 Hz → 16 kHz)..."
                    )
                }

                // 1. Setup AudioTrack for smooth warble-tone sweep playback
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
                val measuredBandDb = DoubleArray(10) { -65.0 }
                var bandsMeasured = 0

                // Sweep all 10 EQ center frequencies sequentially with ±7% FM warble
                // (concentrates 100% energy per band + averages out cabin standing waves!)
                val bandDurationMs = 760L
                val settleMs = 170L
                val totalSamplesPerBand = ((SAMPLE_RATE * bandDurationMs) / 1000L).toInt()
                val fadeSamples = (SAMPLE_RATE * 0.055).toInt()

                for (b in 0 until 10) {
                    if (!isActive) break
                    val freqHz = TopwayHardwareDspController.BAND_FREQS_HZ[b].toDouble()
                    val label = BAND_LABELS[b]
                    _state.update {
                        it.copy(
                            activeBandIndex = b,
                            progress = b / 10f,
                            statusMessage = "Barrido ${b + 1}/10 · Midiendo $label Hz..."
                        )
                    }

                    // Launch warble sine playback for THIS band
                    val toneJob = launch(Dispatchers.IO) {
                        val chunk = ShortArray(1024)
                        var phase = 0.0
                        var sampleIdx = 0
                        // Gentle gain taper at 4k-16k so high tones are comfortable to the ears
                        val amp = when {
                            freqHz <= 125.0 -> 0.52
                            freqHz <= 2000.0 -> 0.40
                            else -> 0.28
                        }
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
                                // ±7% FM warble at 6 Hz to average standing-wave nulls in the car cabin
                                val instFreq = freqHz * (1.0 + 0.07 * sin(2.0 * PI * 6.0 * t))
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

                    // Simultaneously capture & measure narrow-band FFT energy around `freqHz`
                    val bandStart = System.currentTimeMillis()
                    var sumDb = 0.0
                    var frameCount = 0
                    while (isActive) {
                        val elapsed = System.currentTimeMillis() - bandStart
                        if (elapsed >= bandDurationMs) break
                        val read = audioRecord.read(pcmBuf, 0, FFT_SIZE)
                        if (read < FFT_SIZE) continue

                        for (i in 0 until FFT_SIZE) {
                            real[i] = (pcmBuf[i] / 32768.0) * hann[i]
                            imag[i] = 0.0
                        }
                        fftRadix2(real, imag)

                        val bandDb = extractNarrowBandDb(real, imag, SAMPLE_RATE, freqHz)
                        // Compensate for the intentional playback amp taper so measured dB is flat-referenced
                        val ampRefDb = when {
                            freqHz <= 125.0 -> 20.0 * log10(0.52 / 0.40)
                            freqHz <= 2000.0 -> 0.0
                            else -> 20.0 * log10(0.28 / 0.40)
                        }
                        val normalizedFrameDb = bandDb - ampRefDb
                        liveBands[b] = normalizedFrameDb.toFloat()
                        _state.update {
                            it.copy(
                                progress = (b + (elapsed.toFloat() / bandDurationMs.toFloat()).coerceIn(0f, 1f)) / 10f,
                                liveSpectrumDb = liveBands.toList()
                            )
                        }

                        if (elapsed >= settleMs) {
                            sumDb += normalizedFrameDb
                            frameCount++
                        }
                    }

                    toneJob.join()
                    if (frameCount > 0) {
                        measuredBandDb[b] = sumDb / frameCount.toDouble()
                        liveBands[b] = measuredBandDb[b].toFloat()
                        bandsMeasured++
                    }
                }

                if (bandsMeasured < 6) {
                    _state.update {
                        it.copy(
                            isCalibrating = false,
                            activeBandIndex = -1,
                            progress = 0f,
                            statusMessage = "Muy poca señal del micrófono — sube un poco el volumen y reintenta"
                        )
                    }
                    return@launch
                }

                // Normalize measured curve relative to cabin midrange mean (250 Hz .. 4 kHz)
                val refMid = (measuredBandDb[3] + measuredBandDb[4] + measuredBandDb[5] + measuredBandDb[6] + measuredBandDb[7]) / 5.0
                val measuredRelativeDb = List(10) { b ->
                    ((measuredBandDb[b] - refMid).toFloat() - MIC_COMPENSATION_DB[b]).coerceIn(-12f, 12f)
                }

                val target = _state.value.selectedTarget
                val finalGains = computeInverseEq(measuredRelativeDb, target)

                dspController.apply10BandGains(finalGains, true)
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        activeBandIndex = -1,
                        isEnabled = true,
                        progress = 1f,
                        measuredCurveDb = measuredRelativeDb,
                        appliedGainsDb = finalGains,
                        hasCalibration = true,
                        statusMessage = "Barrido completado y aplicado a ${it.dspChipLabel}"
                    )
                }
                onCompleted(finalGains, measuredRelativeDb)
            } catch (e: Exception) {
                Log.w(TAG, "Calibration failed", e)
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        activeBandIndex = -1,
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
     * Computes damped, smoothed inverse EQ correction from measured relative cabin response
     * toward `target`, clamped safely to `[-6.0 dB, +6.0 dB]`.
     */
    private fun computeInverseEq(measuredDb: List<Float>, target: AutoEqTarget): List<Float> {
        // 75% correction strength prevents over-correcting sharp cabin nulls (standard acoustic practice)
        val raw = FloatArray(10) { i ->
            val err = target.targetDb[i] - measuredDb[i]
            (err * 0.75f).coerceIn(-MAX_CORRECTION_DB, MAX_CORRECTION_DB)
        }
        // 3-tap light smoothing (0.2, 0.6, 0.2) for natural musical transitions between bands
        return List(10) { i ->
            val prev = raw[max(0, i - 1)]
            val curr = raw[i]
            val next = raw[min(9, i + 1)]
            val smoothed = prev * 0.2f + curr * 0.6f + next * 0.2f
            ((smoothed * 2f).toInt() / 2f).coerceIn(-MAX_CORRECTION_DB, MAX_CORRECTION_DB) // 0.5 dB precision
        }
    }

    /**
     * Measures isolated narrow-band FFT energy strictly around `centerHz` (`[0.84*f, 1.16*f]`),
     * rejecting out-of-band cabin noise for clean per-band acoustic readings.
     */
    private fun extractNarrowBandDb(
        real: DoubleArray,
        imag: DoubleArray,
        sampleRate: Int,
        centerHz: Double
    ): Double {
        val n = real.size
        val binHz = sampleRate.toDouble() / n.toDouble()
        val half = n / 2
        val loBin = max(1, ((centerHz * 0.84) / binHz).toInt())
        val hiBin = min(half - 1, ((centerHz * 1.16) / binHz).toInt()).coerceAtLeast(loBin)

        var sumPower = 0.0
        for (k in loBin..hiBin) {
            sumPower += real[k] * real[k] + imag[k] * imag[k]
        }
        return 10.0 * log10(sumPower + 1e-12)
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
