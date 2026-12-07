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

    // Standard HCT (Microntek / HCTGQ_HCT) MCU IR/SWC keyCodes for VOL+ and VOL-
    const val HCT_DEFAULT_VOL_UP_CODE = 19
    const val HCT_DEFAULT_VOL_DOWN_CODE = 20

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

    fun formatEngineRuntimeMillis(millis: Long): String {
        val safeMs = millis.coerceAtLeast(0L)
        val totalSeconds = safeMs / 1000L
        val seconds = totalSeconds % 60L
        val totalMinutes = totalSeconds / 60L
        val minutes = totalMinutes % 60L
        val hours = totalMinutes / 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun parseVoltageReading(raw: String?, calibrationOffsetVolts: Double = 0.0): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().replace("V", "", ignoreCase = true).trim()
        val numeric = cleaned.toDoubleOrNull() ?: return null
        if (numeric <= 0.0) return null

        val baseVolts = when {
            numeric > 100_000.0 -> numeric / 1_000_000.0 // microvolts
            numeric > 500.0 -> numeric / 1_000.0         // millivolts
            numeric > 45.0 -> numeric / 10.0             // decivolts (e.g. "114" -> 11.4V on HCT)
            else -> numeric                              // already in Volts (e.g. 11.4 or 14.2)
        }
        val calibrated = (baseVolts + calibrationOffsetVolts).coerceAtLeast(0.0)
        return if (calibrated in 5.0..24.0) calibrated else null
    }

    fun rawBatteryVoltageToVolts(rawValue: Int, calibrationOffsetVolts: Double = 0.0): Double {
        return parseVoltageReading(rawValue.toString(), calibrationOffsetVolts) ?: 0.0
    }

    data class GlobalSwcExecutionPlan(
        val switchToRallyTab: Boolean,
        val startTimer: Boolean,
        val toggleStartPause: Boolean,
        val dropMarker: Boolean
    )

    fun resolveGlobalSwcExecution(
        action: SwcTimerAction,
        isOnRallyTab: Boolean,
        isTimerRunning: Boolean,
        elapsedMs: Long
    ): GlobalSwcExecutionPlan {
        if (action == SwcTimerAction.NONE) {
            return GlobalSwcExecutionPlan(
                switchToRallyTab = false,
                startTimer = false,
                toggleStartPause = false,
                dropMarker = false
            )
        }
        val isIdleAtZero = !isTimerRunning && elapsedMs <= 0L
        return when (action) {
            SwcTimerAction.START_PAUSE -> GlobalSwcExecutionPlan(
                switchToRallyTab = !isOnRallyTab,
                startTimer = false,
                toggleStartPause = true,
                dropMarker = false
            )
            SwcTimerAction.DROP_MARKER -> if (isIdleAtZero) {
                GlobalSwcExecutionPlan(
                    switchToRallyTab = !isOnRallyTab,
                    startTimer = true,
                    toggleStartPause = false,
                    dropMarker = true
                )
            } else {
                GlobalSwcExecutionPlan(
                    switchToRallyTab = !isOnRallyTab,
                    startTimer = false,
                    toggleStartPause = false,
                    dropMarker = true
                )
            }
            SwcTimerAction.NONE -> GlobalSwcExecutionPlan(false, false, false, false)
        }
    }

    fun mapSwcKeyToTimerAction(
        keyCode: Int,
        isRallyTabActive: Boolean,
        isSwcControlEnabled: Boolean,
        learnedStartCode: Int = HCT_DEFAULT_VOL_UP_CODE,
        learnedMarkerCode: Int = HCT_DEFAULT_VOL_DOWN_CODE
    ): SwcTimerAction {
        if (!isRallyTabActive || !isSwcControlEnabled) return SwcTimerAction.NONE
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            learnedStartCode -> SwcTimerAction.START_PAUSE

            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MUTE,
            learnedMarkerCode -> SwcTimerAction.DROP_MARKER

            else -> SwcTimerAction.NONE
        }
    }

    fun mapHctMcuKeyToTimerAction(
        mcuKeyCode: Int,
        isRallyTabActive: Boolean,
        isSwcControlEnabled: Boolean,
        learnedStartCode: Int = HCT_DEFAULT_VOL_UP_CODE,
        learnedMarkerCode: Int = HCT_DEFAULT_VOL_DOWN_CODE
    ): SwcTimerAction = mapSwcKeyToTimerAction(
        keyCode = mcuKeyCode,
        isRallyTabActive = isRallyTabActive,
        isSwcControlEnabled = isSwcControlEnabled,
        learnedStartCode = learnedStartCode,
        learnedMarkerCode = learnedMarkerCode
    )

    fun formatMarkersReport(markers: List<RallyMarker>): String {
        if (markers.isEmpty()) return "No markers recorded yet."
        return markers.joinToString("\n\n") { m ->
            "Marker #${m.markerNumber}\n" +
                "Up: ${m.countUpFormatted}   |   Rem: ${m.countDownFormatted}\n" +
                "GPS: ${m.formattedLocation()}"
        }
    }

    /**
     * Parses the displayed on-screen count-up text (e.g., "01:00.0", "02:15.4") and returns
     * the newly reached whole minute (1, 2, 3...) if [isTimerRunning] is true and a new
     * minute boundary beyond [lastAnnouncedMinute] has been reached on screen.
     */
    fun computeScreenCountUpMinuteMilestone(
        displayedCountUpText: String,
        isTimerRunning: Boolean,
        lastAnnouncedMinute: Int
    ): Int? {
        if (!isTimerRunning) return null
        val parts = displayedCountUpText.trim().split(":")
        if (parts.size != 2) return null
        val minutes = parts[0].toIntOrNull() ?: return null
        val secondsPart = parts[1].toDoubleOrNull() ?: return null
        if (minutes <= 0 || secondsPart < 0.0) return null
        return if (minutes > lastAnnouncedMinute) minutes else null
    }

    fun computeElapsedWholeMinuteMilestone(
        elapsedMs: Long,
        lastAnnouncedMinute: Int
    ): Int? {
        if (elapsedMs < 60_000L) return null
        val currentMinute = (elapsedMs / 60_000L).toInt()
        return if (currentMinute > lastAnnouncedMinute) currentMinute else null
    }

    fun formatMinuteAnnouncementText(minute: Int): String {
        return if (minute == 1) "1 minute" else "$minute minutes"
    }
}
