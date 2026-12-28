package com.vw.mib3.launcher.data.media

import android.content.Context
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.Settings
import android.util.Log
import com.vw.mib3.launcher.data.topway.TwUtilBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class TopwayDspChip(val displayName: String) {
    ROHM_BU32107("DSP Hardware ROHM (Radio + BT + Apps)"),
    AK7604("DSP Hardware AK7604 (Radio + BT + Apps)"),
    ASP3702("DSP Hardware ASP3702 (Radio + BT + Apps)"),
    PT2313("DSP Hardware PT2313 (Radio + BT + Apps)"),
    ANDROID_GLOBAL("Android DSP Global 10-Bandas (Apps)")
}

/**
 * Dual-layer automotive EQ controller:
 * 1. Native Topway TS10 Hardware DSP via `TWUtil` channel `0x0101` (verified from `com.tw.eq.apk`):
 *    Programs the physical DSP chip (ROHM BU32107, AK7604, ASP3702, PT2313) directly so
 *    EVERY audio source is equalized — FM/AM Radio, Bluetooth, ZLink/CarPlay/AA, Spotify, YT Music!
 * 2. Android 10+ `DynamicsProcessing` 10-band EQ (with `Equalizer` 5-band fallback) on `sessionId = 0`
 *    as automatic software layer when hardware DSP is not present.
 */
class TopwayHardwareDspController(private val context: Context) {

    companion object {
        private const val TAG = "TopwayHardwareDsp"
        private const val HANDLER_NAME = "VwMib3AutoEqDsp"
        private const val MSG_EQ = 0x0101
        private const val MSG_MCU_VER = 0x010a
        private const val MSG_MCU_READY = 0x0112
        private const val MSG_VOLUME = 0x0203
        private const val MSG_DSP_QUERY = 0xfff1

        val BAND_FREQS_HZ = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)

        // Unused ROHM bands 11..16 flattened to 0 dB so factory presets never interfere
        private val ROHM_EXTRA_BAND_FREQS_HZ = intArrayOf(63, 160, 400, 1250, 3150, 10000)

        // Exact channel table from com.tw.eq.a.g.open() + 0x0203 direct MCU volume channel
        private val EQ_CHANNELS = shortArrayOf(
            0x0101, 0x010a, 0x0112, 0x0201, 0x0203, 0x9e00.toShort()
        )

        /**
         * Exact ROHM BU32107 20-byte Q1.27 fixed-point peaking biquad filter verified byte-for-byte
         * from `com.tw.eq.apk` (`Lg/d/a/d;.a:(IDDI)[B` & `Lg/d/b/g;.a:(IDDI)[B`):
         * 5 big-endian 32-bit signed integers: `[b0, b1, b2, -a1, -a2]` scaled by `2^27`.
         */
        fun computeRohmBiquadBytes(
            sampleRate: Int,
            gainDb: Double,
            qFactor: Double,
            freqHz: Int
        ): ByteArray {
            val a = 10.0.pow(gainDb / 40.0)
            val aAbs = 10.0.pow(abs(gainDb) / 40.0)
            val w0 = 2.0 * PI * freqHz.toDouble() / sampleRate.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * qFactor / aAbs)

            val b0Raw = 1.0 + alpha * a
            val b1Raw = -2.0 * cosW0
            val b2Raw = 1.0 - alpha * a
            val a0Raw = 1.0 + alpha / a
            val negA1Raw = 2.0 * cosW0
            val negA2Raw = -(1.0 - alpha / a)

