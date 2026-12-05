package com.vw.mib3.launcher.data.media

import android.media.audiofx.BassBoost
import android.media.audiofx.Virtualizer
import android.util.Log

/**
 * Lightweight Spatial DSP audio enhancement controller attached safely to Android output mix (session 0).
 * Gracefully degrades if the head unit DSP hardware restricts session 0 audio effects.
 */
class SpatialDspManager {

    companion object {
        private const val TAG = "SpatialDspManager"
    }

    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null

    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            release()
            return
        }
        try {
            if (virtualizer == null) {
                virtualizer = Virtualizer(0, 0).apply {
                    if (strengthSupported) {
                        setStrength(650) // Balanced wide car cabin soundstage
                    }
                    this.enabled = true
                }
            } else {
                virtualizer?.enabled = true
            }

            if (bassBoost == null) {
                bassBoost = BassBoost(0, 0).apply {
                    if (strengthSupported) {
                        setStrength(380) // Subtle tight low-end punch
                    }
                    this.enabled = true
                }
            } else {
                bassBoost?.enabled = true
            }
            Log.i(TAG, "Spatial DSP enabled on session 0")
        } catch (e: Exception) {
            Log.w(TAG, "Hardware DSP restricts session 0 Virtualizer/BassBoost: ${e.message}")
            release()
        }
    }

    fun release() {
        try {
            virtualizer?.enabled = false
            virtualizer?.release()
        } catch (_: Exception) {
        }
        try {
            bassBoost?.enabled = false
            bassBoost?.release()
        } catch (_: Exception) {
        }
        virtualizer = null
        bassBoost = null
    }
}
