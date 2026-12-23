package ru.movieq.tv.data.source.rutracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite

class RuTrackerAvailabilityPolicyTest {
    private val url = RuTrackerAvailabilityPolicy.probeUrl

    @Test fun confirmsRealTrackerContentOnlyOnTheTrustedOrigin() {
        assertNull(RuTrackerAvailabilityPolicy.pageProblem(url, "", true, null))
        assertEquals(
            RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE,
            RuTrackerAvailabilityPolicy.pageProblem(url, "", false, null)
        )
        for (redirect in listOf(
            url.replace(RuTrackerSite.DEFAULT.host, "example.org"),
            url.replace("https:", "http:"),
            url.replace(RuTrackerSite.DEFAULT.host, "${RuTrackerSite.DEFAULT.host}:8443")
        )) {
            assertEquals("Перенаправление", RuTrackerAvailabilityPolicy.pageProblem(redirect, "", true, null))
        }
        assertNull(RuTrackerAvailabilityPolicy.pageProblem(url.replace("tracker.php", "index.php"), "", true, null))
        assertNull(RuTrackerAvailabilityPolicy.pageProblem(url.substringBefore('?'), "", true, null))
    }

    @Test fun challengeAndHttpErrorsOverrideSearchMarkup() {
        assertEquals(
            RuTrackerAvailabilityPolicy.CLOUDFLARE,
            RuTrackerAvailabilityPolicy.pageProblem(url, RuTrackerPagePolicy.CLOUDFLARE, true, 403)
        )
        assertEquals("Требуется капча", RuTrackerAvailabilityPolicy.pageProblem(url, RuTrackerPagePolicy.CAPTCHA, false, null))
        assertEquals(RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE,
            RuTrackerAvailabilityPolicy.pageProblem(url, RuTrackerPagePolicy.LOGIN, false, null))
        assertEquals("HTTP 503", RuTrackerAvailabilityPolicy.pageProblem(url, "", true, 503))
    }

    @Test fun genuineLoginPageIsAnAuthenticationRequirementOnAnAvailableSite() {
        for (pageUrl in listOf(url, RuTrackerSite.DEFAULT.loginUrl, RuTrackerSite.DEFAULT.indexUrl)) {
            for (httpError in listOf(null, 401, 403)) {
                assertEquals(RuTrackerAvailabilityPolicy.LOGIN_REQUIRED,
                    RuTrackerAvailabilityPolicy.pageProblem(pageUrl, RuTrackerPagePolicy.LOGIN, false, httpError, normalLoginPage = true))
            }
        }
        assertEquals(RuTrackerAvailabilityPolicy.LOGIN_REQUIRED,
            RuTrackerAvailabilityPolicy.pageProblem(RuTrackerSite.DEFAULT.loginUrl, RuTrackerPagePolicy.CAPTCHA, false, null, normalLoginPage = true))
    }

    @Test fun loginMarkupDoesNotMakeRedirectsOrBlockingPagesAvailable() {
        assertEquals("Перенаправление", RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerSite.DEFAULT.loginUrl.replace(RuTrackerSite.DEFAULT.host, "example.org"), RuTrackerPagePolicy.LOGIN, false, null, true))
        assertEquals("Перенаправление", RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerSite.DEFAULT.loginUrl.replace("https:", "http:"), RuTrackerPagePolicy.LOGIN, false, null, true))
        assertEquals(RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE, RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerSite.DEFAULT.loginUrl, RuTrackerPagePolicy.LOGIN, false, null))
        assertEquals("HTTP 503", RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerSite.DEFAULT.loginUrl, RuTrackerPagePolicy.LOGIN, false, 503, true))
        assertEquals(RuTrackerAvailabilityPolicy.CLOUDFLARE, RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerSite.DEFAULT.loginUrl, RuTrackerPagePolicy.CLOUDFLARE, false, 403, true))
    }
}
