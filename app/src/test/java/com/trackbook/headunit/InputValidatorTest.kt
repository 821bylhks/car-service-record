package com.trackbook.headunit

import android.view.KeyEvent
import com.trackbook.headunit.domain.BackupExporter
import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.SwcTimerAction
import com.trackbook.headunit.domain.ValidationResult
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.RallyMarker
import com.trackbook.headunit.model.ServiceCategory
import com.trackbook.headunit.model.ServiceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InputValidatorTest {

    @Test
    fun verifyMileageCannotBeNegative() {
        val now = 1_700_000_000_000L
        val result = InputValidator.validateServiceEntry(
            mileageKm = -50,
            previousMaxMileage = 10_000,
            dateMillis = now,
            nowMillis = now,
            cost = null
        )
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun verifyMultiCategoryEarliestReminderLogic() {
        val now = 1_700_000_000_000L
        val records = listOf(
            ServiceRecord(
                id = 1,
                mileageKm = 69_000,
                dateMillis = now,
                category = ServiceCategory.ENGINE_OIL.displayName,
                serviceType = "Engine Oil",
                intervalKm = 5_000,
                cost = null,
                workshopNotes = "5W-30",
                isEnded = false
            ),
            ServiceRecord(
                id = 2,
                mileageKm = 73_000,
                dateMillis = now,
                category = ServiceCategory.ATF_GEARBOX.displayName,
                serviceType = "ATF",
                intervalKm = 20_000,
                cost = 180.0,
                workshopNotes = "Gearbox",
                isEnded = false
            ),
            ServiceRecord(
                id = 3,
                mileageKm = 75_500,
                dateMillis = now,
                category = ServiceCategory.TYRES.displayName,
                serviceType = "Tyres",
                intervalKm = 10_000,
                cost = 400.0,
                workshopNotes = "RE-71RS",
                isEnded = false
            )
        )

        val earliest = InputValidator.findEarliestReminder(records)!!
        assertEquals("Engine Oil", earliest.category)
        assertEquals(74_000, earliest.dueMileageKm)
        assertEquals(-1_500, earliest.remainingKm)
        assertTrue(earliest.isOverdue)
    }

    @Test
    fun verifySpeedometerMpsToKmhConversion() {
        assertEquals(0, InputValidator.metersPerSecondToKmh(0f))
        assertEquals(0, InputValidator.metersPerSecondToKmh(-2.5f))
        assertEquals(100, InputValidator.metersPerSecondToKmh(27.78f))
        assertEquals(142, InputValidator.metersPerSecondToKmh(39.45f))
    }

    @Test
    fun verifyRallyTimerFormattingIncludingOvertime() {
        assertEquals("00:00.0", InputValidator.formatTimerMillis(0L))
        assertEquals("04:18.6", InputValidator.formatTimerMillis(258_600L))
        assertEquals("-00:12.3", InputValidator.formatTimerMillis(-12_300L))
    }

    @Test
    fun verifyEngineRuntimeFormatting() {
        assertEquals("00:00:00", InputValidator.formatEngineRuntimeMillis(0L))
        assertEquals("01:39:24", InputValidator.formatEngineRuntimeMillis(((1 * 3600L) + (39 * 60L) + 24L) * 1000L))
    }

    @Test
    fun verifyHctVoltageParsingAcrossFormats() {
        assertEquals(11.4, InputValidator.parseVoltageReading("11.4V", 0.0)!!, 0.01)
        assertEquals(11.4, InputValidator.parseVoltageReading("114", 0.0)!!, 0.01)
        assertEquals(14.2, InputValidator.parseVoltageReading("14200", 0.0)!!, 0.01)
        assertEquals(14.2, InputValidator.rawBatteryVoltageToVolts(14_200_000, 0.0), 0.01)
        assertEquals(11.7, InputValidator.parseVoltageReading("11.4", 0.3)!!, 0.01)
    }

    @Test
    fun verifyHctMcuAndAndroidSwcMappingForRallyTimer() {
        assertEquals(
            SwcTimerAction.START_PAUSE,
            InputValidator.mapHctMcuKeyToTimerAction(
                mcuKeyCode = InputValidator.HCT_DEFAULT_VOL_UP_CODE,
                isRallyTabActive = true,
                isSwcControlEnabled = true
            )
        )
        assertEquals(
            SwcTimerAction.DROP_MARKER,
            InputValidator.mapHctMcuKeyToTimerAction(
                mcuKeyCode = InputValidator.HCT_DEFAULT_VOL_DOWN_CODE,
                isRallyTabActive = true,
                isSwcControlEnabled = true
            )
        )
        assertEquals(
            SwcTimerAction.NONE,
            InputValidator.mapSwcKeyToTimerAction(
                keyCode = KeyEvent.KEYCODE_VOLUME_UP,
                isRallyTabActive = false,
                isSwcControlEnabled = true
            )
        )
    }

    @Test
    fun verifyRallyMarkerReportFormatting() {
        assertEquals("No markers recorded yet.", InputValidator.formatMarkersReport(emptyList()))
        val markers = listOf(
            RallyMarker(1, "01:12.4", "08:47.6", 5.297123, 100.265432, 94)
        )
        val report = InputValidator.formatMarkersReport(markers)
        assertTrue(report.contains("Marker #1"))
        assertTrue(report.contains("01:12.4"))
        assertTrue(report.contains("08:47.6"))
        assertTrue(report.contains("5.297123, 100.265432"))
    }

    @Test
    fun verifyBarPressureAndPreloadValidation() {
        val invalidBar = CornerSetup(pressureBar = 28.5)
        assertTrue(InputValidator.validateCornerSetup(invalidBar) is ValidationResult.Invalid)

        val validLinkedSetup = CornerSetup(
            pressureBar = 2.05,
            camberDeg = -2.8,
            toeDeg = -0.05,
            springPreloadMm = 5.0,
            linkedDamper = true,
            compressionClicks = 8,
            reboundClicks = 8
        )
        assertEquals(ValidationResult.Valid, InputValidator.validateCornerSetup(validLinkedSetup))
    }

    @Test
    fun verifyDatabaseJsonBackupRoundTripAndMarkerExport() {
        val now = 1_791_936_000_000L
        val services = listOf(
            ServiceRecord(
                id = 7,
                mileageKm = 84_500,
                dateMillis = now,
                category = ServiceCategory.ENGINE_OIL.displayName,
                serviceType = "Motul 300V 5W-30",
                intervalKm = 5_000,
                cost = 135.50,
                workshopNotes = "Penang Workshop",
                isEnded = false
            )
        )
        val setups = listOf(
            CarSetupProfile(
                id = 3,
                presetName = "Sepang Dry",
                loggedAtMileage = 84_320,
                createdAtMillis = now,
                frontLeft = CornerSetup(2.00, -2.8, -0.05, 5.0, true, 8, 8),
                frontRight = CornerSetup(2.00, -2.8, -0.05, 5.0, true, 8, 8),
                rearLeft = CornerSetup(1.90, -2.2, 0.12, 5.0, false, 8, 10),
                rearRight = CornerSetup(1.90, -2.2, 0.12, 5.0, false, 8, 10)
            )
        )

        val json = BackupExporter.serializeDatabaseToJson(services, setups, now)
        val restored = BackupExporter.parseDatabaseFromJson(json)
        assertEquals(1, restored.services.size)
        assertEquals(84_500, restored.services[0].mileageKm)
        assertEquals(135.50, restored.services[0].cost!!, 0.01)
        assertEquals(1, restored.setups.size)
        assertEquals("Sepang Dry", restored.setups[0].presetName)
        assertEquals(10, restored.setups[0].rearRight.reboundClicks)

        val markers = listOf(
            RallyMarker(1, "01:12.4", "08:47.6", 5.297123, 100.265432, 94)
        )
        val csv = BackupExporter.serializeMarkersToCsv(markers)
        assertTrue(csv.contains("Marker,Stage_Elapsed_Up,Target_Remaining_Down,Latitude,Longitude,Speed_kmh"))
        assertTrue(csv.contains("1,01:12.4,08:47.6,5.297123,100.265432,94"))

        val markerJson = BackupExporter.serializeMarkersToJson(markers, "10:00.0", now)
        assertTrue(markerJson.contains("DriversBusyBox-RallyTimer"))
        assertTrue(markerJson.contains("01:12.4"))
    }
}
