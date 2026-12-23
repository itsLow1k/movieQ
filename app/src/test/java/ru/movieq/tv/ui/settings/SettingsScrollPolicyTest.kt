package ru.movieq.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsScrollPolicyTest {
    @Test fun selectedRowRemainsFullyInsideViewportAfterRelocation() {
        // Covers both directions, a row already visible, tall descriptions, and headings
        // that fit only when the usual ten-percent margins are reduced.
        for (viewport in listOf(240f, 400f, 600f)) {
            for (rowHeight in listOf(64f, 120f, 220f)) {
                for (heading in listOf(null, -40f, -150f, -500f)) {
                    for (rowTop in listOf(-250f, 0f, 100f, 550f)) {
                        val top = settingsRevealTop(heading, rowHeight, viewport)
                        val distance = settingsScrollDistance(rowTop + top, rowHeight - top, viewport)
                        val visibleTop = rowTop - distance
                        assertTrue("Row top clipped", visibleTop >= -0.001f)
                        assertTrue("Row description/padding clipped", visibleTop + rowHeight <= viewport + 0.001f)
                        if (heading != null && rowHeight - heading <= viewport) {
                            assertTrue("Heading should also fit", visibleTop + heading >= -0.001f)
                        }
                    }
                }
            }
        }
    }

    @Test fun oversizedHeadingRegionFallsBackToWholeRow() {
        assertEquals(0f, settingsRevealTop(-300f, 120f, 400f), 0f)
        assertEquals(-280f, settingsRevealTop(-280f, 120f, 400f), 0f)
    }

    @Test fun visibleRegionDoesNotMoveAgain() {
        assertEquals(0f, settingsScrollDistance(40f, 320f, 400f), 0f)
        assertEquals(0f, settingsScrollDistance(10f, 380f, 400f), 0f)
    }
}
