// Frozen pre-optimization HTML parser for an opt-in A/B benchmark. Never shipped in the app.
package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.search.TorrentVoiceOverDetector
import ru.movieq.tv.domain.search.TorrentVideoClassifier
import java.util.regex.Pattern

class RuTrackerParserBeforeOptimization {
    fun parseTorrentItems(html: String?): List<TorrentItem> {
        val items = ArrayList<TorrentItem>()
        if (html.isNullOrEmpty()) return items
        val downloads = DOWNLOAD_ANCHOR_REGEX.matcher(html)
        while (downloads.find() && items.size < MAX_PARSED_TORRENTS) {
            val topicId = downloads.group(2)
            val downloadUrl = normalizeRuTrackerUrl(downloads.group(1))
            val row = findNearestTableRow(html, downloads.start())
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
            val forumId = extractForumIdFromRow(row)
            if (title.isEmpty() || items.any { it.url == normalizeRuTrackerUrl(topicUrl) } || !isWantedVideoTorrent(title, forum, forumId)) continue
            items.add(TorrentItem(
                title, topicUrl, downloadUrl,
                extractSizeFromRow(row), extractSeedsFromRow(row), extractPeersFromRow(row),
                extractAddedDateFromRow(row), TorrentVoiceOverDetector.detect(title),
                forumId = forumId, forumName = forum
            ))
        }
        return items
    }

    private fun extractAddedDateFromRow(row: String): String {
        val text = cleanHtml(row)
        val patterns = listOf(
            "((?:Сегодня|Вчера)\\s+\\d{1,2}:\\d{2})",
            "(\\d{1,2}-[А-Яа-яA-Za-z]{3}-\\d{2}(?:\\s+\\d{1,2}:\\d{2})?)",
            "(\\d{1,2}\\.\\d{1,2}\\.\\d{2,4}(?:\\s+\\d{1,2}:\\d{2})?)",
            "(\\d{4}-\\d{1,2}-\\d{1,2}(?:\\s+\\d{1,2}:\\d{2})?)"
        )
        for (pattern in patterns) {
            val date = firstMatch(text, pattern)
            if (date.isNotEmpty()) return date
        }
        return ""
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
        val matcher = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(source)
        return if (matcher.find()) matcher.group(1) ?: "" else ""
    }

    private fun cleanHtml(value: String?): String {
        if (value == null) return ""
        return value.replace(HTML_TAG_REGEX, " ").replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#33;", "!").replace(WHITESPACE_REGEX, " ").trim()
    }

    fun normalizeRuTrackerUrl(href: String?): String {
        if (href.isNullOrEmpty()) return ""
        if (href.startsWith("http")) return href
        return RuTrackerSite.DEFAULT.forumUrl + href.replace("./", "")
    }

    private companion object {
        private const val MAX_PARSED_TORRENTS = 1000

        private val DOWNLOAD_ANCHOR_REGEX = Pattern.compile("""<a\b[^>]*href=['"]([^'"]*dl\.php\?t=(\d+)[^'"]*)['"][^>]*>""", Pattern.CASE_INSENSITIVE)
        private val TOPIC_ANCHOR_REGEX = Pattern.compile("""<a\b[^>]*href=['"]([^'"]*viewtopic\.php\?t=(\d+)[^'"]*)['"][^>]*>([\s\S]*?)</a>""", Pattern.CASE_INSENSITIVE)

        // Предкомпилированные regex-паттерны для горячего пути парсинга
        // (normalizeFilterText/cleanHtml вызываются на каждую раздачу).

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
    }
}
