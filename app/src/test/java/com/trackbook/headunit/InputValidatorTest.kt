package com.trackbook.headunit

import android.view.KeyEvent
import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.SwcTimerAction
import com.trackbook.headunit.domain.ValidationResult
import com.trackbook.headunit.model.CornerSetup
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
    fun verifyBatteryVoltageScalingAndCalibration() {
        assertEquals(14.2, InputValidator.rawBatteryVoltageToVolts(14_200, 0.0), 0.01)
        assertEquals(14.2, InputValidator.rawBatteryVoltageToVolts(14_200_000, 0.0), 0.01)
        assertEquals(14.2, InputValidator.rawBatteryVoltageToVolts(4_200, 10.0), 0.01)
    }

    @Test
    fun verifySwcVolumeKeyMappingForRallyTimer() {
        assertEquals(
            SwcTimerAction.START_PAUSE,
            InputValidator.mapSwcKeyToTimerAction(
                keyCode = KeyEvent.KEYCODE_VOLUME_UP,
                isRallyTabActive = true,
                isSwcControlEnabled = true
            )
        )
        assertEquals(
            SwcTimerAction.LAP_SPLIT,
            InputValidator.mapSwcKeyToTimerAction(
                keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
                isRallyTabActive = true,
                isSwcControlEnabled = true
            )
        )
        // Must not intercept volume when on another tab or when disabled
        assertEquals(
            SwcTimerAction.NONE,
            InputValidator.mapSwcKeyToTimerAction(
                keyCode = KeyEvent.KEYCODE_VOLUME_UP,
                isRallyTabActive = false,
                isSwcControlEnabled = true
            )
        )
        assertEquals(
            SwcTimerAction.NONE,
            InputValidator.mapSwcKeyToTimerAction(
                keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
                isRallyTabActive = true,
                isSwcControlEnabled = false
            )
        )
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
}
