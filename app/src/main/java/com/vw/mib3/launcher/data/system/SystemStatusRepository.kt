package com.vw.mib3.launcher.data.system

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class SystemStatusState(
    val clockText: String = "12:00",
    val wifiConnected: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val cellularConnected: Boolean = false,
    val fallbackWeatherTempC: Float? = null
)

class SystemStatusRepository(private val context: Context) {

    companion object {
        private const val TAG = "SystemStatusRepository"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val _status = MutableStateFlow(readSnapshot(null))
    val status: StateFlow<SystemStatusState> = _status.asStateFlow()

    init {
        startPolling()
        startWeatherFallbackRefresh()
    }

    private fun startPolling() {
        scope.launch {
            while (isActive) {
                _status.value = readSnapshot(_status.value.fallbackWeatherTempC)
                delay(5_000L)
            }
        }
    }

    private fun startWeatherFallbackRefresh() {
        scope.launch {
            while (isActive) {
                val temp = fetchGpsWeatherTempOrNull()
                if (temp != null) {
                    _status.value = _status.value.copy(fallbackWeatherTempC = temp)
                }
                delay(20 * 60_000L) // Refresh every 20 minutes
            }
        }
    }

    private fun readSnapshot(existingWeather: Float?): SystemStatusState {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = connectivity?.activeNetwork
        val caps = connectivity?.getNetworkCapabilities(activeNetwork)

        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

        val btEnabled = try {
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter? = btManager?.adapter
            adapter?.isEnabled == true
        } catch (_: Exception) {
            false
        }

        return SystemStatusState(
            clockText = clockFormat.format(Date()),
            wifiConnected = wifi,
            bluetoothEnabled = btEnabled,
            cellularConnected = cell,
            fallbackWeatherTempC = existingWeather
        )
    }

    private fun fetchGpsWeatherTempOrNull(): Float? {
        val hasLocation = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasLocation) return null

        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val location = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                ?: return null

            val url =
                "https://api.open-meteo.com/v1/forecast?latitude=${location.latitude}&longitude=${location.longitude}&current=temperature_2m"
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val current = json.optJSONObject("current") ?: return null
                if (current.has("temperature_2m")) {
                    current.getDouble("temperature_2m").toFloat()
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Weather fallback unavailable: ${e.message}")
            null
        }
    }
}
