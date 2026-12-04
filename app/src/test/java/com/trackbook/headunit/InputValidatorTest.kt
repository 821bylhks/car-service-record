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
                cost = null,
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
    fun verifyBarPressureAndPreloadValidation() {
        val invalidBar = CornerSetup(pressureBar = 28.5) // PSI value rejected in bar mode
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

        val blankOptionalSetup = CornerSetup()
        assertEquals(ValidationResult.Valid, InputValidator.validateCornerSetup(blankOptionalSetup))
    }
}
