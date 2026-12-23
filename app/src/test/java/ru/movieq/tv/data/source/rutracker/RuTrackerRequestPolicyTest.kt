package ru.movieq.tv.data.source.rutracker

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.search.RuTrackerPagePlanner

class RuTrackerRequestPolicyTest {
    @Test fun customDomainAppliesToSearchPaginationAndAvailability() {
        val site = requireNotNull(RuTrackerSite.fromInput(" HTTPS://Mirror.EXAMPLE/ "))
        val search = RuTrackerUrlBuilder(site).buildSearchUrl("test")
        assertEquals("mirror.example", site.host)
        assertEquals("https://mirror.example/forum/login.php", site.loginUrl)
        assertTrue(RuTrackerPagePlanner.isTrustedSearchUrl(search, site))
        assertFalse(RuTrackerPagePlanner.isTrustedSearchUrl(search))
        val parser = RuTrackerParser(site)
        assertEquals(site.topicUrlPrefix + "123",
            parser.normalizeRuTrackerUrl("https://rutracker.org/forum/viewtopic.php?t=123"))
        assertEquals("", parser.normalizeRuTrackerUrl("https://rutracker.net.example.org/forum/viewtopic.php?t=123"))
        assertNull(RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerAvailabilityPolicy.probeUrl(site), "", true, null, site = site
        ))
        assertEquals("Перенаправление", RuTrackerAvailabilityPolicy.pageProblem(
            RuTrackerAvailabilityPolicy.probeUrl(RuTrackerSite.DEFAULT), "", true, null, site = site
        ))
        assertEquals(RuTrackerSite.DEFAULT, RuTrackerSite.fromInput(" "))
        listOf("https://user@rutracker.net", "rutracker.net:8443", "rutracker.net/forum", "http://rutracker.net")
            .forEach { assertNull(it, RuTrackerSite.fromInput(it)) }
    }

    @Test fun urlResolutionPreservesAbsoluteAndRelativeForumLinks() {
        val parser = RuTrackerParser()
        val expected = "https://rutracker.net/forum/viewtopic.php?t=123"
        for (href in listOf("viewtopic.php?t=123", "./viewtopic.php?t=123", "/forum/viewtopic.php?t=123",
            "//rutracker.net/forum/viewtopic.php?t=123", "https://rutracker.org/forum/viewtopic.php?t=123", expected)) assertEquals(expected, parser.normalizeRuTrackerUrl(href))
    }

    @Test fun authenticatedRequestsRejectWrongHostsPortsCredentialsAndHttp() {
        listOf("https://rutracker.net/forum/dl.php?t=1", "https://dl.rutracker.net/file", "https://rutracker.net:443/forum/")
            .forEach { assertTrue(it, RuTrackerRequestPolicy.isTrusted(it)) }
        listOf("http://rutracker.net/forum/", "https://rutracker.net.evil.example/forum/", "https://evil.example/forum/", "https://rutracker.org/forum/",
            "https://rutracker.net:8443/forum/", "https://user@rutracker.net/forum/").forEach {
            assertFalse(it, RuTrackerRequestPolicy.isTrusted(it))
            assertFalse(it, RuTrackerPagePlanner.isTrustedForumUrl(it))
        }
    }

    @Test fun savedTopicUsesSelectedDomainAndRedirectCannotSendItsSessionToOldDomain() = runBlocking {
        val site = requireNotNull(RuTrackerSite.fromInput("rutracker.org"))
        val sentHosts = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sentHosts.add(chain.request().url.host)
            assertEquals("bb_session=test-only", chain.request().header("Cookie"))
            assertEquals(site.indexUrl, chain.request().header("Referer"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Redirect")
                .header("Location", RuTrackerSite.DEFAULT.downloadUrlPrefix + "1").body("".toResponseBody()).build()
        }.build()
        try {
            val client = RuTrackerTorrentClient(RuTrackerParser(site), object : RuTrackerTorrentClient.SessionProvider {
                override fun getCookies() = "bb_session=test-only"
                override fun getUserAgent() = "test"
            }, http)
            val item = TorrentItem(url = RuTrackerSite.DEFAULT.topicUrlPrefix + "1")
            assertTrue(runCatching { client.prepareTorrent(item) }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { client.getMagnet(item) }.exceptionOrNull() is IllegalStateException)
            assertEquals(listOf(site.host, site.host), sentHosts)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }
}
