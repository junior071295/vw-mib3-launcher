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
    val tripOdometerKm: Double = 0.0,
    val isSimulatorEnabled: Boolean = false,
    val invertTurnSignals: Boolean = false,
    val spatialDspEnabled: Boolean = false,
    val autoEqEnabled: Boolean = false,
    val autoEqTargetId: String = "vw_balanced",
    val autoEqGainsDb: List<Float> = List(10) { 0f },
    val autoEqMeasuredDb: List<Float> = List(10) { 0f },
    val githubOwner: String = DEFAULT_GITHUB_OWNER,
    val githubRepo: String = DEFAULT_GITHUB_REPO
) {
    companion object {
        const val DEFAULT_SERVER_URL = "http://192.168.1.100:8080/"
        const val DEFAULT_BASE_ODOMETER_KM = 0.0
        const val DEFAULT_GITHUB_OWNER = "junior071295"
        const val DEFAULT_GITHUB_REPO = "vw-mib3-launcher"
    }
}

class LauncherPreferences(private val context: Context) {

    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_base_url")
        val BASE_ODOMETER = doublePreferencesKey("base_odometer_km")
        val ACCUMULATED_ODOMETER = doublePreferencesKey("accumulated_odometer_km")
        val TRIP_ODOMETER = doublePreferencesKey("trip_odometer_km")
        val SIMULATOR_ENABLED = booleanPreferencesKey("simulator_enabled")
        val INVERT_TURN_SIGNALS = booleanPreferencesKey("invert_turn_signals")
        val SPATIAL_DSP_ENABLED = booleanPreferencesKey("spatial_dsp_enabled")
        val AUTO_EQ_ENABLED = booleanPreferencesKey("auto_eq_enabled")
        val AUTO_EQ_TARGET = stringPreferencesKey("auto_eq_target")
        val AUTO_EQ_GAINS_CSV = stringPreferencesKey("auto_eq_gains_csv")
        val AUTO_EQ_MEASURED_CSV = stringPreferencesKey("auto_eq_measured_csv")
        val GITHUB_OWNER = stringPreferencesKey("github_owner")
        val GITHUB_REPO = stringPreferencesKey("github_repo")
    }

    private fun parseFloatList(csv: String?): List<Float> {
        if (csv.isNullOrBlank()) return List(10) { 0f }
        val parts = csv.split(',').mapNotNull { it.trim().toFloatOrNull() }
        return if (parts.size == 10) parts else List(10) { 0f }
    }

    val settingsFlow: Flow<LauncherSettings> = context.dataStore.data.map { prefs ->
        val baseOdo = prefs[Keys.BASE_ODOMETER] ?: LauncherSettings.DEFAULT_BASE_ODOMETER_KM
        LauncherSettings(
            serverBaseUrl = prefs[Keys.SERVER_URL] ?: LauncherSettings.DEFAULT_SERVER_URL,
            baseOdometerKm = baseOdo,
            accumulatedOdometerKm = prefs[Keys.ACCUMULATED_ODOMETER] ?: baseOdo,
            tripOdometerKm = prefs[Keys.TRIP_ODOMETER] ?: 0.0,
            isSimulatorEnabled = prefs[Keys.SIMULATOR_ENABLED] ?: false,
            invertTurnSignals = prefs[Keys.INVERT_TURN_SIGNALS] ?: false,
            spatialDspEnabled = prefs[Keys.SPATIAL_DSP_ENABLED] ?: false,
            autoEqEnabled = prefs[Keys.AUTO_EQ_ENABLED] ?: false,
            autoEqTargetId = prefs[Keys.AUTO_EQ_TARGET] ?: "vw_balanced",
            autoEqGainsDb = parseFloatList(prefs[Keys.AUTO_EQ_GAINS_CSV]),
            autoEqMeasuredDb = parseFloatList(prefs[Keys.AUTO_EQ_MEASURED_CSV]),
            githubOwner = prefs[Keys.GITHUB_OWNER]?.ifBlank { LauncherSettings.DEFAULT_GITHUB_OWNER }
                ?: LauncherSettings.DEFAULT_GITHUB_OWNER,
            githubRepo = prefs[Keys.GITHUB_REPO]?.ifBlank { LauncherSettings.DEFAULT_GITHUB_REPO }
                ?: LauncherSettings.DEFAULT_GITHUB_REPO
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

    suspend fun saveTripOdometerKm(km: Double) {
        context.dataStore.edit {
            it[Keys.TRIP_ODOMETER] = km.coerceAtLeast(0.0)
        }
    }

    suspend fun resetTripOdometer() {
        context.dataStore.edit {
            it[Keys.TRIP_ODOMETER] = 0.0
        }
    }

    suspend fun setSimulatorEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SIMULATOR_ENABLED] = enabled }
    }

    suspend fun setInvertTurnSignals(invert: Boolean) {
        context.dataStore.edit { it[Keys.INVERT_TURN_SIGNALS] = invert }
    }

    suspend fun setSpatialDspEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SPATIAL_DSP_ENABLED] = enabled }
    }

    suspend fun saveAutoEq(
        enabled: Boolean,
        targetId: String,
        gainsDb: List<Float>,
        measuredDb: List<Float>? = null
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AUTO_EQ_ENABLED] = enabled
            prefs[Keys.AUTO_EQ_TARGET] = targetId
            prefs[Keys.AUTO_EQ_GAINS_CSV] = gainsDb.joinToString(",") { "%.2f".format(java.util.Locale.US, it) }
            if (measuredDb != null) {
                prefs[Keys.AUTO_EQ_MEASURED_CSV] = measuredDb.joinToString(",") { "%.2f".format(java.util.Locale.US, it) }
            }
        }
    }

    suspend fun setGitHubRepo(owner: String, repo: String) {
        context.dataStore.edit {
            it[Keys.GITHUB_OWNER] = owner.trim().ifBlank { LauncherSettings.DEFAULT_GITHUB_OWNER }
            it[Keys.GITHUB_REPO] = repo.trim().ifBlank { LauncherSettings.DEFAULT_GITHUB_REPO }
        }
    }
}
