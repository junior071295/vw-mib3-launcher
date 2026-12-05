package com.vw.mib3.launcher.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "vw_mib3_prefs")

data class LauncherSettings(
    val serverBaseUrl: String = DEFAULT_SERVER_URL,
    val baseOdometerKm: Double = DEFAULT_BASE_ODOMETER_KM,
    val accumulatedOdometerKm: Double = DEFAULT_BASE_ODOMETER_KM,
    val simulatorEnabled: Boolean = false
) {
    companion object {
        const val DEFAULT_SERVER_URL = "http://192.168.1.100:8080/"
        const val DEFAULT_BASE_ODOMETER_KM = 48200.0
    }
}

class LauncherPreferences(private val context: Context) {

    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_base_url")
        val BASE_ODOMETER = doublePreferencesKey("base_odometer_km")
        val ACCUMULATED_ODOMETER = doublePreferencesKey("accumulated_odometer_km")
        val SIMULATOR_ENABLED = booleanPreferencesKey("simulator_enabled")
    }

    val settingsFlow: Flow<LauncherSettings> = context.dataStore.data.map { prefs ->
        val baseOdo = prefs[Keys.BASE_ODOMETER] ?: LauncherSettings.DEFAULT_BASE_ODOMETER_KM
        LauncherSettings(
            serverBaseUrl = prefs[Keys.SERVER_URL] ?: LauncherSettings.DEFAULT_SERVER_URL,
            baseOdometerKm = baseOdo,
            accumulatedOdometerKm = prefs[Keys.ACCUMULATED_ODOMETER] ?: baseOdo,
            simulatorEnabled = prefs[Keys.SIMULATOR_ENABLED] ?: false
        )
    }

    suspend fun setServerBaseUrl(url: String) {
        val normalized = url.trim().let {
            when {
                it.isEmpty() -> LauncherSettings.DEFAULT_SERVER_URL
                it.endsWith("/") -> it
                else -> "$it/"
            }
        }
        context.dataStore.edit { it[Keys.SERVER_URL] = normalized }
    }

    suspend fun setBaseOdometerKm(km: Double) {
        val clamped = km.coerceAtLeast(0.0)
        context.dataStore.edit {
            it[Keys.BASE_ODOMETER] = clamped
            it[Keys.ACCUMULATED_ODOMETER] = clamped
        }
    }

    suspend fun saveAccumulatedOdometerKm(km: Double) {
        context.dataStore.edit {
            it[Keys.ACCUMULATED_ODOMETER] = km.coerceAtLeast(0.0)
        }
    }

    suspend fun setSimulatorEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SIMULATOR_ENABLED] = enabled }
    }
}
