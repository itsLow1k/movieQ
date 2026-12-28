package ru.movieq.tv.data.source.rutor

import java.io.IOException
import java.net.URLEncoder
import kotlin.time.TimeSource
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import ru.movieq.tv.config.AppConfig
import ru.movieq.tv.config.SearchDefaults
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes
import ru.movieq.tv.domain.model.MagnetLink
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.search.TorrentVoiceOverDetector

internal class RutorMirrorRedirect(val mirror: String) :
    IOException("Rutor: перенаправление на $mirror. Выберите это зеркало в настройках.")

internal class RutorUnknownPage : IOException("Rutor: зеркало вернуло нераспознанную страницу поиска.")

internal data class RutorSearchResult(val items: List<TorrentItem>, val partial: Boolean = false)

internal data class RutorResponse<T>(val value: T, val fallbackHost: String?)

internal suspend fun <T> withRutorFallback(
    origin: String,
    saved: List<String>,
    request: suspend (RutorClient) -> T
): RutorResponse<T> = withTimeoutOrNull(15_000L) {
    try {
        RutorResponse(request(RutorClient(origin)), null)
    } catch (error: java.net.SocketException) {
        if (origin !in RutorSite.mirrors || !error.message.orEmpty().contains("reset", ignoreCase = true)) throw error
        val alternate = RutorSite.mirrors.firstOrNull { it != origin && it in saved } ?: throw error
        RutorResponse(request(RutorClient(alternate)), RutorSite.origin(alternate)!!.host)
    }
} ?: throw java.net.SocketTimeoutException("Rutor: истекло время запроса.")

internal class RutorClient(input: String, httpClient: OkHttpClient? = null) {
    private val mirror = requireNotNull(RutorSite.origin(input))
    private val calls = ExternalNetwork.calls(httpClient) {
        cookieJar(CookieJar.NO_COOKIES)
        authenticator(Authenticator.NONE)
        followRedirects(false)
        followSslRedirects(false)
    }

    internal fun searchUrl(query: String): HttpUrl = mirror.newBuilder()
        .addPathSegments("search/0/0/000/0")
        .addEncodedPathSegment(URLEncoder.encode(query, "UTF-8").replace("+", "%20")).build()

    suspend fun checkAvailability() {
        val url = searchUrl("zzmovieqprobe83924")
        withTimeoutOrNull(SEARCH_TIMEOUT_MS) { loadPage(url, url) }
            ?: throw IOException("Rutor: истекло время проверки зеркала.")
    }

    suspend fun download(url: HttpUrl): ByteArray =
        get(url, { RutorSite.allowsDownload(mirror, it) }) { response ->
            response.body?.readLimitedBytes(AppConfig.MAX_TORRENT_SIZE_BYTES) {
                IOException("Rutor: файл .torrent слишком большой.")
            } ?: throw IOException("Rutor: пустой файл .torrent.")
        }

    suspend fun search(query: String, maxPages: Int): RutorSearchResult {
        if (query.length < 3) throw IOException("Rutor: введите минимум три символа для поиска.")
        val initialUrl = searchUrl(query)
        val items = linkedMapOf<String, TorrentItem>()
        val deadline = TimeSource.Monotonic.markNow()
        var url = initialUrl
        repeat(maxPages.coerceIn(1, MAX_PAGES)) {
            val page = try {
                val remaining = SEARCH_TIMEOUT_MS - deadline.elapsedNow().inWholeMilliseconds
                withTimeoutOrNull(remaining) { loadPage(url, initialUrl) }
                    ?: throw java.net.SocketTimeoutException("Rutor: истекло время поиска.")
            } catch (error: IOException) {
                if (items.isEmpty()) throw error
                return RutorSearchResult(items.values.toList(), partial = true)
            }
            var added = false
            for (item in page.items) {
                if (items.putIfAbsent(item.releaseId, item) == null) added = true
                if (items.size == SearchDefaults.SAFE_MAX_RESULTS) return RutorSearchResult(items.values.toList())
            }
            if (!added) return RutorSearchResult(items.values.toList())
            url = page.next ?: return RutorSearchResult(items.values.toList())
        }
        return RutorSearchResult(items.values.toList())
    }

