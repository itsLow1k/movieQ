package ru.movieq.tv.data

import android.webkit.CookieManager
import android.webkit.WebView
import ru.movieq.tv.config.RuTrackerConstants
import ru.movieq.tv.data.source.rutracker.RuTrackerSessionManager

class SessionRepository(private val appPreferences: AppPreferences) {
    data class SessionData(
        val cookies: String = "",
        val userAgent: String = defaultUserAgent()
    ) {
        override fun toString() = "SessionData(••••)"
        fun hasCookies(): Boolean = cookies.isNotEmpty()
    }

    data class RuTrackerCredentials(
        val login: String = "",
        val password: String = ""
    ) {
        override fun toString() = "RuTrackerCredentials(••••)"
        fun hasAnyValue(): Boolean = login.isNotEmpty() || password.isNotEmpty()
    }

    val ruTrackerSite = appPreferences.ruTrackerSite
    private val sessionManager = RuTrackerSessionManager(appPreferences)

    fun getCurrentCookies(): String = sessionManager.getRuTrackerCookies()

    suspend fun getSavedCookiesAsync(): String = appPreferences.getSavedCookiesAsync()

    suspend fun getSavedUserAgentAsync(): String = appPreferences.getSavedUserAgentAsync()

    suspend fun getRuTrackerCredentialsAsync(): RuTrackerCredentials = RuTrackerCredentials(
        login = appPreferences.getRuTrackerLoginAsync(),
        password = appPreferences.getRuTrackerPasswordAsync()
    )

    suspend fun saveRuTrackerCredentialsAsync(login: String?, password: String?): RuTrackerCredentials {
        appPreferences.saveRuTrackerCredentialsAsync(login, password)
        return RuTrackerCredentials(login?.trim().orEmpty(), password.orEmpty())
    }

    internal suspend fun updateRuTrackerCredentialsAsync(login: String?, password: String?) =
        appPreferences.updateRuTrackerCredentialsAsync(login, password)

    suspend fun restoreExistingSessionAsync(): SessionData {
        val userAgent = getSavedUserAgentAsync()
        val savedCookies = getSavedCookiesAsync()
        val currentCookies = sessionManager.getRuTrackerCookies()

        if (hasAuthorizedSession(currentCookies)) {
            if (currentCookies != savedCookies) {
                appPreferences.saveAuthSettingsAsync(currentCookies, userAgent)
            }
            return SessionData(currentCookies, userAgent)
        }

        if (savedCookies.isNotEmpty()) {
            applyCookies(savedCookies)
            val appliedCookies = sessionManager.getRuTrackerCookiesAsync().ifEmpty { savedCookies }
            if (appliedCookies != savedCookies) {
                appPreferences.saveAuthSettingsAsync(appliedCookies, userAgent)
            }
            return SessionData(appliedCookies, userAgent)
        }

        return SessionData(userAgent = userAgent)
    }

    suspend fun saveAuthSettingsAsync(cookies: String?, userAgent: String?): SessionData {
        val resolvedUserAgent = userAgent?.trim().orEmpty().ifEmpty { defaultUserAgent() }
        val resolvedCookies = cookies?.trim().orEmpty()
        appPreferences.saveAuthSettingsAsync(resolvedCookies, resolvedUserAgent)
        if (resolvedCookies.isNotEmpty()) {
            // Cookies just collected from WebView already have the correct domain/path/expiry.
            if (resolvedCookies != getCurrentCookies()) applyCookies(resolvedCookies)
        } else {
            sessionManager.clearCookieManager()
        }
        return SessionData(resolvedCookies, resolvedUserAgent)
    }

    suspend fun syncAuthSettingsFromCookieManagerAsync(userAgent: String?): SessionData {
        val resolvedUserAgent = userAgent?.trim().orEmpty().ifEmpty { getSavedUserAgentAsync() }.ifEmpty { defaultUserAgent() }
        val currentCookies = sessionManager.getRuTrackerCookies()
        val resolvedCookies = if (hasAuthorizedSession(currentCookies)) currentCookies else ""
        appPreferences.saveAuthSettingsAsync(resolvedCookies, resolvedUserAgent)
        if (resolvedCookies.isEmpty()) {
            sessionManager.clearCookieManager()
        }
        return SessionData(resolvedCookies, resolvedUserAgent)
    }

    suspend fun clearAuthSettingsAsync() {
        appPreferences.clearAuthSettingsAsync()
        sessionManager.clearCookieManager()
    }

    fun applyCookies(cookies: String?) {
        sessionManager.applyCookiesToCookieManager(cookies)
    }

    fun configureCookieManagerForWebView(webView: WebView?, acceptThirdPartyCookies: Boolean = true) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        if (webView != null) {
            cookieManager.setAcceptThirdPartyCookies(webView, acceptThirdPartyCookies)
        }
    }

    fun flushCookies() {
        CookieManager.getInstance().flush()
    }

    fun getCookie(url: String?): String = CookieManager.getInstance().getCookie(url).orEmpty()

    fun isRuTrackerUrl(url: String?): Boolean = sessionManager.isRuTrackerUrl(url)

    fun hasAuthorizedSession(cookies: String?): Boolean = sessionManager.hasAuthorizedSession(cookies)

    companion object {
        private fun defaultUserAgent(): String = System.getProperty(RuTrackerConstants.USER_AGENT_SYSTEM_PROPERTY).orEmpty()
    }
}
