package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.domain.search.RuTrackerVideoForums

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.parser.Parser
import ru.movieq.tv.config.RuTrackerConstants
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.search.TorrentVoiceOverDetector
import ru.movieq.tv.domain.search.TorrentVideoClassifier
import java.util.Locale
import java.util.regex.Pattern
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrl

internal const val MAX_PARSED_TORRENTS = 1000
// Shared by the WebView, fetched documents and the HTML fallback.
internal const val ADDED_DATE_PATTERN =
    """(?:Сегодня|Вчера)\s+\d{1,2}:\d{2}|(?:\d{1,2}-[А-Яа-яA-Za-z]{3}-\d{2}|\d{1,2}\.\d{1,2}\.\d{2,4}|\d{4}-\d{1,2}-\d{1,2})(?:\s+\d{1,2}:\d{2})?"""

class RuTrackerParser(val site: RuTrackerSite = RuTrackerSite.DEFAULT) {
    private val forumUrl = site.forumUrl.toHttpUrl()
    private val searchScripts = RuTrackerSearchScripts(site)

    fun buildCombinedExtractionScript(): String = searchScripts.buildCombinedExtractionScript()

    fun buildPaginatedFetchScript(
        runId: String,
        pageUrls: List<String>,
        totalPages: Int,
        maxConcurrentRequests: Int,
        pageTimeoutMs: Long
    ): String = searchScripts.buildPaginatedFetchScript(runId, pageUrls, totalPages, maxConcurrentRequests, pageTimeoutMs)

    /** Результат [buildCombinedExtractionScript] — раздачи + пагинация за один вызов. */
    data class CombinedSearchPageResult(
        val items: List<TorrentItem>, val pagination: SearchPaginationInfo,
        val sessionProblem: String = "", val ready: Boolean = false,
        val loggedIn: Boolean = false, val pageUrl: String = "", val normalTrackerPage: Boolean = false
    ) {
        val canReadResults: Boolean get() = ready && sessionProblem.isEmpty() && (items.isNotEmpty() || normalTrackerPage)
    }

    fun parseCombinedSearchPageResult(jsValue: String?): CombinedSearchPageResult {
        val decoded = decodeJavascriptString(jsValue)
        if (decoded.isEmpty()) return CombinedSearchPageResult(emptyList(), SearchPaginationInfo("", -1))
        return try {
            val json = JSONObject(decoded)
            val items = parseTorrentItemsFromArray(json.optJSONArray("items") ?: JSONArray())
            val pagination = SearchPaginationInfo(normalizeRuTrackerUrl(json.optString("nextUrl")), json.optInt("maxStart", -1))
            CombinedSearchPageResult(items, pagination, json.optString("sessionProblem"),
                json.optBoolean("ready"), json.optBoolean("loggedIn"), json.optString("pageUrl"), json.optBoolean("normalTrackerPage"))
        } catch (error: Exception) {
            AppErrorLogger.log("RuTrackerParser", "Failed to parse combined extraction result", error)
            CombinedSearchPageResult(emptyList(), SearchPaginationInfo("", -1))
        }
    }

    /** См. doc-комментарий [buildCombinedExtractionScript]. */
    data class SearchPaginationInfo(val nextUrl: String, val maxStart: Int)

