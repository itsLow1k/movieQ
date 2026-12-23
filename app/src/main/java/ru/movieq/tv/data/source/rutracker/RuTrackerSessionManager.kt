package ru.movieq.tv.data.source.rutracker

import android.webkit.CookieManager
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.AppPreferences

class RuTrackerSessionManager(private val preferences: AppPreferences) {
    private val site = preferences.ruTrackerSite

    fun getRuTrackerCookies(): String {
        var cookies = CookieManager.getInstance().getCookie(site.forumUrl)
        if (hasAuthorizedSession(cookies)) return cookies

        cookies = CookieManager.getInstance().getCookie(site.origin)
        if (hasAuthorizedSession(cookies)) return cookies

        cookies = CookieManager.getInstance().getCookie(site.loginUrl)
        if (hasAuthorizedSession(cookies)) return cookies

        return ""
    }

    suspend fun getRuTrackerCookiesAsync(): String {
        val cookies = getRuTrackerCookies()
        return if (cookies.isNotEmpty()) cookies else preferences.getSavedCookiesAsync()
    }

    fun applyCookiesToCookieManager(cookies: String?) = replaceSiteCookies(site, cookies)

    fun clearCookieManager() = replaceSiteCookies(site, null)

    fun isRuTrackerUrl(url: String?): Boolean {
        return RuTrackerRequestPolicy.isTrusted(url.orEmpty(), site)
    }

    fun hasAuthorizedSession(cookies: String?): Boolean {
        return RuTrackerPagePolicy.hasSessionCookies(cookies)
    }
}

/** The WebView jar is shared with HDRezka. Only replace cookies for this tracker host. */
internal fun replaceSiteCookies(site: RuTrackerSite, cookies: String?) {
    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    val paths = listOf("/", "/forum", "/forum/", "/forum/login.php", "/forum/index.php",
        "/forum/tracker.php", "/forum/viewtopic.php", "/forum/dl.php")
    val expired = mutableSetOf<String>()
    fun expire(name: String, path: String) {
        // Chromium can serialize a host-only cookie with an explicit Domain attribute.
        val header = "$name=; Max-Age=0; Path=$path; Secure; HttpOnly"
        expired += header
        expired += "$header; Domain=${site.host}"
    }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) {
        for (path in paths) {
            val url = site.origin + path
            val httpUrl = url.toHttpUrl()
            for (header in CookieManagerCompat.getCookieInfo(manager, url)) {
                val cookie = Cookie.parse(httpUrl, header) ?: continue
                if (cookie.domain != site.host) continue
                expire(cookie.name, cookie.path)
            }
        }
    } else {
        // Older WebViews expose names only, so try each matching path.
        for (path in paths) {
            for (part in manager.getCookie(site.origin + path).orEmpty().split(';')) {
                val name = part.substringBefore('=', "").trim()
                if (name.isNotEmpty()) expire(name, path)
            }
        }
    }
    expired.forEach { manager.setCookie(site.origin, it) }
    cookies.orEmpty().split(';').map(String::trim).filter { it.indexOf('=') > 0 }.forEach {
        manager.setCookie(site.origin, "$it; Path=/; Secure")
    }
    manager.flush()
}
