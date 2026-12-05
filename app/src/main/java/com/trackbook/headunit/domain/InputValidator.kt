package com.trackbook.headunit.domain

import android.view.KeyEvent
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.RallyMarker
import com.trackbook.headunit.model.ServiceRecord
import java.util.Locale
import kotlin.math.abs

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class Invalid(val reason: String) : ValidationResult()
}

enum class SwcTimerAction {
    START_PAUSE,
    DROP_MARKER,
    NONE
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
        cost: Double?,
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
        if (cost != null && cost < 0.0) {
            return ValidationResult.Invalid("Cost cannot be negative.")
        }
        return ValidationResult.Valid
    }

    fun validateCornerSetup(corner: CornerSetup, maxDamperClicks: Int = 36): ValidationResult {
        if (corner.pressureBar != null && corner.pressureBar !in 0.5..4.5) {
            return ValidationResult.Invalid("Tyre pressure must be between 0.50 and 4.50 bar.")
        }
        if (corner.camberDeg != null && corner.camberDeg !in -10.0..5.0) {
            return ValidationResult.Invalid("Camber must be between -10.0° and +5.0°.")
        }
        if (corner.toeDeg != null && corner.toeDeg !in -5.0..5.0) {
            return ValidationResult.Invalid("Toe must be between -5.0° and +5.0°.")
        }
        if (corner.springPreloadMm != null && corner.springPreloadMm !in 0.0..50.0) {
            return ValidationResult.Invalid("Spring preload must be between 0.0 and 50.0 mm.")
        }
        if (corner.compressionClicks != null && corner.compressionClicks !in 0..maxDamperClicks) {
            return ValidationResult.Invalid("Damper clicks must be between 0 and $maxDamperClicks.")
        }
        if (!corner.linkedDamper && corner.reboundClicks != null && corner.reboundClicks !in 0..maxDamperClicks) {
            return ValidationResult.Invalid("Rebound clicks must be between 0 and $maxDamperClicks.")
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

    fun metersPerSecondToKmh(speedMps: Float): Int {
        if (speedMps <= 0f || speedMps.isNaN()) return 0
        return (speedMps * 3.6f).toInt().coerceIn(0, 400)
    }

    fun formatTimerMillis(millis: Long): String {
        val sign = if (millis < 0) "-" else ""
        val absMs = abs(millis)
        val totalTenths = absMs / 100L
        val tenths = totalTenths % 10L
        val totalSeconds = totalTenths / 10L
        val seconds = totalSeconds % 60L
        val minutes = totalSeconds / 60L
        return String.format(Locale.US, "%s%02d:%02d.%d", sign, minutes, seconds, tenths)
    }

    fun rawBatteryVoltageToVolts(rawValue: Int, calibrationOffsetVolts: Double = 0.0): Double {
        val baseVolts = when {
            rawValue > 100_000 -> rawValue / 1_000_000.0
            rawValue > 100 -> rawValue / 1_000.0
            rawValue > 0 -> rawValue.toDouble()
            else -> 0.0
        }
        return (baseVolts + calibrationOffsetVolts).coerceAtLeast(0.0)
    }

    fun mapSwcKeyToTimerAction(
        keyCode: Int,
        isRallyTabActive: Boolean,
        isSwcControlEnabled: Boolean
    ): SwcTimerAction {
        if (!isRallyTabActive || !isSwcControlEnabled) return SwcTimerAction.NONE
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> SwcTimerAction.START_PAUSE
            KeyEvent.KEYCODE_VOLUME_DOWN -> SwcTimerAction.DROP_MARKER
            else -> SwcTimerAction.NONE
        }
    }

    fun formatMarkersReport(markers: List<RallyMarker>): String {
        if (markers.isEmpty()) return "No markers recorded yet."
        return markers.joinToString("\n\n") { m ->
            "Marker #${m.markerNumber}\n" +
                "Up: ${m.countUpFormatted}   |   Rem: ${m.countDownFormatted}\n" +
                "GPS: ${m.formattedLocation()}"
        }
    }
}
