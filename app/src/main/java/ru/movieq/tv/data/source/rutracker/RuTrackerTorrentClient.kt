package ru.movieq.tv.data.source.rutracker

import okhttp3.OkHttpClient
import ru.movieq.tv.data.network.ExternalNetwork
import okhttp3.Request
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.config.AppConfig
import ru.movieq.tv.config.RuTrackerConstants
import ru.movieq.tv.config.TorrServerApiConstants
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.MagnetLink
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.data.network.readLimitedBytes
import java.net.URL
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class RuTrackerTorrentClient(
    private val parser: RuTrackerParser,
    private val sessionProvider: SessionProvider,
    httpClient: OkHttpClient? = null
) : ru.movieq.tv.domain.torrserver.TorrentFileSource {
    private val site = parser.site
    private val httpClient = ExternalNetwork.calls(httpClient) {
        if (httpClient == null) connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        followRedirects(false).followSslRedirects(false)
    }
    interface SessionProvider {
        fun getCookies(): String?
        fun getUserAgent(): String?
    }

    override fun canResolveTorrent(item: TorrentItem?): Boolean =
        item != null && hasTorrentLink(item)

    @Throws(Exception::class)
    override suspend fun prepareTorrent(item: TorrentItem): TorrentPayload {
        val canonicalDownloadUrl = resolveDownloadUrl(item.downloadUrl, item.url)
        if (canonicalDownloadUrl.isEmpty()) {
            throw IllegalStateException("В ссылке RuTracker не найден topic id")
        }
        val bytes = downloadBytes(canonicalDownloadUrl, TorrServerApiConstants.TORRENT_ACCEPT, AppConfig.MAX_TORRENT_SIZE_BYTES)

        if (!looksLikeTorrent(bytes)) {
            val problem = parser.detectSessionProblem(String(bytes, 0, minOf(bytes.size, 65_536), Charset.forName("windows-1251")))
            throw IllegalStateException("RuTracker не отдал .torrent файл" + if (problem.isEmpty()) "" else ": $problem")
        }
        return TorrentPayload(
            topicId = extractTopicId(canonicalDownloadUrl).ifEmpty { UNKNOWN_TOPIC_ID },
            bytes = bytes
        )
    }

    @Throws(Exception::class)
    override suspend fun getMagnet(item: TorrentItem): String {
        val topicUrl = parser.normalizeRuTrackerUrl(item.url).ifEmpty {
            val topicId = extractTopicId(item.url).ifEmpty { extractTopicId(item.downloadUrl) }
            if (topicId.isEmpty()) "" else site.topicUrlPrefix + topicId
        }
        val bytes = downloadBytes(topicUrl, TorrServerApiConstants.HTML_ACCEPT, AppConfig.MAX_TOPIC_HTML_SIZE_BYTES)
        val html = String(bytes, Charset.forName("windows-1251"))
        val matcher = MAGNET_PATTERN.matcher(html.replace("&amp;", "&"))

        if (matcher.find()) {
            return normalizeMagnet(matcher.group())
        }
        throw IllegalStateException("Magnet-ссылка не найдена на странице раздачи")
    }

    private fun resolveDownloadUrl(downloadUrl: String?, topicUrl: String?): String {
        var topicId = extractTopicId(topicUrl)
        if (topicId.isEmpty()) topicId = extractTopicId(downloadUrl)
        return if (topicId.isEmpty()) parser.normalizeRuTrackerUrl(downloadUrl) else site.downloadUrlPrefix + topicId
    }

    // includeCookies-параметр убран: оба вызывающих метода (prepareTorrent,
    // getMagnet) всегда передавали true — параметр был мёртвым и никогда не
    // варьировался, cookies отправляются всегда.
    @Throws(Exception::class)
    private suspend fun downloadBytes(url: String, accept: String, maxSize: Int): ByteArray {
        var current = url
        for (redirect in 0..AppConfig.MAX_SAFE_REDIRECTS) {
            RuTrackerRequestPolicy.requireTrusted(current, site)
            val requestBuilder = Request.Builder()
                .url(current)
                .get()
                .header("Accept", accept)
                .header("Referer", site.indexUrl)

            safeUserAgent()?.let { requestBuilder.header("User-Agent", it) }
            val cookies = sessionProvider.getCookies()
            if (!cookies.isNullOrEmpty()) requestBuilder.header("Cookie", cookies)

            val (code, location, bytes) = downloadResponse(requestBuilder.build(), maxSize)
            if (code in 300..399) {
                if (location.isNullOrEmpty() || redirect == AppConfig.MAX_SAFE_REDIRECTS) {
                    throw IllegalStateException("RuTracker вернул некорректный redirect")
                }
                current = URL(URL(current), location).toString()
                continue
            }
            if (code < 200 || code >= 300) throw IllegalStateException("RuTracker вернул HTTP $code")
            return bytes
        }
        throw IllegalStateException("Слишком много redirect RuTracker")
    }

    private data class DownloadResponse(val code: Int, val location: String?, val bytes: ByteArray)

    private suspend fun downloadResponse(request: Request, maxSize: Int): DownloadResponse =
        httpClient.newCall(request).readCancellable { response ->
            val bytes = if (response.isSuccessful) {
                response.body.readLimitedBytes(maxSize) { IllegalStateException("Ответ RuTracker слишком большой") }
            } else ByteArray(0)
            DownloadResponse(response.code, response.header("Location"), bytes)
        }

    private fun safeUserAgent(): String? {
        val userAgent = sessionProvider.getUserAgent()
        return if (userAgent.isNullOrEmpty()) System.getProperty(RuTrackerConstants.USER_AGENT_SYSTEM_PROPERTY) else userAgent
    }

    companion object {
        private const val UNKNOWN_TOPIC_ID = "unknown"
        private val TOPIC_ID_PATTERN = Pattern.compile("[?&]t=(\\d+)")
        private val MAGNET_PATTERN = Pattern.compile("magnet:\\?xt=urn:btih:[^\"'<>\\s]+", Pattern.CASE_INSENSITIVE)

        fun hasTorrentLink(item: TorrentItem): Boolean =
            item.downloadUrl.isNotBlank() || extractTopicId(item.url).isNotEmpty()

        @JvmStatic
        fun extractTopicId(url: String?): String {
            if (url.isNullOrEmpty()) return ""
            val matcher = TOPIC_ID_PATTERN.matcher(url)
            return if (matcher.find()) matcher.group(1) ?: "" else ""
        }

        @JvmStatic
        @Throws(Exception::class)
        fun normalizeMagnet(value: String?): String {
            return MagnetLink.normalize(value)
        }

        fun magnetIdentity(value: String): String = MagnetLink.identity(value)

        @JvmStatic
        fun looksLikeTorrent(bytes: ByteArray?): Boolean {
            return TorrentMetainfo.isValid(bytes)
        }
    }
}
