package ru.movieq.tv.data.settings

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.config.JacRedServers

class JacRedServerProfileTest {
    @Test fun publicServersAreDistinctNormalizedHttpsAddressesWithoutSharedKeys() {
        val urls = JacRedServers.publicUrls
        assertEquals(JacRedServers.DEFAULT_URL, urls.first())
        val choices = JacRedServerProfile.choices(emptyList(), RuTrackerInteraction())
        assertEquals(urls, choices.map { it.url })
        choices.forEach { profile ->
            assertTrue(profile.url.startsWith("https://"))
            assertEquals(profile, profile.normalized())
            assertTrue(profile.apiKey.isEmpty())
            assertFalse(profile.needsSaving)
        }
    }

    @Test fun removedPublicServersStayHiddenAndTheListCanBeEmpty() {
        val hidden = JacRedServers.publicUrls.toSet()
        val current = RuTrackerInteraction(jacRedUrl = JacRedServers.DEFAULT_URL)
        assertTrue(JacRedServerProfile.choices(emptyList(), current, hidden).isEmpty())
        val saved = JacRedServerProfile("https://own.example", "own-key")
        assertEquals(listOf(saved), JacRedServerProfile.choices(listOf(saved), current, hidden))
    }
    @Test fun choosingAPublicSuggestionAtTheLimitDoesNotEvictASavedServer() {
        val saved = List(JacRedServerProfile.MAX_SAVED) { JacRedServerProfile("https://$it.example", "key-$it") }
        val updated = JacRedServerProfile.upsert(saved, JacRedServerProfile(JacRedServers.DEFAULT_URL))
        assertEquals(saved, updated)
        assertEquals(saved, JacRedServerProfile.decode(JacRedServerProfile.encode(updated)))
    }
    @Test fun savedCredentialsAreScopedToTheirFullServerAddress() {
        val private = JacRedServerProfile("https://private.example:9117/api-proxy", "own-key")
        val saved = JacRedServerProfile.decode(JacRedServerProfile.encode(listOf(private)))
        val current = RuTrackerInteraction(jacRedUrl = private.url, jacRedApiKey = private.apiKey)
        val choices = JacRedServerProfile.choices(saved, current)
        assertEquals(private, choices.first())
        assertEquals("", choices.single { it.url == JacRedServers.DEFAULT_URL }.apiKey)
        assertFalse(choices.any { it.url == "https://private.example" })
        assertEquals(choices.map { it.url }.distinct().size, choices.size)
    }

    @Test fun legacyActiveServerSurvivesWithoutSavedProfilesAndOverridesStaleCredentials() {
        val current = RuTrackerInteraction(jacRedUrl = "https://jac.red", jacRedApiKey = "current")
        assertEquals("current", JacRedServerProfile.choices(listOf(JacRedServerProfile("https://jac.red", "old")), current).first().apiKey)
        assertEquals(emptyList<JacRedServerProfile>(), JacRedServerProfile.decode("broken json"))
    }

    @Test fun copiedLinksNormalizeButInvalidKeysAndCredentialUrlsAreRejected() {
        assertEquals("https://jac.red", JacRedServerProfile("[jac.red](https://jac.red?utm_source=test)").normalized().url)
        assertTrue(runCatching { JacRedServerProfile("https://user:pass@example.test").normalized() }.isFailure)
        assertTrue(runCatching { JacRedServerProfile("https://example.test", "key\r\nheader").normalized() }.isFailure)
        assertTrue(runCatching { JacRedServerProfile.encode(List(13) { JacRedServerProfile("https://$it.example") }) }.isFailure)
    }
}
