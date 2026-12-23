package ru.movieq.tv.data.source.rutracker

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.config.RuTrackerSite

internal object RuTrackerAvailabilityPolicy {
    private const val PROBE_QUERY = "rutorrent_availability_check_7f3a9"
    val probeUrl = probeUrl(RuTrackerSite.DEFAULT)

    fun probeUrl(site: RuTrackerSite): String = site.searchUrlPrefix + PROBE_QUERY

    const val CLOUDFLARE = "Не пройден Cloudflare"
    const val LOGIN_REQUIRED = "Требуется вход"
    const val UNEXPECTED_PAGE = "Неожиданная страница"

    fun pageProblem(
        url: String,
        problem: String,
        normalTrackerPage: Boolean,
        httpError: Int?,
        normalLoginPage: Boolean = false,
        site: RuTrackerSite = RuTrackerSite.DEFAULT
    ): String? {
        val actual = url.toHttpUrlOrNull()
        if (actual == null || actual.host != site.host || !RuTrackerRequestPolicy.isTrusted(actual, site)) {
            return "Перенаправление"
        }
        // An HTTP 403/503 can carry a Cloudflare challenge page.
        when (problem) {
            RuTrackerPagePolicy.CLOUDFLARE -> return CLOUDFLARE
            RuTrackerPagePolicy.CAPTCHA -> if (!normalLoginPage) return "Требуется капча"
        }
        if (httpError != null && !(normalLoginPage && httpError in listOf(401, 403))) return "HTTP $httpError"
        // A genuine login form proves reachability, while search still needs a session.
        if (normalLoginPage && problem in listOf(RuTrackerPagePolicy.LOGIN, RuTrackerPagePolicy.CAPTCHA)) return LOGIN_REQUIRED

        return when {
            problem.isEmpty() && normalTrackerPage -> null
            else -> UNEXPECTED_PAGE
        }
    }
}
