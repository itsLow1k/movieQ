package ru.movieq.tv.data.source.rutracker

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.config.RuTrackerSite

/** Session cookies may only travel over HTTPS to RuTracker's own hosts. */
internal object RuTrackerRequestPolicy {
    fun isTrusted(url: String, site: RuTrackerSite = RuTrackerSite.DEFAULT): Boolean =
        url.toHttpUrlOrNull()?.let { isTrusted(it, site) } == true

    fun isTrusted(url: HttpUrl, site: RuTrackerSite): Boolean =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            (url.host == site.host || url.host.endsWith(".${site.host}"))

    fun requireTrusted(url: String, site: RuTrackerSite): String {
        check(isTrusted(url, site)) { "Небезопасное перенаправление RuTracker" }
        return url
    }
}
