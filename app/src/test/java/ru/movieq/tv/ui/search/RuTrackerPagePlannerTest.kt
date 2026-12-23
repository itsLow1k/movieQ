package ru.movieq.tv.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuTrackerPagePlannerTest {
    private val first = "${ru.movieq.tv.config.RuTrackerSite.DEFAULT.searchUrlPrefix}1080p"

    @Test fun startIsAQueryParameterEvenWithFragmentsAndWindows1251() {
        val base = ru.movieq.tv.data.source.rutracker.RuTrackerUrlBuilder().buildSearchUrl("Я и +")
        val url = RuTrackerPagePlanner.buildPageUrl("$base#results", 50)
        assertEquals("$base&start=50#results", url)
        assertEquals(50, RuTrackerPagePlanner.extractStart(url))
        assertEquals(url, RuTrackerPagePlanner.buildPageUrl(url, 50))
        val repeated = RuTrackerPagePlanner.buildPageUrl("$base&start=0&start=10#results?start=1", 100)
        assertEquals("$base&start=100#results?start=1", repeated)
        assertEquals(100, RuTrackerPagePlanner.extractStart(repeated))
    }

    @Test fun resumeMatchesEquivalentQueryBytesAndKeepsChangedParametersPending() {
        val base = ru.movieq.tv.config.RuTrackerSite.DEFAULT.searchUrlPrefix.substringBefore('?')
        val pending = listOf("$base?nm=%DF+%E8&o=10&f%5B%5D=-1&start=50")
        val visible = "$base?start=50&f[]=-1&nm=%df%20%e8&o=10#results"
        assertTrue(RuTrackerPagePlanner.afterVisiblePage(pending, visible).isEmpty())
        for (different in listOf(
            visible.replace("%df", "%de"), visible.replace("o=10", "o=1"),
            visible.replace("f[]=-1", "f[]=24"), visible.replace("start=50", "start=100")
        )) assertEquals(pending, RuTrackerPagePlanner.afterVisiblePage(pending, different))
    }

    @Test fun resumeOnlySkipsThePageActuallyReadInTheVisibleWebView() {
        val pages = listOf("$first&start=50", "$first&start=100")
        assertEquals(pages.takeLast(1), RuTrackerPagePlanner.afterVisiblePage(pages, pages.first() + "#results"))
        assertEquals(pages, RuTrackerPagePlanner.afterVisiblePage(pages, first))
        assertEquals(pages, RuTrackerPagePlanner.afterVisiblePage(pages, pages.first().replace("1080p", "720p")))
        assertTrue(RuTrackerPagePlanner.afterVisiblePage(pages.take(1), pages.first()).isEmpty())
    }

    @Test
    fun resolvesRealAndConfiguredPageLimits() {
        val next = "$first&start=50"
        assertEquals(listOf(0), RuTrackerPagePlanner.resolvePageStarts(first, "", 10, 450))
        assertEquals(listOf(0, 50, 100, 150), RuTrackerPagePlanner.resolvePageStarts(first, next, 4, 450))
        assertEquals(listOf(0, 50, 100), RuTrackerPagePlanner.resolvePageStarts(first, next, 10, 100))
        assertEquals(10, RuTrackerPagePlanner.resolvePageStarts(first, next, 100, 5000).size)
    }

    @Test
    fun validatesTrustedTrackerUrl() {
        assertTrue(RuTrackerPagePlanner.isTrustedSearchUrl(first))
        assertFalse(RuTrackerPagePlanner.isTrustedSearchUrl("http://rutracker.org/forum/tracker.php?nm=x"))
        assertFalse(RuTrackerPagePlanner.isTrustedSearchUrl("https://evil.example/forum/tracker.php?nm=x"))
    }

    @Test
    fun keepsOnlyUnfinishedPageUrlsInOriginalOrder() {
        val pages = listOf("page-2", "page-3", "page-4")
        assertEquals(
            listOf("page-2", "page-4"),
            RuTrackerPagePlanner.remainingPageUrls(pages, setOf("page-3"))
        )
    }
}
