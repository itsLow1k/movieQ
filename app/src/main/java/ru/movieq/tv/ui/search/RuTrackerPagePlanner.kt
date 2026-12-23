package ru.movieq.tv.ui.search

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.config.RuTrackerSite
import java.net.URI
import java.net.URLDecoder

object RuTrackerPagePlanner {
    const val MAX_SEARCH_PAGES = 10
    const val DEFAULT_PAGE_STEP = 50

    fun resolvePageStarts(
        firstPageUrl: String,
        knownNextUrl: String,
        maxPages: Int,
        knownMaxStart: Int
    ): List<Int> {
        val currentStart = extractStart(firstPageUrl)
        if (knownNextUrl.isBlank()) return listOf(currentStart)

        val userLimit = maxPages.coerceIn(1, MAX_SEARCH_PAGES)
        val nextStart = extractStart(knownNextUrl)
        val step = (nextStart - currentStart).takeIf { it > 0 } ?: DEFAULT_PAGE_STEP
        val realPageCount = if (knownMaxStart >= currentStart) {
            (knownMaxStart - currentStart) / step + 1
        } else {
            Int.MAX_VALUE
        }
        val pageCount = minOf(userLimit, realPageCount).coerceAtLeast(1)
        return List(pageCount) { currentStart + it * step }
    }

    fun extractStart(url: String?): Int {
        if (url.isNullOrBlank()) return 0
        return runCatching {
            URI(url).rawQuery
                ?.split('&')
                ?.firstOrNull { it.substringBefore('=') == "start" }
                ?.substringAfter('=', "")
                ?.toIntOrNull()
                ?: 0
        }.getOrDefault(0)
    }

    fun buildPageUrl(baseUrl: String, start: Int): String {
        val url = baseUrl.toHttpUrlOrNull() ?: return baseUrl
        // Keep the original Windows-1251 bytes. Only replace start, before any fragment.
        return url.newBuilder().setQueryParameter("start", start.toString()).build().toString()
    }

    fun remainingPageUrls(allPageUrls: List<String>, completedPageUrls: Set<String>): List<String> =
        allPageUrls.filterNot(completedPageUrls::contains)

    fun afterVisiblePage(pending: List<String>, visibleUrl: String?): List<String> {
        val page = visibleUrl?.let(::pageKey) ?: return pending
        return pending.filterNot { pageKey(it) == page }
    }

    // Same comparison as the fetch script. ISO-8859-1 maps each query byte to a distinct character.
    private fun pageKey(url: String): Pair<String, Map<String, List<String>>>? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        fun decode(raw: String) = URLDecoder.decode(raw, "ISO-8859-1")
        val params = runCatching {
            parsed.encodedQuery.orEmpty().split('&').filter(String::isNotEmpty).groupBy(
                { decode(it.substringBefore('=')) }, { decode(it.substringAfter('=', "")) }
            )
        }.getOrNull() ?: return null
        return parsed.newBuilder().query(null).fragment(null).build().toString() to params
    }

    fun isTrustedSearchUrl(url: String?, site: RuTrackerSite = RuTrackerSite.DEFAULT): Boolean {
        return isTrustedForumUrl(url, site) && runCatching {
            URI(url).path == "/forum/tracker.php"
        }.getOrDefault(false)
    }

    fun isTrustedForumUrl(url: String?, site: RuTrackerSite = RuTrackerSite.DEFAULT): Boolean {
        if (url.isNullOrBlank()) return false
        return runCatching {
            val uri = URI(url)
            uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals(site.host, ignoreCase = true) &&
                (uri.port == -1 || uri.port == 443) && uri.rawUserInfo == null &&
                uri.path.orEmpty().startsWith("/forum/")
        }.getOrDefault(false)
    }
}
