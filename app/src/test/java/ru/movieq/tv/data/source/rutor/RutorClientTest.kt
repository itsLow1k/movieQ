package ru.movieq.tv.data.source.rutor

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentSource

class RutorClientTest {
    @Test fun retriesResetOnceOnSavedBuiltInMirror() = runBlocking {
        val hosts = mutableListOf<String>()
        val response = withRutorFallback("https://rutor.is", RutorSite.mirrors) {
            val host = it.searchUrl("ubuntu").host
            hosts.add(host)
            if (host == "rutor.is") throw java.net.SocketException("Connection reset")
            host
        }
        assertEquals(listOf("rutor.is", "rutor.info"), hosts)
        assertEquals("rutor.info", response.value)
        assertEquals("rutor.info", response.fallbackHost)
    }

    @Test fun retriesTemporaryFailuresAndUsesWorkingMirrorFirstNextTime() = runBlocking {
        for (error in listOf(java.net.SocketTimeoutException(), java.net.SocketException("Broken pipe"),
            ru.movieq.tv.data.network.ApiHttpException(403, "blocked"),
            ru.movieq.tv.data.network.ApiHttpException(503, "busy"))) {
            val health = ru.movieq.tv.data.network.ServerHealth()
            val calls = mutableListOf<String>()
            repeat(2) {
                withRutorFallback("https://rutor.info", RutorSite.mirrors, health) {
                    val host = it.searchUrl("hello").host
                    calls.add(host)
                    if (host == "rutor.info") throw error
                    "ok"
                }
            }
            assertEquals(listOf("rutor.info", "rutor.is", "rutor.is"), calls)
        }
    }

    @Test fun respectsDeletedMirrorsCustomOriginsAndOtherFailures() = runBlocking {
        suspend fun verifySingleAttempt(origin: String, saved: List<String>, failure: IOException) {
            var attempts = 0
            val result = runCatching {
                withRutorFallback(origin, saved, ru.movieq.tv.data.network.ServerHealth()) {
                    attempts++
                    throw failure
                }
            }
            val actual = requireNotNull(result.exceptionOrNull())
            assertEquals(failure.javaClass, actual.javaClass)
            assertEquals(failure.message, actual.message)
            assertEquals(1, attempts)
        }
        val reset = java.net.SocketException("Connection reset")
        verifySingleAttempt("https://rutor.is", listOf("https://rutor.is"), reset)
        verifySingleAttempt("https://custom.example", RutorSite.mirrors, reset)
        verifySingleAttempt("https://rutor.info", RutorSite.mirrors, ru.movieq.tv.data.network.ApiHttpException(400, "bad request"))
        verifySingleAttempt("https://rutor.info", RutorSite.mirrors, RutorUnknownPage())
    }

    @Test fun encodesCyrillicAndReservedCharactersInOneSegment() {
        val query = "Звёзды + & /?#%"
        val url = RutorClient("rutor.info").searchUrl(query)
        assertEquals(listOf("search", "0", "0", "000", "0", query), url.pathSegments)
        assertTrue(url.encodedPath.endsWith("%20%2B%20%26%20%2F%3F%23%25"))
        assertNull(url.query)
        assertNull(url.fragment)
    }

    @Test fun extractsReleaseMetadataAndPublicLinks() = runBlocking {
        val item = client { reply(it, fixture("results")) }.search("ubuntu", 1).items.single()
        assertEquals(TorrentSource.RUTOR, item.source)
        assertEquals("42", item.releaseId)
        assertEquals("Ubuntu [amd64] (2026)", item.title)
        assertEquals("https://rutor.info/torrent/42/ubuntu", item.url)
        assertEquals("https://d.rutor.info/download/42", item.downloadUrl)
        assertEquals("magnet:?xt=urn:btih:0123456789ABCDEF0123456789ABCDEF01234567", item.magnetUrl)
        assertEquals("4.39 GB", item.size)
        assertEquals("23-Июл-26", item.addedDate)
        assertEquals("12", item.seeds)
        assertEquals("3", item.peers)
    }

