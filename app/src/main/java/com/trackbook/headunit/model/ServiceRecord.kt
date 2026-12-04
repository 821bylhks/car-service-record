package com.trackbook.headunit.model

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class ServiceCategory(val displayName: String, val defaultIntervalKm: Int) {
    ENGINE_OIL("Engine Oil", 5_000),
    ATF_GEARBOX("ATF / Gearbox", 20_000),
    BRAKE_FLUID("Brake Fluid", 10_000),
    TYRES("Tyres", 10_000),
    ALIGNMENT("Alignment", 10_000),
    OTHER("Other", 10_000);

    companion object {
        fun fromDisplayName(name: String): ServiceCategory =
            entries.firstOrNull { it.displayName.equals(name, ignoreCase = true) } ?: OTHER
    }
}

@Entity(tableName = "service_records")
data class ServiceRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mileageKm: Int,
    val dateMillis: Long,
    val category: String = ServiceCategory.ENGINE_OIL.displayName,
    val serviceType: String,
    val intervalKm: Int = 5_000,
    val cost: Double? = null,
    val workshopNotes: String = "",
    val isEnded: Boolean = false
)
