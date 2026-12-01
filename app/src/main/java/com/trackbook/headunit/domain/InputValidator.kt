package com.trackbook.headunit.domain

import com.trackbook.headunit.model.CornerSetup

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class Invalid(val reason: String) : ValidationResult()
}

object InputValidator {

    fun validateServiceEntry(
        mileageKm: Int,
        previousMaxMileage: Int?,
        dateMillis: Long,
        nowMillis: Long,
        cost: Double,
        allowOdometerRollback: Boolean = false
    ): ValidationResult {
        if (mileageKm < 0) {
            return ValidationResult.Invalid("Mileage cannot be negative.")
        }
        if (!allowOdometerRollback && previousMaxMileage != null && mileageKm < previousMaxMileage) {
            return ValidationResult.Invalid("Mileage ($mileageKm km) is lower than last recorded ($previousMaxMileage km).")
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
}
