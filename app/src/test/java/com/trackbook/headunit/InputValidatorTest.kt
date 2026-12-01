package com.trackbook.headunit

import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.ValidationResult
import com.trackbook.headunit.model.CornerSetup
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
            cost = 100.0
        )
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun verifyMileageIncreasesChronologically() {
        val now = 1_700_000_000_000L
        val rejected = InputValidator.validateServiceEntry(
            mileageKm = 80_000,
            previousMaxMileage = 82_450,
            dateMillis = now,
            nowMillis = now,
            cost = 85.0
        )
        assertTrue(rejected is ValidationResult.Invalid)

        val allowed = InputValidator.validateServiceEntry(
            mileageKm = 85_000,
            previousMaxMileage = 82_450,
            dateMillis = now,
            nowMillis = now,
            cost = 85.0
        )
        assertEquals(ValidationResult.Valid, allowed)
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

    @Test
    fun calculateNextService_usesCorrectInterval() {
        assertEquals(94_320, InputValidator.calculateNextServiceMileage(84_320, 10_000))
    }
}
