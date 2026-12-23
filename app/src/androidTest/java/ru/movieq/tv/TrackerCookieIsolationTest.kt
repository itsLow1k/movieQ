package ru.movieq.tv

import android.webkit.CookieManager
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.source.rutracker.replaceSiteCookies

class TrackerCookieIsolationTest {
    @Test fun replacingAndClearingTrackerCookiesPreservesOtherOrigins() {
        val site = requireNotNull(RuTrackerSite.fromInput("tracker-fixture.invalid"))
        val other = "https://hdrezka-fixture.invalid/"
        val jar = CookieManager.getInstance()
        try {
            jar.setCookie(other, "dle_user_id=fixture; Path=/; Secure; HttpOnly")
            jar.setCookie(site.origin, "bb_data=old; Domain=${site.host}; Path=/forum/; Secure; HttpOnly")
            jar.setCookie(site.origin, "bb_data=oldHost; Path=/forum/; Secure; HttpOnly")
            replaceSiteCookies(site, "bb_session=fresh")
            assertFalse(jar.getCookie(site.forumUrl).orEmpty().contains("bb_data="))
            assertTrue(jar.getCookie(site.loginUrl).orEmpty().contains("bb_session=fresh"))
            assertTrue(jar.getCookie(other).orEmpty().contains("dle_user_id=fixture"))
            replaceSiteCookies(site, null)
            assertFalse(jar.getCookie(site.forumUrl).orEmpty().contains("bb_session="))
            assertTrue(jar.getCookie(other).orEmpty().contains("dle_user_id=fixture"))
        } finally {
            replaceSiteCookies(site, null)
            jar.setCookie(other, "dle_user_id=; Max-Age=0; Path=/; Secure; HttpOnly")
            jar.flush()
        }
    }
}
