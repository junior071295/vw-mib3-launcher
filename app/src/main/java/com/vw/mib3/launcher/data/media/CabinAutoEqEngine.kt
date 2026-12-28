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
    val progress: Float = 0f,
    val statusMessage: String = "Estaciona en silencio y pulsa Calibrar para medir tu cabina",
    val selectedTarget: AutoEqTarget = AutoEqTarget.VW_BALANCED,
    val liveSpectrumDb: List<Float> = List(10) { 0f },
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
        val clamped = gainDb.coerceIn(-MAX_CORRECTION_DB, MAX_CORRECTION_DB)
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
                _state.update {
                    it.copy(
                        isCalibrating = true,
                        progress = 0f,
                        statusMessage = "Reproduciendo ruido rosa y midiendo cabina con micrófono..."
                    )
                }

                // 1. Setup AudioTrack for smooth pink noise playback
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
                            statusMessage = "No se pudo abrir el micrófono de cabina"
                        )
                    }
                    return@launch
                }

                // Start pink noise playback coroutine
                val playbackJob = launch(Dispatchers.IO) {
                    val chunk = ShortArray(2048)
                    val pink = PinkNoiseGenerator()
                    val startMs = System.currentTimeMillis()
                    audioTrack.play()
                    while (isActive) {
                        val elapsed = System.currentTimeMillis() - startMs
                        if (elapsed >= CALIBRATION_DURATION_MS) break
                        // Smooth 400ms fade-in & fade-out so speakers never pop
                        val env = when {
                            elapsed < 400L -> elapsed / 400f
                            elapsed > CALIBRATION_DURATION_MS - 400L ->
                                ((CALIBRATION_DURATION_MS - elapsed).coerceAtLeast(0L)) / 400f
                            else -> 1f
                        }
                        for (i in chunk.indices) {
                            chunk[i] = (pink.nextSample() * 0.42f * env * Short.MAX_VALUE)
                                .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                        }
                        audioTrack.write(chunk, 0, chunk.size)
                    }
                }

                // Capture & analyze FFT frames
                audioRecord.startRecording()
                val pcmBuf = ShortArray(FFT_SIZE)
                val real = DoubleArray(FFT_SIZE)
                val imag = DoubleArray(FFT_SIZE)
                val hann = DoubleArray(FFT_SIZE) { i ->
                    0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
                }
                val bandAccumDb = DoubleArray(10)
                var validFrames = 0
                val startMs = System.currentTimeMillis()

                while (isActive) {
                    val elapsed = System.currentTimeMillis() - startMs
                    if (elapsed >= CALIBRATION_DURATION_MS) break
                    val read = audioRecord.read(pcmBuf, 0, FFT_SIZE)
                    if (read < FFT_SIZE) continue

                    for (i in 0 until FFT_SIZE) {
                        real[i] = (pcmBuf[i] / 32768.0) * hann[i]
                        imag[i] = 0.0
                    }
                    fftRadix2(real, imag)

                    val frameBandsDb = extract10OctaveBandsDb(real, imag, SAMPLE_RATE)
                    val prog = (elapsed.toFloat() / CALIBRATION_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                    _state.update {
                        it.copy(
                            progress = prog,
                            liveSpectrumDb = frameBandsDb
                        )
                    }

                    if (elapsed >= WARMUP_MS) {
                        for (b in 0 until 10) {
                            bandAccumDb[b] += frameBandsDb[b]
                        }
                        validFrames++
                    }
                }

                playbackJob.cancel()

                if (validFrames < 3) {
                    _state.update {
                        it.copy(
                            isCalibrating = false,
                            progress = 0f,
                            statusMessage = "Muy poca señal del micrófono — sube un poco el volumen y reintenta"
                        )
                    }
                    return@launch
                }

                // Average measured curve relative to cabin midrange mean (250 Hz .. 4 kHz)
                val avgDb = DoubleArray(10) { b -> bandAccumDb[b] / validFrames.toDouble() }
                val refMid = (avgDb[3] + avgDb[4] + avgDb[5] + avgDb[6] + avgDb[7]) / 5.0
                val measuredRelativeDb = List(10) { b ->
                    ((avgDb[b] - refMid).toFloat() - MIC_COMPENSATION_DB[b]).coerceIn(-12f, 12f)
                }

                val target = _state.value.selectedTarget
                val finalGains = computeInverseEq(measuredRelativeDb, target)

                dspController.apply10BandGains(finalGains, true)
                _state.update {
                    it.copy(
                        isCalibrating = false,
                        isEnabled = true,
                        progress = 1f,
                        measuredCurveDb = measuredRelativeDb,
                        appliedGainsDb = finalGains,
                        hasCalibration = true,
                        statusMessage = "Cabina calibrada y aplicada a ${it.dspChipLabel}"
                    )
                }
                onCompleted(finalGains, measuredRelativeDb)
            } catch (e: Exception) {
                Log.w(TAG, "Calibration failed", e)
                _state.update {
                    it.copy(
                        isCalibrating = false,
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

    private fun extract10OctaveBandsDb(real: DoubleArray, imag: DoubleArray, sampleRate: Int): List<Float> {
        val n = real.size
        val binHz = sampleRate.toDouble() / n.toDouble()
        val half = n / 2
        val result = MutableList(10) { -60f }
        val sqrt2 = sqrt(2.0)

        for (b in 0 until 10) {
            val center = TopwayHardwareDspController.BAND_FREQS_HZ[b].toDouble()
            val loHz = center / sqrt2
            val hiHz = center * sqrt2
            val loBin = max(1, (loHz / binHz).toInt())
            val hiBin = min(half - 1, (hiHz / binHz).toInt()).coerceAtLeast(loBin)

            var sumPower = 0.0
            var count = 0
            for (k in loBin..hiBin) {
                sumPower += real[k] * real[k] + imag[k] * imag[k]
                count++
            }
            val avgPower = (sumPower / max(1, count))
            val db = 10.0 * log10(avgPower + 1e-12)
            result[b] = db.toFloat()
        }
        return result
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

    /** Voss-McCartney 7-octave pink noise generator (1/f spectrum). */
    private class PinkNoiseGenerator {
        private var b0 = 0.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var b3 = 0.0
        private var b4 = 0.0
        private var b5 = 0.0
        private var b6 = 0.0

        fun nextSample(): Float {
            val white = Random.nextDouble(-1.0, 1.0)
            b0 = 0.99886 * b0 + white * 0.0555179
            b1 = 0.99332 * b1 + white * 0.0750759
            b2 = 0.96900 * b2 + white * 0.1538520
            b3 = 0.86650 * b3 + white * 0.3104856
            b4 = 0.55000 * b4 + white * 0.5329522
            b5 = -0.7616 * b5 - white * 0.0168980
            val pink = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362
            b6 = white * 0.115926
            return (pink * 0.11).toFloat().coerceIn(-1f, 1f)
        }
    }
}
