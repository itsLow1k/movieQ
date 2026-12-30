package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.domain.search.RuTrackerVideoForums

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.search.TorrentSortMode

class RuTrackerSearchFilteringTest {
    private fun fixture(): String = requireNotNull(javaClass.getResource("/rutracker/harry-potter-results-sanitized.html")).readText()

    @Test fun rejectedRowsDoNotHideAValidVideoWithTheSameTopicId() {
        val items = RuTrackerParser().parseTorrentItemsFromJson("""[
            {"title":"Audio","forumId":786,"url":"viewtopic.php?t=7","downloadUrl":"dl.php?t=7"},
            {"title":"Foreign","forumId":24,"url":"viewtopic.php?t=7","downloadUrl":"https://other.invalid/dl.php?t=7"},
            {"title":"Movie","forumId":24,"url":"viewtopic.php?t=7","downloadUrl":"dl.php?t=7"},
            {"title":"Duplicate","forumId":24,"url":"viewtopic.php?t=7","downloadUrl":"dl.php?t=7"}
        ]""")
        assertEquals("Movie", items.single().title)
    }

    @Test fun currentMarkupWithoutTorTopicPreservesForumSeedsAndVideoOnly() {
        val html = fixture()
        assertFalse(html.contains("torTopic"))
        val items = RuTrackerParser().parseTorrentItems(html)
        assertEquals(30, items.size)
        val show = items.first { it.url.endsWith("t=6935852") }
        assertEquals(24, show.forumId)
        assertEquals("5", show.seeds)
        assertEquals("10-Ноя-26", show.addedDate)
        assertTrue(show.forumName.contains("шоу"))
        assertFalse(items.any { it.forumId in setOf(786, 1909, 2046) })
        assertTrue(items.all { it.forumId in RuTrackerVideoForums.videoIds })
        assertEquals(items.size, items.map { it.url }.distinct().size)
    }

    @Test fun uploadDateComesFromTheLastColumnEvenWhenTheTitleContainsADate() {
        val parser = RuTrackerParser()
        fun date(cell: String) = parser.parseTorrentItems("""
            <tr><td><a href="tracker.php?f=1105">Фильмы</a></td>
            <td><a href="viewtopic.php?t=42">Фильм 15.01.2005 WEB-DL 1080p</a></td>
            <td><a href="dl.php?t=42">1 GB</a></td><td class="seedmed">20</td>
            <td class="row4 small nowrap"><p>$cell</p></td></tr>
        """.trimIndent()).single().addedDate
        assertEquals("04.12.2026 12:45", date("04.12.2026&nbsp;12:45"))
        assertEquals("Вчера 13:15", date("Вчера <b>13:15</b>"))
        assertEquals("2026-03-10", date("2026-03-10"))
        assertEquals("", date(""))
    }

    @Test fun paginationDoesNotInterpretFragmentsAsOffsets() {
        val parser = RuTrackerParser()
        val base = ru.movieq.tv.config.RuTrackerSite.DEFAULT.searchUrlPrefix + "x"
        val links = """<a href="tracker.php?nm=x&amp;start=50#results">2</a>
            <a href="tracker.php?nm=x#results?start=900">Anchor</a>"""
        val pages = parser.parseSearchPaginationFromHtml(links, "$base#results?start=500")
        assertEquals(50, pages.maxStart)
        assertEquals("$base&start=50#results", pages.nextUrl)
    }

    @Test fun paginationSurvivesPageWhoseRowsAreAllFilteredOut() {
        val html = """<html><body><form action="tracker.php"><table id="tor-tbl"><tr>
            <td><a href="tracker.php?f=786">Саундтреки</a></td>
            <td><a href="viewtopic.php?t=42">Soundtrack FLAC</a></td>
            <td><a href="dl.php?t=42">1 GB</a></td></tr></table></form>
            <a href="tracker.php?nm=x&amp;start=50">2</a></body></html>"""
        val parser = RuTrackerParser()
        assertTrue(parser.parseTorrentItems(html).isEmpty())
        assertTrue(parser.isNormalTrackerPage(html))
        assertTrue(parser.parseSearchPaginationFromHtml(html, "${ru.movieq.tv.config.RuTrackerSite.DEFAULT.searchUrlPrefix}x").nextUrl.contains("start=50"))
        val result = RuTrackerParser.CombinedSearchPageResult(emptyList(), RuTrackerParser.SearchPaginationInfo("next", 50), ready = true, normalTrackerPage = true)
        assertTrue(result.canReadResults)
        assertFalse(result.copy(ready = false).canReadResults)
        assertFalse(result.copy(sessionProblem = RuTrackerPagePolicy.LOGIN).canReadResults)
        assertFalse(result.copy(normalTrackerPage = false).canReadResults)
    }

    @Test fun searchUrlStaysCompactAndResetsRememberedForumSelection() {
        val url = RuTrackerUrlBuilder().buildSearchUrl("Гарри Поттер & x")
        assertTrue(url.contains("&o=10&s=2"))
        assertTrue(url.endsWith("&f%5B%5D=-1"))
        assertFalse(url.contains("&f[]="))
        assertTrue(url.length < 256)
        assertTrue(ru.movieq.tv.ui.search.RuTrackerPagePlanner.isTrustedSearchUrl(url))
        assertTrue(RuTrackerUrlBuilder().buildSearchUrl("x", TorrentSortMode.DATE).contains("&o=1&s=2"))
    }

    @Test fun spiderManQueryIsNotPollutedWithHundredsOfForumIds() {
        val url = RuTrackerUrlBuilder().buildSearchUrl("Spider-Man")
        val params = java.net.URI(url).rawQuery.split('&').associate { part ->
            val pair = part.split('=', limit = 2)
            java.net.URLDecoder.decode(pair[0], "windows-1251") to java.net.URLDecoder.decode(pair[1], "windows-1251")
        }
        assertEquals(mapOf("nm" to "Spider-Man", "o" to "10", "s" to "2", "f[]" to "-1"), params)
        assertTrue(url.length < 128)
    }
}