    /**
     * БАГ: HTML regex-фолбэк парсинга (parseTorrentItems/searchService.parseHtml) не имел
     * СВОЕГО эквивалента пагинации — только JS-путь (buildCombinedExtractionScript) вычислял
     * nextUrl/maxStart. Из-за этого, когда JS-извлечение почему-то не находило раздачи (пустой
     * массив items — например, DOM ещё не до конца готов или изменилась разметка) и код уходил
     * в HTML regex-фолбэк (handleSearchHtml/handleVisibleSearchHtml в SearchController), даже
     * при УСПЕШНОМ regex-парсинге результатов пользователь получал результаты ТОЛЬКО с первой
     * страницы — RuTrackerParallelPageFetcher.fetchRemainingPages никогда не вызывался, потому
     * что пагинационные данные были просто недоступны на этом пути. Пользователь не видел
     * никакого предупреждения об этом — просто "находилось" меньше раздач, чем реально есть
     * на RuTracker, будто урезанный поиск — трудноуловимая логическая ошибка. Этот метод —
     * regex-аналог пагинационной части combinedExtractionScript, позволяющий и HTML-фолбэк
     * пути тоже строить корректный nextUrl/maxStart и запускать параллельную догрузку.
     */
    fun parseSearchPaginationFromHtml(html: String?, currentPageUrl: String?): SearchPaginationInfo {
        if (html.isNullOrEmpty()) return SearchPaginationInfo("", -1)
        val currentStart = extractStartParam(currentPageUrl)
        var maxStart = currentStart
        var bestStart = -1
        var bestHref = ""
        val matcher = PAGINATION_LINK_REGEX.matcher(html)
        while (matcher.find()) {
            val rawHref = matcher.group(1) ?: continue
            val href = rawHref.replace("&amp;", "&")
            val start = extractStartParam(href)
            if (start > maxStart) maxStart = start
            if (start > currentStart && (bestStart < 0 || start < bestStart)) {
                bestStart = start
                bestHref = href
            }
        }
        return SearchPaginationInfo(if (bestHref.isEmpty()) "" else normalizeRuTrackerUrl(bestHref), maxStart)
    }

    private fun extractStartParam(url: String?): Int {
        if (url.isNullOrEmpty()) return 0
        val matcher = START_PARAM_REGEX.matcher(url.substringBefore('#'))
        return if (matcher.find()) matcher.group(1)?.toIntOrNull() ?: 0 else 0
    }

    fun parseTorrentItemsFromJson(jsValue: String?): List<TorrentItem> {
        val json = if (jsValue?.trimStart()?.startsWith("[") == true) jsValue else decodeJavascriptString(jsValue)
        if (json.isEmpty()) return emptyList()
        return try {
            parseTorrentItemsFromArray(JSONArray(json))
        } catch (error: Exception) {
            AppErrorLogger.log("RuTrackerParser", "Failed to parse torrent items from extracted JSON", error)
            emptyList()
        }
    }

    /**
     * Общая логика разбора массива раздач из JSON, вынесенная из
     * parseTorrentItemsFromJson — переиспользуется также в
     * parseCombinedSearchPageResult (объединённый скрипт extraction+pagination
     * для первой страницы, см. buildCombinedExtractionScript).
     */
    private fun parseTorrentItemsFromArray(array: JSONArray): List<TorrentItem> {
        val items = ArrayList<TorrentItem>()
        val seenTopicUrls = HashSet<String>()
        var i = 0
        while (i < array.length() && items.size < MAX_PARSED_TORRENTS) {
            val jsonObject = array.getJSONObject(i++)
            val title = jsonObject.optString(RuTrackerConstants.JSON_TITLE)
            val forum = jsonObject.optString(RuTrackerConstants.JSON_FORUM)
            val forumId = jsonObject.optInt("forumId", 0)
            if (title.isEmpty() || !isWantedVideoTorrent(title, forum, forumId)) continue
            val topicUrl = normalizeRuTrackerUrl(jsonObject.optString(RuTrackerConstants.JSON_URL))
            val downloadUrl = normalizeRuTrackerUrl(jsonObject.optString(RuTrackerConstants.JSON_DOWNLOAD_URL))
            if (topicUrl.isNotEmpty() && downloadUrl.isNotEmpty() && seenTopicUrls.add(topicUrl.lowercase(Locale.ROOT))) {
                val peers = runCatching { jsonObject.optString(RuTrackerConstants.JSON_PEERS) }.getOrDefault("")
                items.add(
                    TorrentItem(
                        title,
                        topicUrl,
                        downloadUrl,
                        jsonObject.optString(RuTrackerConstants.JSON_SIZE),
                        jsonObject.optString(RuTrackerConstants.JSON_SEEDS),
                        peers,
                        jsonObject.optString(RuTrackerConstants.JSON_ADDED_DATE),
                        TorrentVoiceOverDetector.detect(title),
                        forumId = forumId,
                        forumName = forum
                    )
                )
            }
        }
        return items
    }

