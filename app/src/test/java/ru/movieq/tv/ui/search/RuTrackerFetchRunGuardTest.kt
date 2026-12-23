package ru.movieq.tv.ui.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuTrackerFetchRunGuardTest {
    @Test
    fun rejectsStaleRuns() {
        val guard = RuTrackerFetchRunGuard()
        guard.activate("first")
        assertTrue(guard.accepts("first"))
        guard.activate("second")
        assertFalse(guard.accepts("first"))
        assertTrue(guard.accepts("second"))
        guard.invalidate()
        assertFalse(guard.accepts("second"))
    }
}
