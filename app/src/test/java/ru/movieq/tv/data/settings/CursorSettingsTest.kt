package ru.movieq.tv.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorSettingsTest {
    @Test fun shortPressStaysPreciseEvenWithOldDownTime() {
        assertEquals(12f, CursorSettings().movementStep(5000, repeated = false), 0f)
    }

    @Test fun holdingStartsPreciselyAndAcceleratesGradually() {
        val settings = CursorSettings()
        assertEquals(12f, settings.movementStep(599, true), 0f)
        assertEquals(12f, settings.movementStep(600, true), 0f)
        assertEquals(54f, settings.movementStep(900, true), 0f)
        assertEquals(96f, settings.movementStep(1200, true), 0f)
        assertEquals(96f, settings.movementStep(10000, true), 0f)
    }

    @Test fun disabledAccelerationKeepsSmallSteps() {
        assertEquals(8f, CursorSettings(step = 8, accelerationEnabled = false).movementStep(10000, true), 0f)
    }

    @Test fun invalidSettingsAndNegativeDurationStayWithinBounds() {
        val settings = CursorSettings(step = -10, holdStep = 999, accelerationDelayMs = -100)
        assertEquals(CursorSettings(4, 144, 200), settings.normalized())
        assertEquals(4f, settings.movementStep(-100, true), 0f)
        assertTrue(settings.movementStep(10000, true) <= 144f)
    }
}