    fun parseTorrentItems(html: String?): List<TorrentItem> {
        val items = ArrayList<TorrentItem>()
        val seenTopicUrls = HashSet<String>()
        if (html.isNullOrEmpty()) return items
        val downloads = DOWNLOAD_ANCHOR_REGEX.matcher(html)
        while (downloads.find() && items.size < MAX_PARSED_TORRENTS) {
            val topicId = downloads.group(2)
            val downloadUrl = normalizeRuTrackerUrl(downloads.group(1))
            val row = findNearestTableRow(html, downloads.start())
            val forumId = extractForumIdFromRow(row)
            // The classifier always rejects known non-video IDs, regardless of title or codec.
            // Avoid parsing their titles, metadata and voice labels in the first place.
            if (RuTrackerVideoForums.isKnownNonVideo(forumId)) continue
            val candidates = TOPIC_ANCHOR_REGEX.matcher(row)
            var title = ""
            var topicUrl = ""
            while (candidates.find()) {
                if (candidates.group(2) != topicId) continue
                val candidate = cleanHtml(candidates.group(3))
                if (candidate.length > title.length) {
                    title = candidate
                    topicUrl = normalizeRuTrackerUrl(candidates.group(1))
                }
            }
            val forum = extractForumFromRow(row)
            if (title.isEmpty() || topicUrl in seenTopicUrls || !isWantedVideoTorrent(title, forum, forumId)) continue
            seenTopicUrls.add(topicUrl)
            items.add(TorrentItem(
                title, topicUrl, downloadUrl,
                extractSizeFromRow(row), extractSeedsFromRow(row), extractPeersFromRow(row),
                extractAddedDateFromRow(row), TorrentVoiceOverDetector.detect(title),
                forumId = forumId, forumName = forum
            ))
        }
        return items
    }

    fun detectSessionProblem(html: String?): String = RuTrackerPagePolicy.detectProblem(html)

    fun isNormalTrackerPage(html: String?): Boolean {
        return RuTrackerPagePolicy.isNormalTrackerPage(html)
    }

    fun decodeJavascriptString(value: String?): String {
        if (value.isNullOrEmpty() || value == "null") return ""
        return try {
            JSONArray("[$value]").getString(0)
        } catch (error: Exception) {
            AppErrorLogger.log("RuTrackerParser", "Failed to decode JavaScript string, using raw value fallback", error)
            value
        }
    }

    private fun extractAddedDateFromRow(row: String): String {
        // The last column is the upload date. The title often contains a broadcast date.
        val start = row.lastIndexOf("<td", ignoreCase = true)
        if (start < 0) return ""
        val end = row.indexOf("</td>", start, ignoreCase = true)
        if (end < 0) return ""
        val date = cleanHtml(row.substring(start, end).replace('\u00a0', ' '))
        return date.takeIf(ADDED_DATE::matches).orEmpty()
    }

    private fun findNearestTableRow(html: String, linkStartIndex: Int): String {
        val rowStart = html.lastIndexOf("<tr", linkStartIndex)
        val rowEnd = html.indexOf("</tr>", linkStartIndex)
        return if (rowStart >= 0 && rowEnd > rowStart) html.substring(rowStart, rowEnd + 5) else ""
    }

    private fun extractSizeFromRow(row: String): String {
        val size = firstMatch(row, "<a[^>]*href=['\"]dl\\.php\\?t=[^'\"]*['\"][^>]*>([\\s\\S]*?)</a>")
        return if (size.isNotEmpty()) cleanHtml(size) else cleanHtml(firstMatch(row, "([0-9]+(?:[\\.,][0-9]+)?\\s*(?:KB|MB|GB|TB|КБ|МБ|ГБ|ТБ))"))
    }

    private fun extractSeedsFromRow(row: String): String = cleanHtml(firstMatch(row,
        """<(?:td|b|span)[^>]*class=['"][^'"]*\bseed(?:med)?\b[^'"]*['"][^>]*>([\s\S]*?)</(?:td|b|span)>"""))

    // Пиры (личеры) не всегда присутствуют в разметке RuTracker — при любой
    // ошибке парсинга просто возвращаем пустую строку, не прерывая обработку раздачи.
    private fun extractPeersFromRow(row: String): String = runCatching {
        cleanHtml(firstMatch(row, "<td[^>]*class=['\"][^'\"]*leech[^'\"]*['\"][^>]*>([\\s\\S]*?)</td>"))
    }.getOrDefault("")

