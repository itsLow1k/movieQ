package ru.movieq.tv.ui.state

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy

class RuTrackerAvailabilityStateTest {
    @org.junit.Test
    fun otherSourcesRequireSuccessfulCheck() {
        for (source in ru.movieq.tv.data.settings.SourceSearchMode.values()) {
            if (source == ru.movieq.tv.data.settings.SourceSearchMode.HTML) continue
            val state = AuthUiState(source = source, authenticated = true)
            assertFalse(state.ruTrackerSearchAvailable)
            assertFalse(state.copy(ruTrackerSiteAvailable = false).ruTrackerSearchAvailable)
            val available = state.copy(ruTrackerSiteAvailable = true)
            assertFalse(available.copy(ruTrackerSiteChecking = true).ruTrackerSearchAvailable)
            assertTrue(available.ruTrackerSearchAvailable)
        }
    }

    @Test fun onlyConfirmedLoginCanStartRuTrackerSearch() {
        val state = AuthUiState(ruTrackerSiteProblem = "Таймаут проверки")
        assertFalse(AuthUiState().ruTrackerSearchAvailable)
        assertFalse(AuthUiState(ruTrackerSiteAvailable = true).ruTrackerSearchAvailable)
        assertFalse(AuthUiState(authenticated = true).ruTrackerSearchAvailable)
        assertFalse(state.copy(authenticated = true).ruTrackerSearchAvailable)
        assertFalse(state.ruTrackerSearchAvailable)
        assertEquals("Не удалось проверить RuTracker · Таймаут проверки", state.ruTrackerSiteStatus)
        assertFalse(state.copy(ruTrackerSiteChecking = true).ruTrackerSearchAvailable)
    }

    @Test fun loginRequiredKeepsSiteAvailableButDoesNotTrustCachedSessionCookies() {
        val state = AuthUiState(authenticated = true, ruTrackerSiteAvailable = true,
            ruTrackerSiteProblem = RuTrackerAvailabilityPolicy.LOGIN_REQUIRED)
        assertFalse(state.ruTrackerSearchAvailable)
        assertTrue(state.ruTrackerLoginRequired)
        assertFalse(state.ruTrackerLoggedIn)
        assertEquals("RuTracker доступен", state.ruTrackerSiteStatus)
        assertTrue(state.copy(ruTrackerSiteAvailable = true, ruTrackerSiteProblem = null).ruTrackerSearchAvailable)
        assertTrue(state.copy(ruTrackerSiteProblem = null).ruTrackerLoggedIn)
    }

    @Test fun cloudflareAllowsSearchOnlyWithSessionCookiesAndNoKnownLogout() {
        val state = AuthUiState(authenticated = true, ruTrackerSiteAvailable = false,
            ruTrackerSiteProblem = RuTrackerAvailabilityPolicy.CLOUDFLARE)
        assertFalse(state.ruTrackerSearchAvailable)
        val session = state.copy(cookies = "bb_session=test")
        assertTrue(session.ruTrackerSearchAvailable)
        assertFalse(session.copy(cookies = "cf_clearance=only").ruTrackerSearchAvailable)
        assertFalse(session.copy(authenticated = false).ruTrackerSearchAvailable)
        assertFalse(session.copy(ruTrackerSiteChecking = true).ruTrackerSearchAvailable)
        assertFalse(session.copy(ruTrackerSiteProblem = "HTTP 503").ruTrackerSearchAvailable)
        assertFalse(session.copy(ruTrackerSiteProblem = RuTrackerAvailabilityPolicy.LOGIN_REQUIRED).ruTrackerSearchAvailable)
        assertTrue(state.ruTrackerLoggedIn)
        assertTrue(state.ruTrackerChallengeRequired)
        assertEquals("RuTracker недоступен · Не пройден Cloudflare", state.ruTrackerSiteStatus)
    }
}
