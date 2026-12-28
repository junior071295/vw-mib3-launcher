package com.vw.mib3.launcher.data.topway

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import com.tw.service.xt.aidl.ITWCommandAidl
import com.tw.service.xt.aidl.ITWCommandCallbackAidl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class TopwayCommandState(
    val isBound: Boolean = false,
    val btConnected: Boolean = false,
    val btMusicPlaying: Boolean? = null,
    val reverseActive: Boolean = false,
    val systemVolume: Int = -1,
    val lastExtendedEvent: String = ""
)

/**
 * Native AIDL client for Topway TS10's exported `com.tw.service.xt.CommandService`
 * (`com.tw.service.xt.CommandService.Bind` — requires zero special permissions).
 *
 * Provides direct one-call hardware control for Radio FM/AM, Bluetooth A2DP Music,
 * universal Media controls, Volume, and receives live BT play-state / reverse / volume callbacks.
 */
class TopwayCommandRepository(private val context: Context) {

    companion object {
        private const val TAG = "TopwayCommandRepo"
        private const val SERVICE_PACKAGE = "com.tw.service.xt"
        private const val SERVICE_ACTION = "com.tw.service.xt.CommandService.Bind"
        private const val RECONNECT_DELAY_MS = 5_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var commandAidl: ITWCommandAidl? = null
    private var isServiceBound = false
    private var reconnectJob: Job? = null

    private val _state = MutableStateFlow(TopwayCommandState())
    val state: StateFlow<TopwayCommandState> = _state.asStateFlow()

    private val _debugSummary = MutableStateFlow("CmdSvc: esperando com.tw.service.xt...")
    val debugSummary: StateFlow<String> = _debugSummary.asStateFlow()

    var onBtPlayStateChanged: ((Boolean) -> Unit)? = null

    private val callback = object : ITWCommandCallbackAidl.Stub() {
        override fun onSystemVolume(volume: Int) {
            _state.value = _state.value.copy(systemVolume = volume)
        }

        override fun onVolumeStatus(status: Int) = Unit

        override fun onBtPhoneStatus(status: Int) = Unit

        override fun onBtCallStatus(status: Int, number: String?, name: String?) = Unit

        override fun onBtConnectedStatus(status: Int) {
            val connected = status != 0
            _state.value = _state.value.copy(btConnected = connected)
            updateDebug()
        }

        override fun onReverseStatus(status: Int) {
            _state.value = _state.value.copy(reverseActive = status != 0)
        }

        override fun onSleepStatus(status: Int) = Unit

        override fun onExtendedInterface(bundle: Bundle?) {
            if (bundle == null || bundle.isEmpty) return
            val action = bundle.getString("action").orEmpty()
            val eventSummary = if (action.isNotBlank()) {
                "$action(${bundle.keySet().joinToString(",")})"
            } else {
                bundle.keySet().joinToString(",")
            }
            if (action == "com.tw.bt.av.play") {
                val playState = bundle.getInt("playState", -1)
                val playing = when {
                    playState >= 0 -> playState == 1
                    bundle.containsKey("playState") -> bundle.getBoolean("playState", false)
                    else -> null
                }
                if (playing != null) {
                    _state.value = _state.value.copy(
                        btMusicPlaying = playing,
                        lastExtendedEvent = "bt.av.play=$playing"
                    )
                    onBtPlayStateChanged?.invoke(playing)
                    updateDebug()
                    return
                }
            }
            _state.value = _state.value.copy(lastExtendedEvent = eventSummary.take(60))
            updateDebug()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val aidl = ITWCommandAidl.Stub.asInterface(service)
            commandAidl = aidl
            _state.value = _state.value.copy(isBound = true)
            scope.launch {
                safeCall { aidl.registerTWCommandCallback(callback) }
                safeCall { aidl.btGetConnectedStatus() }
                safeCall { aidl.getVolume() }
                updateDebug()
            }
            Log.i(TAG, "Bound to com.tw.service.xt.CommandService")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            commandAidl = null
            isServiceBound = false
            _state.value = _state.value.copy(isBound = false)
            _debugSummary.value = "CmdSvc: desconectado (reintentando...)"
            scheduleReconnect()
        }

        override fun onBindingDied(name: ComponentName?) {
            commandAidl = null
            isServiceBound = false
            _state.value = _state.value.copy(isBound = false)
            scheduleReconnect()
        }
    }

    fun bind() {
        if (isServiceBound && commandAidl != null) return
        val intent = Intent(SERVICE_ACTION).apply {
            setPackage(SERVICE_PACKAGE)
        }
        try {
            val ok = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            isServiceBound = ok
            if (!ok) {
                _debugSummary.value = "CmdSvc: com.tw.service.xt no encontrado"
                scheduleReconnect()
            }
        } catch (e: Exception) {
            _debugSummary.value = "CmdSvc error: ${e.message}"
        }
    }

    fun unbind() {
        reconnectJob?.cancel()
        val aidl = commandAidl
        if (aidl != null) {
            safeCall { aidl.unRegisterTWCommandCallback(callback) }
        }
        if (isServiceBound) {
            safeCall { context.unbindService(connection) }
        }
        commandAidl = null
        isServiceBound = false
        _state.value = _state.value.copy(isBound = false)
    }

    // ---- Bluetooth A2DP Music Controls ----
    fun btOpenMusic(): Boolean = safeCall { commandAidl?.btOpenMusic() }
    fun btPlayPause(): Boolean = safeCall { commandAidl?.btPlayMusic() }
    fun btNext(): Boolean = safeCall { commandAidl?.btNext() }
    fun btPrevious(): Boolean = safeCall { commandAidl?.btPre() }

    // ---- Radio FM / AM Hardware Controls ----
    fun radioNext(): Boolean = safeCall { commandAidl?.radioNext() }
    fun radioPrevious(): Boolean = safeCall { commandAidl?.radioPre() }
    fun radioSearchNext(): Boolean = safeCall { commandAidl?.radioSearchNext() }
    fun radioSearchPrevious(): Boolean = safeCall { commandAidl?.radioSearchPre() }
    fun radioSetChannel(channelIndex: Int): Boolean = safeCall { commandAidl?.radioSetChannel(channelIndex) }
    fun radioOpenChannel(frequencyText: String): Boolean = safeCall { commandAidl?.radioOpenChannel(frequencyText) }
    fun radioBand(band: Int): Boolean = safeCall { commandAidl?.radioBand(band) }
    fun radioBandChange(): Boolean = safeCall { commandAidl?.radioBandChange() }

    // ---- Universal Topway Media Controls ----
    fun mediaPlay(): Boolean = safeCall { commandAidl?.mediaPlay() }
    fun mediaPause(): Boolean = safeCall { commandAidl?.mediaPause() }
    fun mediaNext(): Boolean = safeCall { commandAidl?.mediaNext() }
    fun mediaPrevious(): Boolean = safeCall { commandAidl?.mediaPre() }

    // ---- Audio Volume ----
    fun volumeUp(): Boolean = safeCall { commandAidl?.volumeUp() }
    fun volumeDown(): Boolean = safeCall { commandAidl?.volumeDown() }
    fun volumeMute(): Boolean = safeCall { commandAidl?.volumeMute() }
    fun setVolumeValue(value: Int): Boolean = safeCall { commandAidl?.volumeValue(value) }
    fun requestVolume(): Boolean = safeCall { commandAidl?.getVolume() }

    private fun updateDebug() {
        val s = _state.value
        _debugSummary.value = buildString {
            append(if (s.isBound) "CmdSvc OK" else "CmdSvc OFF")
            append(" | BT=${if (s.btConnected) "ON" else "OFF"}")
            s.btMusicPlaying?.let { append(" play=$it") }
            if (s.systemVolume >= 0) append(" vol=${s.systemVolume}")
            if (s.lastExtendedEvent.isNotBlank()) append(" ev=${s.lastExtendedEvent}")
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS)
            if (!isServiceBound) bind()
        }
    }

    private inline fun safeCall(block: () -> Unit): Boolean {
        if (commandAidl == null) return false
        return try {
            block()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "CommandService call failed", t)
            false
        }
    }
}
