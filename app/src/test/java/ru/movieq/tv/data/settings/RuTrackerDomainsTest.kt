package ru.movieq.tv.data.settings

import org.junit.Assert.*
import org.junit.Test

class RuTrackerDomainsTest {
    @Test fun normalizesCopiedHttpsDomainsAndRejectsPathsPortsCredentialsAndEmptyInput() {
        assertEquals("mirror.example", RuTrackerDomains.normalize(" HTTPS://Mirror.Example/ "))
        for (value in listOf("", " ", "http://mirror.example", "mirror.example/forum/", "mirror.example:443", "https://user@mirror.example"))
            assertNull(value, RuTrackerDomains.normalize(value))
    }

    @Test fun choicesPreserveLegacyActiveDomainsAndHiddenExamplesWithoutDuplicates() {
        val choices = RuTrackerDomains.choices(listOf("mirror.example", "MIRROR.EXAMPLE", "broken/input"), "mirror.example", setOf("rutracker.org"))
        assertEquals(listOf("mirror.example", "rutracker.net"), choices)
        assertEquals(listOf("rutracker.net"), RuTrackerDomains.choices(emptyList(), "rutracker.net", RuTrackerDomains.examples.toSet()))
    }

    @Test fun addingExamplesDoesNotUseCustomLimitAndAddingDuplicateDoesNotEvictOtherDomains() {
        val saved = List(RuTrackerDomains.MAX_SAVED) { "mirror$it.example" }
        assertEquals(saved, RuTrackerDomains.upsert(saved, "rutracker.net"))
        assertEquals(saved.toSet(), RuTrackerDomains.upsert(saved, saved.last()).toSet())
        assertTrue(runCatching { RuTrackerDomains.upsert(saved, "another.example") }.isFailure)
    }
}
