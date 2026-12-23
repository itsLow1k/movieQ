package ru.movieq.tv.config

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchDefaultsTest {
    @Test
    fun visibleResultsDefaultIs20() {
        assertEquals(20, SearchDefaults.MAX_VISIBLE_RESULTS)
    }
}