    private fun extractForumFromRow(row: String): String =
        cleanHtml(firstMatch(row, """<a\b[^>]*href=['"][^'"]*(?:viewforum|tracker)\.php\?f=\d+[^'"]*['"][^>]*>([\s\S]*?)</a>"""))

    private fun extractForumIdFromRow(row: String): Int =
        firstMatch(row, """(?:viewforum|tracker)\.php\?f=(\d+)""").toIntOrNull() ?: 0

    private fun isWantedVideoTorrent(title: String?, forum: String?, forumId: Int = 0): Boolean =
        TorrentVideoClassifier.classify(title.orEmpty(), forum.orEmpty(), forumId) == TorrentVideoClassifier.Kind.VIDEO

    private fun firstMatch(source: String?, regex: String): String {
        if (source == null) return ""
        val matcher = HTML_PATTERNS.getOrPut(regex) { Pattern.compile(regex, Pattern.CASE_INSENSITIVE) }.matcher(source)
        return if (matcher.find()) matcher.group(1) ?: "" else ""
    }

    private fun cleanHtml(value: String?): String {
        if (value == null) return ""
        if (value.all { it in '0'..'9' }) return value
        val text = if ('<' in value) value.replace(HTML_TAG_REGEX, " ") else value
        if ('&' !in text && '\u00a0' !in text) return text.replace(WHITESPACE_REGEX, " ").trim()
        // The size cell on every row uses these two entities. Decode other text once, like the DOM.
        val common = text.replace("&nbsp;", " ").replace("&#8595;", "↓")
        val decoded = if ('&' in common) Parser.unescapeEntities(common, false) else common
        return decoded.replace('\u00a0', ' ').replace(WHITESPACE_REGEX, " ").trim()
    }

    fun normalizeRuTrackerUrl(href: String?): String {
        if (href.isNullOrBlank()) return ""
        val url = forumUrl.resolve(href.replace("&amp;", "&")) ?: return ""
        if (RuTrackerRequestPolicy.isTrusted(url, site)) return url.toString()
        val canonicalSite = if (url.host == RuTrackerSite.LEGACY.host) RuTrackerSite.LEGACY else RuTrackerSite.DEFAULT
        if (url.host == canonicalSite.host && url.encodedPath.startsWith("/forum/") &&
            RuTrackerRequestPolicy.isTrusted(url, canonicalSite)
        ) {
            return url.newBuilder().host(site.host).build().toString()
        }
        return ""
    }

    private companion object {
        // Only private, constant patterns enter this cache. Pattern is immutable; Matcher stays per call.
        private val HTML_PATTERNS = ConcurrentHashMap<String, Pattern>()
        private val ADDED_DATE = Regex(ADDED_DATE_PATTERN, RegexOption.IGNORE_CASE)

        private val DOWNLOAD_ANCHOR_REGEX = Pattern.compile("""<a\b[^>]*href=['"]([^'"]*dl\.php\?t=(\d+)[^'"]*)['"][^>]*>""", Pattern.CASE_INSENSITIVE)
        private val TOPIC_ANCHOR_REGEX = Pattern.compile("""<a\b[^>]*href=['"]([^'"]*viewtopic\.php\?t=(\d+)[^'"]*)['"][^>]*>([\s\S]*?)</a>""", Pattern.CASE_INSENSITIVE)

        // Предкомпилированные regex-паттерны для горячего пути парсинга
        // (normalizeFilterText/cleanHtml вызываются на каждую раздачу).

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        // См. parseSearchPaginationFromHtml(): regex-эквивалент JS-логики поиска
        // ссылок пагинации (querySelectorAll('a[href*="tracker.php"][href*="start="]')).
        private val PAGINATION_LINK_REGEX = Pattern.compile("<a[^>]*href=[\"']([^\"']*tracker\\.php[^\"']*start=\\d+[^\"']*)[\"']", Pattern.CASE_INSENSITIVE)
        private val START_PARAM_REGEX = Pattern.compile("[?&]start=(\\d+)")

    }
}