    @Test fun distinguishesEmptyResultsFromUnexpectedHtmlAndHttpFailure() = runBlocking {
        val empty = client { reply(it, fixture("empty")) }
        assertTrue(empty.search("ubuntu", 10).items.isEmpty())
        empty.checkAvailability()
        val unknown = client { reply(it, fixture("unknown")) }
        assertTrue(runCatching { unknown.checkAvailability() }.exceptionOrNull() is RutorUnknownPage)
        val failed = client { reply(it, fixture("empty"), 503) }
        assertTrue(runCatching { failed.search("ubuntu", 1) }.exceptionOrNull()?.message.orEmpty().contains("503"))
    }

    @Test fun followsOnlySameOriginPaginationForTheSameQuery() = runBlocking {
        listOf("https://rutor.is/search/1/0/000/0/ubuntu", "/search/1/0/000/0/other",
            "https://rutor.info:444/search/1/0/000/0/ubuntu", "http://rutor.info/search/1/0/000/0/ubuntu").forEach { link ->
            var requests = 0
            val result = client { request ->
                requests++
                reply(request, fixture("results").replace("/search/1/0/000/0/ubuntu", link))
            }.search("ubuntu", 10)
            assertEquals(1, requests)
            assertEquals(1, result.items.size)
        }
    }

    @Test fun reportsKnownRedirectWithoutSendingRequestToTheOtherMirror() = runBlocking {
        var requests = 0
        val client = client {
            requests++
            reply(it, "", 302).newBuilder()
                .header("Location", "https://rutor.is/search/0/0/000/0/ubuntu").build()
        }
        val failure = runCatching { client.search("ubuntu", 1) }.exceptionOrNull() as RutorMirrorRedirect
        assertEquals("https://rutor.is", failure.mirror)
        assertEquals(1, requests)
    }

    @Test fun boundsPaginationAndKeepsUniqueResultsOnLaterFailure() = runBlocking {
        val requests = mutableListOf<String>()
        val client = client {
            val page = it.url.pathSegments[1]
            requests += page
            when (page) {
                "0" -> reply(it, fixture("results"))
                "1" -> reply(it, fixture("results").replace("/42", "/43")
                    .replace("/search/1/0/000/0/ubuntu" + "\">2", "/search/2/0/000/0/ubuntu" + "\">3"))
                else -> reply(it, "", 502)
            }
        }
        val bounded = client.search("ubuntu", 1)
        assertEquals(listOf("0"), requests)
        assertFalse(bounded.partial)
        requests.clear()
        val partial = client.search("ubuntu", 10)
        assertEquals(listOf("0", "1", "2"), requests)
        assertEquals(listOf("42", "43"), partial.items.map { it.releaseId })
        assertTrue(partial.partial)
    }

    @Test fun stopsWhenTheMirrorRepeatsAResultPage() = runBlocking {
        var requests = 0
        val result = client {
            requests++
            val nextPage = requests
            reply(it, fixture("results").replace("1/0/000/0/ubuntu" + "\">2", "$nextPage/0/000/0/ubuntu" + "\">" + (nextPage + 1)))
        }.search("ubuntu", 10)
        assertEquals(2, requests)
        assertEquals("42", result.items.single().releaseId)
    }

    @Test fun cancellingSearchCancelsTheOutstandingCall() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.countDown() }
        }).addInterceptor {
            started.countDown()
            check(cancelled.await(5, TimeUnit.SECONDS))
            throw IOException("cancelled")
        }.build()
        assertNull(withTimeoutOrNull(1_000) { RutorClient("rutor.info", http).search("ubuntu", 10) })
        assertTrue(started.await(1, TimeUnit.SECONDS))
        assertTrue(cancelled.await(1, TimeUnit.SECONDS))
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/rutor/$name.html")).readText()

    private fun client(handler: (Request) -> Response): RutorClient =
        RutorClient("https://rutor.info", OkHttpClient.Builder().addInterceptor { handler(it.request()) }.build())

    private fun reply(request: Request, body: String, status: Int = 200): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .body(body.toResponseBody()).build()
}
