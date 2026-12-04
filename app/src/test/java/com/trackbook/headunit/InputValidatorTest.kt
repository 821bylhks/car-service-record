package com.trackbook.headunit

import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.ValidationResult
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.ServiceCategory
import com.trackbook.headunit.model.ServiceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            cost = 100.0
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
                cost = 120.0,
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
    fun verifyEndedRecordExcludedFromReminders() {
        val now = 1_700_000_000_000L
        val records = listOf(
            ServiceRecord(
                id = 1,
                mileageKm = 69_000,
                dateMillis = now,
                category = ServiceCategory.ENGINE_OIL.displayName,
                serviceType = "Engine Oil",
                intervalKm = 5_000,
                cost = 120.0,
                workshopNotes = "",
                isEnded = true
            ),
            ServiceRecord(
                id = 2,
                mileageKm = 75_500,
                dateMillis = now,
                category = ServiceCategory.TYRES.displayName,
                serviceType = "Tyres",
                intervalKm = 10_000,
                cost = 400.0,
                workshopNotes = "",
                isEnded = false
            )
        )

        val earliest = InputValidator.findEarliestReminder(records)!!
        assertEquals("Tyres", earliest.category)
        assertEquals(85_500, earliest.dueMileageKm)
        assertFalse(earliest.isOverdue)
    }

    @Test
    fun verifyFutureDateRejected() {
        val now = 1_700_000_000_000L
        val tomorrow = now + 86_400_000L
        val result = InputValidator.validateServiceEntry(
            mileageKm = 90_000,
            previousMaxMileage = 85_000,
            dateMillis = tomorrow,
            nowMillis = now,
            cost = 120.0
        )
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun verifyDamperClickBounds() {
        val invalidClick = CornerSetup(28.5, -2.8, -0.05, compressionClicks = -1, reboundClicks = 10)
        assertTrue(InputValidator.validateCornerSetup(invalidClick) is ValidationResult.Invalid)

        val validFullStiff = CornerSetup(28.5, -2.8, -0.05, compressionClicks = 0, reboundClicks = 0)
        assertEquals(ValidationResult.Valid, InputValidator.validateCornerSetup(validFullStiff))
    }

    @Test
    fun verifySignedCamberAndToeAngles() {
        val validTrackAlignment = CornerSetup(
            coldPressurePsi = 28.5,
            camberDeg = -3.2,
            toeDeg = 0.12,
            compressionClicks = 8,
            reboundClicks = 10
        )
        assertEquals(ValidationResult.Valid, InputValidator.validateCornerSetup(validTrackAlignment))
    }
}
