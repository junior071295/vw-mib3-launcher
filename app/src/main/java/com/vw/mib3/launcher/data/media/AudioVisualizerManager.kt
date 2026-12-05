package com.vw.mib3.launcher.data.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot

data class AudioReactiveState(
    val level: Float = 0f,
    val isVisualizerLive: Boolean = false
)

/**
 * Captures real-time audio energy from Android output mix (session 0) using Android Visualizer API.
 * Gracefully reports isVisualizerLive = false when permission is missing, when head unit OEM DSP
 * bypasses session 0 (e.g., Bluetooth A2DP / ZLink), or when audio is silent — enabling the UI
 * to automatically run a smooth crimson breathing glow fallback.
 */
class AudioVisualizerManager(private val context: Context) {

    companion object {
        private const val TAG = "AudioVisualizerManager"
        private const val SILENCE_TIMEOUT_MS = 2_500L
    }

    private var visualizer: Visualizer? = null
    private var smoothedLevel: Float = 0f
    private var lastNonZeroAudioMs: Long = 0L

    private val _audioState = MutableStateFlow(AudioReactiveState())
    val audioState: StateFlow<AudioReactiveState> = _audioState.asStateFlow()

    fun start() {
        if (visualizer != null) return
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPerm) {
            _audioState.value = AudioReactiveState(level = 0f, isVisualizerLive = false)
            return
        }

        try {
            val captureSize = Visualizer.getCaptureSizeRange().firstOrNull()?.coerceAtLeast(128) ?: 256
            val vis = Visualizer(0).apply {
                this.captureSize = captureSize
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(
                            visualizer: Visualizer?,
                            waveform: ByteArray?,
                            samplingRate: Int
                        ) = Unit

                        override fun onFftDataCapture(
                            visualizer: Visualizer?,
                            fft: ByteArray?,
                            samplingRate: Int
                        ) {
                            if (fft == null || fft.size < 16) return
                            processFft(fft)
                        }
                    },
                    Visualizer.getMaxCaptureRate() / 2,
                    false,
                    true
                )
                enabled = true
            }
            visualizer = vis
            Log.i(TAG, "Android Visualizer API started on output mix (session 0)")
        } catch (e: Exception) {
            Log.w(TAG, "Visualizer API unavailable on this audio route; using breathing fallback", e)
            release()
            _audioState.value = AudioReactiveState(level = 0f, isVisualizerLive = false)
        }
    }

    fun release() {
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (_: Exception) {
        }
        visualizer = null
        smoothedLevel = 0f
        _audioState.value = AudioReactiveState(level = 0f, isVisualizerLive = false)
    }

    private fun processFft(fft: ByteArray) {
        // Focus on bass & low-mid bins (indices 2..20) for rhythmic GTI ambient pulse
        val endIndex = minOf(fft.size - 1, 24)
        var energySum = 0.0
        var count = 0
        var i = 2
        while (i + 1 <= endIndex) {
            val re = fft[i].toDouble()
            val im = fft[i + 1].toDouble()
            energySum += hypot(re, im)
            count++
            i += 2
        }

        val avgMag = if (count > 0) (energySum / count) else 0.0
        val normalized = (avgMag / 48.0).toFloat().coerceIn(0f, 1f)
        val now = System.currentTimeMillis()

        if (normalized > 0.03f) {
            lastNonZeroAudioMs = now
        }

        // Fast attack, smooth automotive decay
        smoothedLevel = if (normalized > smoothedLevel) {
            smoothedLevel * 0.45f + normalized * 0.55f
        } else {
            smoothedLevel * 0.84f + normalized * 0.16f
        }

        val isLive = (now - lastNonZeroAudioMs) < SILENCE_TIMEOUT_MS
        _audioState.value = AudioReactiveState(
            level = if (isLive) smoothedLevel else 0f,
            isVisualizerLive = isLive
        )
    }
}
