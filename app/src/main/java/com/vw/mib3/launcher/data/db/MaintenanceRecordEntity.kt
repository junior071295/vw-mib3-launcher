package com.vw.mib3.launcher.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

object MaintenanceSyncStatus {
    const val PENDING = "PENDING"
    const val SYNCED = "SYNCED"
    const val FAILED = "FAILED"
}

@Entity(tableName = "maintenance_records")
data class MaintenanceRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val serviceType: String,
    val odometerKm: Int,
    val timestamp: Long = System.currentTimeMillis(),
    val notes: String = "",
    val syncStatus: String = MaintenanceSyncStatus.PENDING
)
