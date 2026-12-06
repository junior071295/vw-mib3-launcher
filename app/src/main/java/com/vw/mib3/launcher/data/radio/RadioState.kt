package com.vw.mib3.launcher.data.radio

import android.graphics.Bitmap
import java.util.Locale

data class RadioPreset(
    val slot: Int,
    val band: String,
    val frequencyRaw: Int,
    val label: String = ""
) {
    val formattedFrequency: String
        get() = RadioState.formatFrequency(band, frequencyRaw)
}

/**
 * Live state for the native Topway TS10 FM/AM Radio + RDS tuner module.
 */
data class RadioState(
    val isHardwareConnected: Boolean = false,
    val isRadioAudioActive: Boolean = false,
    val band: String = "FM1",
    val isAmBand: Boolean = false,
    /** FM in 10kHz units (e.g., 9810 -> 98.1 MHz); AM in kHz (e.g., 1020 -> 1020 kHz) */
    val frequencyRaw: Int = 9810,
    val rdsPsName: String = "",
    val rdsRadioText: String = "",
    val rdsPiHex: String = "",
    /** Parsed from RDS RT/PS when a station broadcasts "Artist - Song Title" */
    val rdsSongTitle: String = "",
    val rdsSongArtist: String = "",
    val stationLogoBitmap: Bitmap? = null,
    val animatedArtworkPath: String? = null,
    val presets: List<RadioPreset> = DEFAULT_FM_PRESETS,
    val activePresetSlot: Int = -1
) {
    val formattedFrequency: String
        get() = formatFrequency(band, frequencyRaw)

    val displayTitle: String
        get() = when {
            rdsSongTitle.isNotBlank() -> rdsSongTitle
            rdsPsName.isNotBlank() -> rdsPsName
            else -> "$formattedFrequency ${if (isAmBand) "kHz" else "MHz"}"
        }

    val displaySubtitle: String
        get() = when {
            rdsSongTitle.isNotBlank() && rdsSongArtist.isNotBlank() -> {
                val stationTag = rdsPsName.ifBlank { "$formattedFrequency FM" }
                "$rdsSongArtist · $stationTag"
            }
            rdsRadioText.isNotBlank() && rdsRadioText != rdsPsName -> rdsRadioText
            rdsPsName.isNotBlank() -> "$band · $formattedFrequency ${if (isAmBand) "kHz" else "MHz"}"
            else -> "$band · Sintonizador RDS"
        }

    val frequencyProgress: Float
        get() = if (isAmBand) {
            ((frequencyRaw - AM_MIN_KHZ).toFloat() / (AM_MAX_KHZ - AM_MIN_KHZ).toFloat()).coerceIn(0f, 1f)
        } else {
            ((frequencyRaw - FM_MIN_10KHZ).toFloat() / (FM_MAX_10KHZ - FM_MIN_10KHZ).toFloat()).coerceIn(0f, 1f)
        }

    companion object {
        const val FM_MIN_10KHZ = 8750
        const val FM_MAX_10KHZ = 10800
        const val FM_STEP_10KHZ = 10 // 0.1 MHz
        const val AM_MIN_KHZ = 530
        const val AM_MAX_KHZ = 1710
        const val AM_STEP_KHZ = 10

        val DEFAULT_FM_PRESETS = listOf(
            RadioPreset(0, "FM1", 8890, ""),
            RadioPreset(1, "FM1", 9210, ""),
            RadioPreset(2, "FM1", 9550, ""),
            RadioPreset(3, "FM1", 9810, ""),
            RadioPreset(4, "FM1", 10170, ""),
            RadioPreset(5, "FM1", 10570, "")
        )

        fun formatFrequency(band: String, freqRaw: Int): String {
            if (freqRaw <= 0) return "--.-"
            return if (band.uppercase(Locale.US).startsWith("AM") || freqRaw in 500..1800) {
                "$freqRaw"
            } else {
                val mhz = when {
                    freqRaw >= 60000 -> freqRaw / 1000.0
                    freqRaw >= 6000 -> freqRaw / 100.0
                    freqRaw >= 600 -> freqRaw / 10.0
                    else -> freqRaw.toDouble()
                }
                String.format(Locale.US, "%.1f", mhz)
            }
        }
    }
}