            val scale = 134217728.0 // 2^27 (0x41a0_0000_0000_0000)
            val coeffs = longArrayOf(
                (b0Raw / a0Raw * scale).toLong(),
                (b1Raw / a0Raw * scale).toLong(),
                (b2Raw / a0Raw * scale).toLong(),
                (negA1Raw / a0Raw * scale).toLong(),
                (negA2Raw / a0Raw * scale).toLong()
            )
            val out = ByteArray(20)
            for (i in 0 until 5) {
                val c = coeffs[i]
                out[i * 4 + 0] = ((c shr 24) and 0xFF).toByte()
                out[i * 4 + 1] = ((c shr 16) and 0xFF).toByte()
                out[i * 4 + 2] = ((c shr 8) and 0xFF).toByte()
                out[i * 4 + 3] = (c and 0xFF).toByte()
            }
            return out
        }

        /**
         * Exact AK7604 30-byte peaking biquad payload verified from `com.tw.eq.EQService.a:(IIDII)[B`.
         */
        fun computeAk7604BiquadBytes(
            sampleRate: Int,
            gainDb: Double,
            qFactor: Double,
            freqHz: Int
        ): ByteArray {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz.toDouble() / sampleRate.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * qFactor)

            val a0 = 1.0 + alpha / a
            val b0 = (1.0 + alpha * a) / a0
            val b1 = (-2.0 * cosW0) / a0
            val b2 = (1.0 - alpha * a) / a0
            val a1 = (2.0 * cosW0) / a0
            val a2 = -(1.0 - alpha / a) / a0

            // AK7604 uses 24-bit fixed-point (Q1.22 / 2^22) packed into 30 bytes (two 15-byte stereo halves)
            val scale = 4194304.0 // 2^22
            val vals = intArrayOf(
                (b0 * scale).roundToInt(),
                (b1 * scale).roundToInt(),
                (b2 * scale).roundToInt(),
                (a1 * scale).roundToInt(),
                (a2 * scale).roundToInt()
            )
            val out = ByteArray(30)
            for (i in 0 until 5) {
                val v = vals[i]
                val bHi = ((v shr 16) and 0xFF).toByte()
                val bMid = ((v shr 8) and 0xFF).toByte()
                val bLo = (v and 0xFF).toByte()
                // Left channel (0..14) and Right channel (15..29)
                out[i * 3 + 0] = bHi
                out[i * 3 + 1] = bMid
                out[i * 3 + 2] = bLo
                out[15 + i * 3 + 0] = bHi
                out[15 + i * 3 + 1] = bMid
                out[15 + i * 3 + 2] = bLo
            }
            return out
        }
    }

    private val twUtil = TwUtilBridge(TAG)
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var fallbackEqualizer: Equalizer? = null
    private var detectedChip: TopwayDspChip = TopwayDspChip.ANDROID_GLOBAL
    private var chipConfirmedFromMcu = false
    private var detectedChipCode: Int = -1
    private var rohmSampleRate = 48000
    private var savedFader = 9   // ROHM range 0..18 (0=Full Front, 9=Center, 18=Full Rear)
    private var savedBalance = 9 // ROHM range 0..18 (0=Full Left, 9=Center, 18=Full Right)
    private var lastWriteRc: Int? = null
    private var lastAppliedGains: List<Float> = List(10) { 0f }
    private var lastAppliedEnabled: Boolean = false

    private val _dspStatus = MutableStateFlow("Detectando DSP...")
    val dspStatus: StateFlow<String> = _dspStatus.asStateFlow()

    private val _systemVolume = MutableStateFlow(-1)
    val systemVolume: StateFlow<Int> = _systemVolume.asStateFlow()

    fun getSavedFaderBalance(): Pair<Int, Int> = savedFader to savedBalance

    /**
     * Direct Topway TS10 hardware volume write verified from `com.tw.service.xt.CommandService`:
     * `TWUtil.write(0x0203, 1, value)` (range 0..30 on TS10; `0x0203, 0xFF, 0` queries current volume).
     */
    fun setHardwareVolume(value: Int): Boolean {
        if (!twUtil.isOpened) return false
        val v = value.coerceIn(0, 36)
        val rc = twUtil.write(MSG_VOLUME, 1, v)
        if (rc == 0) {
            _systemVolume.value = v
        }
        return rc == 0
    }

    fun queryHardwareVolume() {
        if (!twUtil.isOpened) return
        twUtil.write(MSG_VOLUME, 0xFF, 0)
    }

    /**
     * Sets Topway ROHM BU32107 hardware Fader (`0x0101, 42`) and Balance (`0x0101, 43`).
     * Verified from `com.tw.eq.apk` (`Lg/d/a/f;.C:(II)V` & `Lg/b/a/p;` center = 9, range = 0..18):
     * - `fader`: `0` = Full Front, `9` = Center, `18` = Full Rear
     * - `balance`: `0` = Full Left, `9` = Center, `18` = Full Right
     */
    fun setFaderBalance(fader: Int, balance: Int) {
        if (!twUtil.isOpened) return
        val f = fader.coerceIn(0, 18)
        val b = balance.coerceIn(0, 18)
        twUtil.write(MSG_EQ, 42, f)
        twUtil.write(MSG_EQ, 43, b)
    }

    private fun refreshDspStatusLabel() {
        if (!twUtil.isOpened) {
            _dspStatus.value = TopwayDspChip.ANDROID_GLOBAL.displayName
            return
        }
        val idPart = if (chipConfirmedFromMcu) "ID=$detectedChipCode" else "esperando ID..."
        val ratePart = if (detectedChip == TopwayDspChip.ROHM_BU32107) " · ${rohmSampleRate / 1000}kHz" else ""
        val txPart = lastWriteRc?.let { " · TX=$it" }.orEmpty()
        _dspStatus.value = "${detectedChip.displayName} [$idPart$ratePart$txPart]"
    }

    private val dspHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_MCU_READY -> {
                    // Exact EQChoiceActivity.b.handleMessage (0b4060): on 0x0112, query 0x010a!
                    if (twUtil.isOpened) {
                        twUtil.write(MSG_MCU_VER, 0xFF)
                        twUtil.write(MSG_EQ, 0xFF)
                        twUtil.write(MSG_VOLUME, 0xFF, 0)
                    }
                }

                MSG_VOLUME -> {
                    // Exact CommandService.sendTWCommandCallBack (003ec6..003ed0):
                    // bit 31 = mute flag, bits 0..30 = real MCU hardware volume (0..30/36)
                    val muted = (msg.arg1 and Int.MIN_VALUE) != 0
                    val vol = if (muted) 0 else (msg.arg1 and 0x7FFFFFFF)
                    if (vol in 0..40) {
                        _systemVolume.value = vol
                    }
                }

                MSG_EQ -> {
                    // Exact Lg/d/a/d (0e5ba4..0e5bac): byte[33] = ROHM clock (0=44.1kHz, !=0=48kHz)
                    // Exact Lg/d/a/f (0e5ff0..0e5ff8): byte[42] = Fader (0..18), byte[43] = Balance (0..18)
                    val payload = msg.obj as? ByteArray
                    if (payload != null) {
                        if (payload.size > 43) {
                            val f = payload[42].toInt() and 0xFF
                            val b = payload[43].toInt() and 0xFF
                            if (f in 0..18) savedFader = f
                            if (b in 0..18) savedBalance = b
                        }
                        if (payload.size > 33) {
                            val newRate = if (payload[33].toInt() == 0) 44100 else 48000
                            if (newRate != rohmSampleRate) {
                                rohmSampleRate = newRate
                                Log.i(TAG, "ROHM sample rate from MCU 0x0101[33]=${payload[33]} -> $rohmSampleRate Hz")
                                refreshDspStatusLabel()
                                if (lastAppliedEnabled && detectedChip == TopwayDspChip.ROHM_BU32107) {
                                    apply10BandGains(lastAppliedGains, true)
                                }
                            }
                        }
                    }
                }

                MSG_MCU_VER -> {
                    // Exact EQChoiceActivity.b.handleMessage (0b4092..0b40d2):
                    // arg1 == 0, obj = MCU version string -> split("-")[3].substring(3, 4).toInt(16) = DSP chip ID!
                    if (msg.arg1 == 0) {
                        val verStr = (msg.obj as? String)?.trim().orEmpty()
                        val parts = verStr.split("-")
                        val chipCode = if (parts.size > 3 && parts[3].length >= 4) {
                            parts[3].substring(3, 4).toIntOrNull(16) ?: -1
                        } else {
                            -1
                        }
                        if (chipCode >= 0) {
                            detectedChipCode = chipCode
                            chipConfirmedFromMcu = true
                            detectedChip = when (chipCode) {
                                6 -> TopwayDspChip.ROHM_BU32107
                                7, 8 -> TopwayDspChip.AK7604
                                3 -> TopwayDspChip.PT2313
                                else -> TopwayDspChip.ASP3702
                            }
                            refreshDspStatusLabel()
                            Log.i(TAG, "Confirmed TS10 Hardware DSP from 0x010a ('$verStr'): ID=$chipCode -> $detectedChip")
                            if (lastAppliedEnabled) {
                                apply10BandGains(lastAppliedGains, true)
                            }
                        }
                    }
                }
            }
        }
    }

    fun start() {
        val eqSettingCode = try {
            Settings.System.getInt(context.contentResolver, "EQ_SETTINGS", -1)
        } catch (_: Exception) {
            -1
        }
        val opened = if (!twUtil.isOpened) twUtil.open(EQ_CHANNELS) else true
        if (opened) {
            twUtil.addHandler(HANDLER_NAME, dspHandler)
            detectedChip = when (eqSettingCode) {
                6 -> TopwayDspChip.ROHM_BU32107
                7, 8 -> TopwayDspChip.AK7604
                3 -> TopwayDspChip.PT2313
                else -> TopwayDspChip.ROHM_BU32107
            }
            // Exact EQChoiceActivity startup query: 0xfff1 + 0x010a 0xFF + 0x0101 0xFF + 0x0203 0xFF
            twUtil.write(MSG_DSP_QUERY)
            twUtil.write(MSG_MCU_VER, 0xFF)
            twUtil.write(MSG_EQ, 0xFF)
            twUtil.write(MSG_VOLUME, 0xFF, 0)
            refreshDspStatusLabel()
            Log.i(TAG, "Connected to Topway Hardware DSP: ${detectedChip.displayName} (EQ_SETTINGS=$eqSettingCode)")
        } else {
            detectedChip = TopwayDspChip.ANDROID_GLOBAL
            refreshDspStatusLabel()
            Log.i(TAG, "TWUtil unavailable; using Android global 10-band DynamicsProcessing")
        }
    }

    /**
     * Applies 10-band EQ gains (`[-10.0f..+10.0f]` dB for `31 Hz .. 16 kHz`) to:
     * - Topway Hardware DSP chip via `0x0101` (equalizes Radio FM/AM, Bluetooth, ZLink, AND Android apps!), AND
     * - Android global `DynamicsProcessing` / `Equalizer` (`session 0`) when hardware DSP isn't confirmed yet
     *   so Android streaming apps (Spotify, YT Music, etc.) ALWAYS reflect EQ changes immediately!
     */
    fun apply10BandGains(gainsDb: List<Float>, enabled: Boolean) {
        val safeGains = List(10) { idx ->
            if (enabled) (gainsDb.getOrElse(idx) { 0f }).coerceIn(-10.0f, 10.0f) else 0f
        }
        lastAppliedGains = safeGains
        lastAppliedEnabled = enabled

        if (twUtil.isOpened) {
            applyToTopwayHardwareDsp(safeGains)
        }
        // Always mirror to Android global AudioFx if hardware chip ID wasn't confirmed (or not on Topway)
        if (!chipConfirmedFromMcu) {
            applyToAndroidGlobalAudioFx(safeGains, enabled)
        } else {
            releaseAndroidFx()
        }
    }

    private fun applyToTopwayHardwareDsp(gainsDb: List<Float>) {
        try {
            var rc = 0
            when (detectedChip) {
                TopwayDspChip.ROHM_BU32107 -> {
                    // Exact ROHM BU32107 protocol verified from com.tw.eq.apk:
                    // 1) write(0x0101, 0, 1) selects Custom/User EQ mode (0 = OFF/bypass, 6+ = presets!)
                    // 2) write(0x0101, bandIdx(1..16), rawVal(0..28, 14=0dB), biquad20Bytes)
                    // 3) write(0x0101, bandIdx + 16, qRaw(14 = Q 1.4))
                    rc = twUtil.write(MSG_EQ, 0, 1)
                    for (i in 0 until 10) {
                        val db = gainsDb[i].toDouble()
                        val rawVal = (db.roundToInt() + 14).coerceIn(0, 28)
                        val biquad = computeRohmBiquadBytes(
                            sampleRate = rohmSampleRate,
                            gainDb = db,
                            qFactor = 1.4,
                            freqHz = BAND_FREQS_HZ[i]
                        )
                        val bandIdx = i + 1
                        val bandRc = twUtil.write(MSG_EQ, bandIdx, rawVal, biquad)
                        if (bandRc != 0) rc = bandRc
                        twUtil.write(MSG_EQ, bandIdx + 16, 14)
                    }
                    // Explicitly flatten unused ROHM hardware bands 11..16 to 0 dB
                    for (j in 0 until 6) {
                        val bandIdx = 11 + j
                        val flatBiquad = computeRohmBiquadBytes(
                            sampleRate = rohmSampleRate,
                            gainDb = 0.0,
                            qFactor = 1.4,
                            freqHz = ROHM_EXTRA_BAND_FREQS_HZ[j]
                        )
                        twUtil.write(MSG_EQ, bandIdx, 14, flatBiquad)
                        twUtil.write(MSG_EQ, bandIdx + 16, 14)
                    }
                }

                TopwayDspChip.AK7604 -> {
                    // Exact AK7604 write verified in EQService.E & 04685e..04687c:
                    // 1) write(0x0101, 0, 1) -> Custom mode
                    // 2) write(0x0101, bandIdx(1..16), rawVal(0..240, 120=0dB), biquad30Bytes)
                    // 3) write(0x0101, bandIdx + 16, qRaw(22 = Q 2.2))
                    rc = twUtil.write(MSG_EQ, 0, 1)
                    for (i in 0 until 10) {
                        val db = gainsDb[i].toDouble()
                        val rawVal = ((db * 10.0).roundToInt() + 120).coerceIn(0, 240)
                        val biquad = computeAk7604BiquadBytes(
                            sampleRate = 48000,
                            gainDb = db,
                            qFactor = 2.2,
                            freqHz = BAND_FREQS_HZ[i]
                        )
                        val bandIdx = i + 1
                        val bandRc = twUtil.write(MSG_EQ, bandIdx, rawVal, biquad)
                        if (bandRc != 0) rc = bandRc
                        twUtil.write(MSG_EQ, bandIdx + 16, 22)
                    }
                }

                TopwayDspChip.PT2313 -> {
                    // Classic 3-band hardware EQ (Low=5, Mid=6, High=7, range 0..14, center 7)
                    rc = twUtil.write(MSG_EQ, 0, 1)
                    val low = ((gainsDb[0] + gainsDb[1] + gainsDb[2]) / 3f).roundToInt() + 7
                    val mid = ((gainsDb[4] + gainsDb[5] + gainsDb[6]) / 3f).roundToInt() + 7
                    val high = ((gainsDb[7] + gainsDb[8] + gainsDb[9]) / 3f).roundToInt() + 7
                    twUtil.write(MSG_EQ, 5, low.coerceIn(0, 14))
                    twUtil.write(MSG_EQ, 6, mid.coerceIn(0, 14))
                    twUtil.write(MSG_EQ, 7, high.coerceIn(0, 14))
                }

                else -> {
                    // ASP3702 / Standard Topway multi-band EQ (center 12)
                    rc = twUtil.write(MSG_EQ, 0, 1)
                    for (i in 0 until 10) {
                        val rawVal = (gainsDb[i].roundToInt() + 12).coerceIn(0, 24)
                        twUtil.write(MSG_EQ, i + 1, rawVal)
                    }
                }
            }
            lastWriteRc = rc
            refreshDspStatusLabel()
            Log.i(TAG, "Applied 10-band Auto-EQ to ${detectedChip.displayName} (ID=$detectedChipCode, rate=$rohmSampleRate, rc=$rc): ${gainsDb.map { "%.1f".format(it) }}")
        } catch (e: Exception) {
            Log.w(TAG, "Hardware DSP write failed, falling back to Android AudioFx: ${e.message}")
            applyToAndroidGlobalAudioFx(gainsDb, gainsDb.any { it != 0f })
        }
    }

    private fun applyToAndroidGlobalAudioFx(gainsDb: List<Float>, enabled: Boolean) {
        if (!enabled) {
            releaseAndroidFx()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val dp = dynamicsProcessing ?: run {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        1,
                        true,
                        10,
                        false,
                        0,
                        false,
                        0,
                        true
                    ).build()
                    DynamicsProcessing(0, 0, config).also { dynamicsProcessing = it }
                }
                val eq = DynamicsProcessing.Eq(true, true, 10)
                for (i in 0 until 10) {
                    val band = DynamicsProcessing.EqBand(true, BAND_FREQS_HZ[i].toFloat(), gainsDb[i])
                    eq.setBand(i, band)
                }
                dp.setPreEqAllChannelsTo(eq)
                dp.enabled = true
                return
            } catch (e: Exception) {
                Log.w(TAG, "DynamicsProcessing session 0 unavailable: ${e.message}")
                releaseAndroidFx()
            }
        }
        // Fallback: classic Android 5-band Equalizer on session 0
        try {
            val eq = fallbackEqualizer ?: Equalizer(0, 0).also { fallbackEqualizer = it }
            val bands = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            for (b in 0 until bands) {
                val mappedIdx = ((b.toFloat() / (bands - 1).coerceAtLeast(1)) * 9f).roundToInt().coerceIn(0, 9)
                val mb = (gainsDb[mappedIdx] * 100f).roundToInt().coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(b.toShort(), mb)
            }
            eq.enabled = true
        } catch (e: Exception) {
            Log.w(TAG, "Fallback Equalizer session 0 unavailable: ${e.message}")
        }
    }

    private fun releaseAndroidFx() {
        try {
            dynamicsProcessing?.enabled = false
            dynamicsProcessing?.release()
        } catch (_: Exception) {
        }
        try {
            fallbackEqualizer?.enabled = false
            fallbackEqualizer?.release()
        } catch (_: Exception) {
        }
        dynamicsProcessing = null
        fallbackEqualizer = null
    }

    fun release() {
        releaseAndroidFx()
        twUtil.close(HANDLER_NAME)
    }
}