    private suspend fun loadPage(url: HttpUrl, initialUrl: HttpUrl): Page =
        get(url, { RutorSite.sameOrigin(mirror, it) && searchPageNumber(it, initialUrl) != null }) { response ->
            val bytes = response.body?.readLimitedBytes(MAX_HTML_BYTES) { RutorUnknownPage() } ?: throw RutorUnknownPage()
            val document = Jsoup.parse(bytes.inputStream(), null, response.request.url.toString())
            val index = document.selectFirst("#index") ?: throw RutorUnknownPage()
            val count = resultCount.find(index.ownText())?.groupValues?.get(1)?.toIntOrNull()
                ?: throw RutorUnknownPage()
            val items = index.select("tr.gai, tr.tum").mapNotNull { parseRow(it, response.request.url) }
            if (items.isEmpty() && (count != 0 || index.selectFirst("tr.backgr") == null)) throw RutorUnknownPage()
            val pageNumber = searchPageNumber(response.request.url, initialUrl) ?: throw RutorUnknownPage()
            val next = index.select("a[href]").asSequence()
                .filter { it.text().toIntOrNull()?.minus(1) == pageNumber + 1 }
                .mapNotNull { response.request.url.resolve(it.attr("href")) }
                .firstOrNull { RutorSite.sameOrigin(mirror, it) && searchPageNumber(it, initialUrl) == pageNumber + 1 }
            Page(items, next)
        }

    private fun parseRow(row: Element, url: HttpUrl): TorrentItem? {
        val titleLink = row.selectFirst("a[href^=/torrent/]") ?: return null
        val details = url.resolve(titleLink.attr("href")) ?: return null
        val id = RutorSite.releaseId(details.toString()) ?: return null
        val title = titleLink.text()
        if (title.isBlank() || !RutorSite.sameOrigin(mirror, details)) return null
        val magnet = row.selectFirst("a[href^=magnet:]")?.attr("href")?.let {
            runCatching { MagnetLink.normalize(it) }.getOrNull()
        }.orEmpty()
        val download = row.selectFirst("a.downgif[href]")?.attr("href")?.let(url::resolve)
            ?.takeIf { RutorSite.allowsDownload(mirror, it) }?.toString().orEmpty()
        val cells = row.children()
        val date = cells.firstOrNull()?.text().orEmpty().replace(' ', '-')
        return TorrentItem(
            title = title, url = details.toString(), downloadUrl = download, source = TorrentSource.RUTOR,
            releaseId = id, magnetUrl = magnet, tracker = TorrentSource.RUTOR.label,
            size = cells.getOrNull(cells.size - 2)?.text()?.takeIf(sizePattern::matches).orEmpty(),
            addedDate = date, seeds = row.selectFirst(".green")?.text().orEmpty(),
            peers = row.selectFirst(".red")?.text().orEmpty(),
            voiceOver = TorrentVoiceOverDetector.detect(title)
        )
    }

    private fun searchPageNumber(url: HttpUrl, initial: HttpUrl): Int? {
        val segments = url.pathSegments
        if (segments.size != 6 || segments.first() != "search" || segments.drop(2) != initial.pathSegments.drop(2) ||
            url.query != null || url.fragment != null
        ) return null
        return segments[1].toIntOrNull()?.takeIf { it >= 0 }
    }

    private suspend fun <T> get(start: HttpUrl, allows: (HttpUrl) -> Boolean, read: (Response) -> T): T {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!allows(url)) {
                val known = RutorSite.mirrors.firstOrNull { RutorSite.sameOrigin(RutorSite.origin(it)!!, url) }
                if (known != null && !RutorSite.sameOrigin(mirror, url)) throw RutorMirrorRedirect(known)
                throw IOException("Rutor: недопустимый адрес перенаправления.")
            }
            val request = Request.Builder().url(url).build()
            val result = calls.newCall(request).readCancellable { response ->
                when {
                    response.code in redirectCodes -> Redirect(url.resolve(response.header("Location").orEmpty()))
                    response.isSuccessful -> Body(read(response))
                    else -> throw ru.movieq.tv.data.network.ApiHttpException(response.code, "Rutor: HTTP " + response.code + ".")
                }
            }
            when (result) {
                is Body -> return result.value
                is Redirect -> url = result.destination ?: throw IOException("Rutor: некорректное перенаправление.")
            }
        }
        throw IOException("Rutor: слишком много перенаправлений.")
    }

    private data class Page(val items: List<TorrentItem>, val next: HttpUrl?)
    private sealed interface Reply<out T>
    private data class Body<T>(val value: T) : Reply<T>
    private data class Redirect(val destination: HttpUrl?) : Reply<Nothing>

    private companion object {
        const val MAX_HTML_BYTES = 2 * 1024 * 1024
        const val SEARCH_TIMEOUT_MS = 15_000L
        const val MAX_PAGES = 10
        const val MAX_REDIRECTS = 3
        val redirectCodes = setOf(301, 302, 303, 307, 308)
        val resultCount = Regex("Результатов поиска\\s+(\\d+)")
        val sizePattern = Regex("[\\d.,]+\\s*[KMGT]?B", RegexOption.IGNORE_CASE)
    }
}
