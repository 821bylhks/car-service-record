package com.trackbook.headunit.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "service_records")
data class ServiceRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mileageKm: Int,
    val dateMillis: Long,
    val serviceType: String,
    val cost: Double,
    val workshopNotes: String
)
