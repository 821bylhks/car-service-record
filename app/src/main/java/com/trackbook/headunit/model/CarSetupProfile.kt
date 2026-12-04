package com.trackbook.headunit.model

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey

data class CornerSetup(
    val pressureBar: Double? = null,
    val camberDeg: Double? = null,
    val toeDeg: Double? = null,
    val springPreloadMm: Double? = null,
    val linkedDamper: Boolean = true,
    val compressionClicks: Int? = null,
    val reboundClicks: Int? = null
)

@Entity(tableName = "car_setups")
data class CarSetupProfile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val presetName: String,
    val loggedAtMileage: Int,
    val createdAtMillis: Long = System.currentTimeMillis(),
    @Embedded(prefix = "fl_") val frontLeft: CornerSetup,
    @Embedded(prefix = "fr_") val frontRight: CornerSetup,
    @Embedded(prefix = "rl_") val rearLeft: CornerSetup,
    @Embedded(prefix = "rr_") val rearRight: CornerSetup
)
