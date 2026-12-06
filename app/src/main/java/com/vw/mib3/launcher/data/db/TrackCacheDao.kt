package com.vw.mib3.launcher.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackCacheDao {

    @Query("SELECT * FROM track_artwork_cache WHERE trackKey = :trackKey LIMIT 1")
    suspend fun getByKey(trackKey: String): TrackCacheEntity?

    @Query("SELECT * FROM track_artwork_cache WHERE trackKey = :trackKey LIMIT 1")
    fun observeByKey(trackKey: String): Flow<TrackCacheEntity?>

    @Query("SELECT * FROM track_artwork_cache WHERE status IN ('CACHED', 'STATIC_ONLY') ORDER BY updatedAt DESC")
    suspend fun getAllCachedTracks(): List<TrackCacheEntity>

    @Query("SELECT * FROM track_artwork_cache WHERE status = 'PENDING' ORDER BY updatedAt DESC")
    suspend fun getPendingTracks(): List<TrackCacheEntity>

    @Query("SELECT * FROM track_artwork_cache ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<TrackCacheEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: TrackCacheEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackCacheEntity)

    @Query(
        """
        UPDATE track_artwork_cache
        SET status = :status,
            localFilePath = :localFilePath,
            staticCoverLocalPath = :staticCoverLocalPath,
            updatedAt = :updatedAt
        WHERE trackKey = :trackKey
        """
    )
    suspend fun updateArtwork(
        trackKey: String,
        status: String,
        localFilePath: String?,
        staticCoverLocalPath: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE track_artwork_cache SET status = 'PENDING', updatedAt = :updatedAt WHERE status = 'UNAVAILABLE'")
    suspend fun resetUnavailableToPending(updatedAt: Long = System.currentTimeMillis())
}
