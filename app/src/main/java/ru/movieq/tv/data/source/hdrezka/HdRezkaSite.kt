package ru.movieq.tv.data.source.hdrezka

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object HdRezkaSite {
    const val DEFAULT_ORIGIN = "https://rezka.ag/"
    const val LOGIN_REQUIRED = "Требуется авторизация"
    const val BROWSER_REQUIRED = "Требуется проверка в браузере"
    private const val POSTER_CDN = "images.rzk.ist"
    val presetOrigins = listOf(DEFAULT_ORIGIN, "https://hdrezkavktest.org/", "https://rezka.fi/", "https://hdrezka.me/")

    fun choices(saved: Set<String>, current: String, hidden: Set<String>): List<String> =
        (presetOrigins.filterNot(hidden::contains) + saved.sorted() + current)
            .mapNotNull { origin(it)?.toString() }
            .distinct()

    fun origin(input: String): HttpUrl? {
        val address = input.trim()
        val url = (if ("://" in address) address else "https://$address").toHttpUrlOrNull()
            ?: return null
        return url.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
                it.encodedPath == "/" && it.query == null && it.fragment == null
        }
    }

    fun libraryUrl(address: String, current: String, allowed: List<String>): HttpUrl? {
        val saved = pageOrigin(address) ?: return null
        val url = address.toHttpUrlOrNull() ?: return null
        if (saved.toString() in allowed) return url
        // Only the catalogue path is portable between mirrors.
        val active = origin(current)?.takeIf { it.toString() in allowed } ?: return null
        return active.newBuilder().encodedPath(url.encodedPath).build()
    }

    fun startUrl(origin: HttpUrl, query: String?): HttpUrl {
        val title = query?.trim().orEmpty()
        if (title.isEmpty()) return origin
        return origin.newBuilder().addPathSegment("search").addPathSegment("")
            .addQueryParameter("do", "search")
            .addQueryParameter("subaction", "search")
            .addQueryParameter("q", title)
            .build()
    }

    fun isSameOrigin(origin: HttpUrl, address: String): Boolean =
        address.toHttpUrlOrNull()?.let { isSameOrigin(origin, it) } == true

    fun isSameOrigin(origin: HttpUrl, url: HttpUrl): Boolean =
        url.isHttps && url.host == origin.host && url.port == origin.port &&
            url.username.isEmpty() && url.password.isEmpty()

    fun isCleartextPoster(url: HttpUrl): Boolean =
        !url.isHttps && url.host == POSTER_CDN && url.port == 80 &&
            url.username.isEmpty() && url.password.isEmpty() && url.query == null

    fun cleartextPosterFallback(url: HttpUrl): HttpUrl? =
        if (url.isHttps && url.host == POSTER_CDN && url.port == 443) {
            url.newBuilder().scheme("http").build().takeIf(::isCleartextPoster)
        } else null

    fun pageOrigin(address: String): HttpUrl? =
        address.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()
}
