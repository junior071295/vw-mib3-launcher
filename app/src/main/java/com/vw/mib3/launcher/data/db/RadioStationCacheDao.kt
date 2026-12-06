package com.vw.mib3.launcher.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RadioStationCacheDao {

    @Query("SELECT * FROM radio_station_cache WHERE stationKey = :stationKey LIMIT 1")
    suspend fun getByKey(stationKey: String): RadioStationCacheEntity?

    @Query("SELECT * FROM radio_station_cache WHERE frequencyKhzOr10Khz = :freq AND band = :band AND status = 'CACHED' ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestCachedByFrequency(band: String, freq: Int): RadioStationCacheEntity?

    @Query("SELECT * FROM radio_station_cache WHERE stationKey = :stationKey LIMIT 1")
    fun observeByKey(stationKey: String): Flow<RadioStationCacheEntity?>

    @Query("SELECT * FROM radio_station_cache WHERE status = 'PENDING' ORDER BY updatedAt ASC")
    suspend fun getPendingStations(): List<RadioStationCacheEntity>

    @Query("SELECT * FROM radio_station_cache ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<RadioStationCacheEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: RadioStationCacheEntity): Long

    @Query(
        """
        UPDATE radio_station_cache
        SET status = :status,
            logoLocalPath = :localPath,
            stationName = CASE WHEN :resolvedName IS NOT NULL AND LENGTH(:resolvedName) > 0 THEN :resolvedName ELSE stationName END,
            updatedAt = :updatedAt
        WHERE stationKey = :stationKey
        """
    )
    suspend fun updateResolvedStation(
        stationKey: String,
        status: String,
        localPath: String?,
        resolvedName: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE radio_station_cache SET status = 'PENDING' WHERE status = 'UNAVAILABLE'")
    suspend fun resetUnavailableToPending()
}
