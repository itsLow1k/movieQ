package ru.movieq.tv.data.source.rutracker

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class RuTrackerParserOptimizationTest {
    @Test fun sharedPatternsPreserveEveryFieldAcrossConcurrentCalls() {
        val parser = RuTrackerParser()
        val before = RuTrackerParserBeforeOptimization()
        val pages = listOf("harry-potter-results", "anime", "series-one", "series-two", "tutorials").map { name ->
            val html = requireNotNull(javaClass.getResource("/rutracker/$name-sanitized.html")).readText()
            html to before.parseTorrentItems(html).withDecodedSearchText()
        }
        val workers = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..8).flatMap { pages }.map { (html, expected) ->
                Callable { assertEquals(expected, parser.parseTorrentItems(html)) }
            }
            workers.invokeAll(tasks).forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun earlyRejectionAndDeduplicationMatchOriginalBehavior() {
        val row = """<tr><td><a href="tracker.php?f=%s">Раздел</a></td>
            <td><a href="viewtopic.php?t=42">Название WEB-DL 1080p</a></td>
            <td><a href="dl.php?t=42">1 GB</a></td><td><b class="seedmed">123</b></td></tr>"""
        val html = row.format(786) + row.format(1105) + row.format(1105)
        val expected = RuTrackerParserBeforeOptimization().parseTorrentItems(html)
        assertEquals(1, expected.size)
        assertEquals(expected, RuTrackerParser().parseTorrentItems(html))
    }
}

/** Only the encoded title and download arrow differ from the original fixtures. */
internal fun List<TorrentItem>.withDecodedSearchText() = map { item ->
    item.copy(
        title = org.jsoup.parser.Parser.unescapeEntities(item.title, false),
        size = item.size.replace("&#8595;", "↓")
    )
}
