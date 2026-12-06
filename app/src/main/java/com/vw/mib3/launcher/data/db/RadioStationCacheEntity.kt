package com.vw.mib3.launcher.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.Locale

object RadioCacheStatus {
    const val PENDING = "PENDING"
    const val CACHED = "CACHED"
    const val UNAVAILABLE = "UNAVAILABLE"
}

/**
 * Offline-first Room table storing FM/AM station RDS names and locally cached station logo files
 * (`filesDir/radio_logos/...`) so radio artwork loads instantaneously without internet and queues
 * offline stations for automatic Wi-Fi synchronization.
 */
@Entity(tableName = "radio_station_cache")
data class RadioStationCacheEntity(
    @PrimaryKey
    val stationKey: String,
    val frequencyKhzOr10Khz: Int,
    val band: String,
    val stationName: String,
    val status: String = RadioCacheStatus.PENDING,
    val logoLocalPath: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        fun buildKey(band: String, frequencyRaw: Int, stationName: String): String {
            val cleanBand = if (band.uppercase(Locale.US).startsWith("AM")) "AM" else "FM"
            val cleanName = stationName.trim().lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
            return if (cleanName.isNotBlank()) {
                "${cleanBand}_${frequencyRaw}_$cleanName"
            } else {
                "${cleanBand}_$frequencyRaw"
            }
        }
    }
}
