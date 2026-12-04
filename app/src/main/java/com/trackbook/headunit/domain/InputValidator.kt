package com.trackbook.headunit.domain

import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.ServiceRecord

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class Invalid(val reason: String) : ValidationResult()
}

data class CategoryReminder(
    val category: String,
    val lastMileageKm: Int,
    val intervalKm: Int,
    val dueMileageKm: Int,
    val remainingKm: Int,
    val isOverdue: Boolean
)

object InputValidator {

    fun validateServiceEntry(
        mileageKm: Int,
        previousMaxMileage: Int?,
        dateMillis: Long,
        nowMillis: Long,
        cost: Double,
        intervalKm: Int = 5_000,
        allowOdometerRollback: Boolean = true
    ): ValidationResult {
        if (mileageKm < 0) {
            return ValidationResult.Invalid("Mileage cannot be negative.")
        }
        if (!allowOdometerRollback && previousMaxMileage != null && mileageKm < previousMaxMileage) {
            return ValidationResult.Invalid("Mileage ($mileageKm km) is lower than last recorded ($previousMaxMileage km).")
        }
        if (intervalKm <= 0) {
            return ValidationResult.Invalid("Service interval must be greater than 0 km.")
        }
        if (dateMillis > nowMillis + 60_000L) {
            return ValidationResult.Invalid("Service date cannot be in the future.")
        }
        if (cost < 0.0) {
            return ValidationResult.Invalid("Cost cannot be negative.")
        }
        return ValidationResult.Valid
    }

    fun validateCornerSetup(corner: CornerSetup, maxDamperClicks: Int = 36): ValidationResult {
        if (corner.coldPressurePsi !in 10.0..60.0) {
            return ValidationResult.Invalid("Cold tyre pressure must be between 10.0 and 60.0 PSI.")
        }
        if (corner.camberDeg !in -10.0..5.0) {
            return ValidationResult.Invalid("Camber must be between -10.0° and +5.0°.")
        }
        if (corner.toeDeg !in -5.0..5.0) {
            return ValidationResult.Invalid("Toe must be between -5.0° and +5.0°.")
        }
        if (corner.compressionClicks !in 0..maxDamperClicks || corner.reboundClicks !in 0..maxDamperClicks) {
            return ValidationResult.Invalid("Damper clicks must be between 0 and $maxDamperClicks.")
        }
        return ValidationResult.Valid
    }

    fun calculateNextServiceMileage(lastMileageKm: Int?, intervalKm: Int = 10_000): Int {
        return (lastMileageKm ?: 0) + intervalKm
    }

    fun computeReminders(allRecords: List<ServiceRecord>): List<CategoryReminder> {
        val currentOdometer = allRecords.maxOfOrNull { it.mileageKm } ?: 0
        val activeRecords = allRecords.filter { !it.isEnded }
        if (activeRecords.isEmpty()) return emptyList()

        return activeRecords
            .groupBy { it.category.ifBlank { "Other" } }
            .mapNotNull { (category, records) ->
                val latestForCategory = records.maxByOrNull { it.mileageKm } ?: return@mapNotNull null
                val dueMileage = latestForCategory.mileageKm + latestForCategory.intervalKm
                val remaining = dueMileage - currentOdometer
                CategoryReminder(
                    category = category,
                    lastMileageKm = latestForCategory.mileageKm,
                    intervalKm = latestForCategory.intervalKm,
                    dueMileageKm = dueMileage,
                    remainingKm = remaining,
                    isOverdue = remaining < 0
                )
            }
            .sortedBy { it.dueMileageKm }
    }

    fun findEarliestReminder(allRecords: List<ServiceRecord>): CategoryReminder? {
        return computeReminders(allRecords).firstOrNull()
    }
}
