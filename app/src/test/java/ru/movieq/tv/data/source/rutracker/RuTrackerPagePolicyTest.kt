package ru.movieq.tv.data.source.rutracker

import org.junit.Assert.*
import org.junit.Test

class RuTrackerPagePolicyTest {
    @Test fun accountLogoutLinksSupportFlagAndValueParameters() {
        listOf("login.php?logout", "login.php?logout=true", "/forum/login.php?logout=1&sid=abc",
            "https://rutracker.org/forum/login.php?sid=abc&logout", "login.php?mode=logout").forEach {
            assertTrue(it, RuTrackerPagePolicy.isLogoutLink(it))
        }
        listOf("login.php", "profile.php?mode=viewprofile", "viewtopic.php?text=logout",
            "login.php?redirect=logout", "login.php?logout_hint=1").forEach {
            assertFalse(it, RuTrackerPagePolicy.isLogoutLink(it))
        }
    }

    @Test fun cloudflareInterstitialBlocksEvenWithForumMarkup() {
        val html = """<title>Just a moment...</title><form id="challenge-form"></form><a href="tracker.php">Поиск</a>"""
        assertEquals(RuTrackerPagePolicy.CLOUDFLARE, RuTrackerPagePolicy.detectProblem(html))
        assertFalse(RuTrackerParser().isNormalTrackerPage(html))
    }

    @Test fun challengeSignalsMustBelongToTheSelectedOrigin() {
        val site = ru.movieq.tv.config.RuTrackerSite.DEFAULT
        val headers = mapOf("CF-Mitigated" to "Challenge")
        assertTrue(RuTrackerPagePolicy.isChallengeResponse(site.indexUrl, site, headers))
        assertTrue(RuTrackerPagePolicy.isChallengeResponse(site.origin + "/cdn-cgi/challenge-platform/h/g/", site))
        assertFalse(RuTrackerPagePolicy.isChallengeResponse(site.indexUrl, site))
        assertFalse(RuTrackerPagePolicy.isChallengeResponse("https://example.invalid/forum/", site, headers))
        assertFalse(RuTrackerPagePolicy.isChallengeResponse(site.indexUrl.replace("https:", "http:"), site, headers))
        assertEquals(RuTrackerPagePolicy.CLOUDFLARE, RuTrackerPagePolicy.detectProblem("<div id='challenge-stage'></div>"))
    }

    @Test fun loginWithCaptchaRequiresLoginButStandaloneCaptchaDoesNot() {
        val html = """<input name='login_username'><input name='login_password'><img src='/forum/captcha.php?id=42'>"""
        assertEquals(RuTrackerPagePolicy.LOGIN_CAPTCHA, RuTrackerPagePolicy.detectProblem(html))
        assertTrue(RuTrackerPagePolicy.requiresLogin(RuTrackerPagePolicy.detectProblem(html)))
        assertFalse(RuTrackerPagePolicy.requiresLogin(RuTrackerPagePolicy.detectProblem("<input name='captcha'>")))
    }

    @Test fun loginFormIsDetectedWithSingleQuotesWithoutLoginLink() {
        assertEquals(RuTrackerPagePolicy.LOGIN, RuTrackerPagePolicy.detectProblem("<input name='login_password' type='password'>"))
    }

    @Test fun normalPageWithLoginLinkOrCloudflareScriptIsNotAChallenge() {
        val html = """<title>Результаты поиска</title><a href='login.php'>Вход</a><a href='tracker.php'>Поиск</a>
            <script src='/cdn-cgi/challenge-platform/scripts/jsd/main.js'></script>
            <p>Обсуждение Cloudflare, Turnstile и captcha</p>"""
        assertEquals("", RuTrackerPagePolicy.detectProblem(html))
        assertTrue(RuTrackerParser().isNormalTrackerPage(html))
    }

    @Test fun unknownPageIsNotAnEmptySearchResult() {
        assertFalse(RuTrackerParser().isNormalTrackerPage("<title>Ошибка сервера</title>"))
        assertFalse(RuTrackerParser().isNormalTrackerPage(null))
        assertTrue(RuTrackerParser().isNormalTrackerPage("<form action='tracker.php'></form><p>Не найдено</p>"))
        assertFalse(RuTrackerParser().isNormalTrackerPage("<a href='tracker.php'>Поиск</a><p>Соединение с сервером не найдено</p>"))
    }

    @Test fun cookieNamesAndValuesMustBeRealSessionCandidates() {
        listOf(null, "", "bb_ssl=1", "bb_userid=0", "bb_userid=-1", "bb_session=", "bb_password=deleted", "other=bb_session=abc").forEach {
            assertFalse("Guest/invalid cookies: $it", RuTrackerPagePolicy.hasSessionCookies(it))
        }
        assertTrue(RuTrackerPagePolicy.hasSessionCookies("cf_clearance=xyz; bb_session=abc"))
        assertTrue(RuTrackerPagePolicy.hasSessionCookies("bb_userid=123"))
    }

    @Test fun sessionProblemPreventsParsingResultsBehindChallenge() {
        val result = RuTrackerSearchService(RuTrackerParser()).parseHtml(
            """<form id='challenge-form'></form><table><tr><td><a class='torTopic' href='viewtopic.php?t=42'>Film 1080p</a><a href='dl.php?t=42'>1 GB</a></td></tr></table>"""
        )
        assertTrue(result.items.isEmpty())
        assertEquals(RuTrackerPagePolicy.CLOUDFLARE, result.sessionProblem)
        assertFalse(result.normalTrackerPage)
    }
}
