package com.vw.mib3.launcher.data.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.vw.mib3.launcher.MainActivity

/**
 * Ensures VW MIB3 Launcher opens automatically after a TS10 head unit reboot or ACC ON wake,
 * and signals MainActivity to auto-resume the last active media app cleanly.
 */
class BootAccReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootAccReceiver"
        const val EXTRA_AUTO_RESUME_MEDIA = "com.vw.mib3.launcher.EXTRA_AUTO_RESUME_MEDIA"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "Received boot/ACC event: $action -> launching VW MIB3 Launcher")
        try {
            val launch = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
                putExtra(EXTRA_AUTO_RESUME_MEDIA, true)
            }
            context.startActivity(launch)
        } catch (e: Exception) {
            Log.w(TAG, "Failed launching MainActivity on $action", e)
        }
    }
}
