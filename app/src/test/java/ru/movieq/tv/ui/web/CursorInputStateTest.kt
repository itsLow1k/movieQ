package ru.movieq.tv.ui.web

import org.junit.Assert.*
import org.junit.Test

class CursorInputStateTest {
    @Test fun panelConfirmPressesAreNotConsumedByCursorGesture() {
        val state = CursorInputState()
        assertFalse(state.confirmOutsideContent(released = false))
        repeat(10) { assertFalse(state.confirmOutsideContent(released = false)) }
        assertFalse(state.confirmOutsideContent(released = true))
    }

    @Test fun webGestureReleaseCannotClickPanelAfterFocusMoves() {
        val state = CursorInputState()
        state.confirmDown(longPress = true)
        assertTrue(state.confirmOutsideContent(released = false))
        assertTrue(state.confirmOutsideContent(released = true))
        assertFalse(state.confirmOutsideContent(released = false))
        assertFalse(state.confirmOutsideContent(released = true))
    }
    @Test fun longOkSwitchesOnceAndConsumesRelease() {
        val state = CursorInputState()
        assertFalse(state.confirmDown(false))
        assertTrue(state.confirmDown(true))
        repeat(10) { assertFalse(state.confirmDown(true)) }
        assertTrue(state.confirmUp())
        assertFalse(state.confirmDown(false))
        assertFalse(state.confirmUp())
    }

    @Test fun switchingModeCannotInheritArrowAcceleration() {
        val state = CursorInputState()
        assertEquals(0L, state.arrowDown(1, 100, 100, false))
        assertEquals(1500L, state.arrowDown(1, 100, 1600, true))
        state.confirmDown(false)
        state.confirmDown(true)
        assertNull(state.arrowDown(1, 100, 1700, true))
        state.confirmUp()
        assertNull(state.arrowDown(1, 100, 1800, true))
        assertEquals(0L, state.arrowDown(1, 1900, 1900, false))
    }

    @Test fun releaseAndFocusChangeRequireFreshArrowPress() {
        val state = CursorInputState()
        state.arrowDown(1, 100, 100, false)
        state.arrowUp(1)
        assertNull(state.arrowDown(1, 100, 500, true))
        state.arrowDown(1, 600, 600, false)
        state.resetMovement()
        assertNull(state.arrowDown(1, 600, 900, true))
    }

    @Test fun directionAndPressIdentityCannotShareHoldDuration() {
        val state = CursorInputState()
        state.arrowDown(1, 100, 100, false)
        assertNull(state.arrowDown(2, 100, 1000, true))
        assertNull(state.arrowDown(1, 200, 1000, true))
        assertEquals(0L, state.arrowDown(2, 1100, 1100, false))
        assertEquals(50L, state.arrowDown(2, 1100, 1150, true))
    }

    @Test fun detachClearsConfirmGesture() {
        val state = CursorInputState()
        state.confirmDown(true)
        state.reset()
        assertFalse(state.confirmUp())
        assertEquals(0L, state.arrowDown(1, 100, 100, false))
    }
}
