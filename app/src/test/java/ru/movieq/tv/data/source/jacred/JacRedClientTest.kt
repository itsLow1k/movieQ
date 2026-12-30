package ru.movieq.tv.data.source.jacred


import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient
import ru.movieq.tv.data.source.rutracker.RuTrackerParser

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.settings.RuTrackerInteraction
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.domain.torrserver.TorrServerUseCase
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.ui.state.AuthUiState

class JacRedClientTest {
    @Test fun compatibilityUserAgentIsLimitedToAffectedHosts() = runBlocking {
        for (host in listOf("jac.red", "jacred.su", "jac.red.example")) {
            val http = OkHttpClient.Builder().addInterceptor {
                val request = it.request()
                val expected = if (host == "jac.red.example") null else "Mozilla/5.0 (Linux; Android TV) movieQ"
                assertEquals(expected, request.header("User-Agent"))
                response(request, """{"Results":[]}""")
            }.build()
            assertTrue(JacRedClient("https://$host", httpClient = http).checkAvailability())
        }
    }

    @Test fun trackerDiscoveryUsesItsOwnServersKeyAndNormalizesNames() = runBlocking {
        val catalog = client {
            assertEquals("/prefix/api/v1.0/trackers", it.url.encodedPath)
            assertEquals("secret", it.header("X-Api-Key"))
            assertNull(it.header("Cookie")); assertNull(it.url.queryParameter("apikey"))
            response(it, "[\"rutracker\",\"kinozal\",\"RuTracker\"]")
        }.getTrackers()
        assertEquals(listOf("kinozal", "rutracker"), catalog.names)
        assertTrue(catalog.detailed)
        assertTrue(client { response(it, "[]") }.getTrackers().names.isEmpty())
    }

    @Test fun discoveryFallsBackToIndexersButDoesNotInventTrackersFromAggregate() = runBlocking {
        val calls = mutableListOf<String>()
        val catalog = client {
            calls += it.url.encodedPath
            if (it.url.encodedPath.endsWith("/trackers")) response(it, "", 403)
            else response(it, """[{"id":"all"},{"id":"rutracker","configured":true},{"id":"disabled","configured":false}]""")
        }.getTrackers()
        assertEquals(listOf("rutracker"), catalog.names)
        assertEquals(2, calls.size)
        val aggregate = client {
            if (it.url.encodedPath.endsWith("/trackers")) response(it, "", 404)
            else response(it, """[{"id":"all","name":"all trackers"}]""")
        }.getTrackers()
        assertFalse(aggregate.detailed)
        assertTrue(aggregate.names.isEmpty())
    }

    @Test fun discoveryRejectsBadDataAndDoesNotBypassAuthentication() = runBlocking {
        var count = 0
        fails("HTTP 401") { client { count++; response(it, "", 401) }.getTrackers() }
        assertEquals(1, count)
        fails("название") { client { response(it, "[\"rutracker\",7]") }.getTrackers() }
        fails("название") { client { response(it, "[\"\"]") }.getTrackers() }
        fails("название") { client { response(it, "[\"bad\\nname\"]") }.getTrackers() }
        fails("JSON") { client { response(it, "<html>login</html>") }.getTrackers() }
    }

    @Test fun cancellingDiscoveryInterruptsTheRequest() = runBlocking {
        val cancelled = CountDownLatch(1)
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.countDown() }
        }).addInterceptor { assertTrue(cancelled.await(3, TimeUnit.SECONDS)); throw IOException("cancelled") }.build()
        assertNull(withTimeoutOrNull(100) { JacRedClient("https://example.test", httpClient = http).getTrackers() })
        assertTrue(cancelled.await(1, TimeUnit.SECONDS))
    }
    @Test fun metadataAndMagnetTrackersSurviveWhileDedupUsesOnlyInfohash() = runBlocking {
        val full = "$magnet&tr=udp%3A%2F%2Ftracker.example%3A80&dn=Sintel"
        val row = org.json.JSONObject(record).put("MagnetUri", full).put("info", org.json.JSONObject()
            .put("quality", 1080).put("relased", 2010).put("videotype", "HDR"))
        val otherTracker = org.json.JSONObject(record).put("MagnetUri", "$magnet&tr=https%3A%2F%2Fother.example")
        val item = client { response(it, "{\"Results\":[$row,$otherTracker]}") }.search("Sintel").single()
        assertEquals(full, item.magnetUrl)
        assertEquals(full, RuTrackerTorrentClient.normalizeMagnet(full))
        assertEquals(2010, item.releaseYear); assertEquals("hdr", item.videoFormat); assertEquals(1080, item.indexedQuality)
        assertEquals(TorrentHistoryStore.itemKey(item), TorrentHistoryStore.itemKey(item.copy(magnetUrl = magnet)))
        assertEquals(full, TorrServerUseCase(RuTrackerTorrentClient(RuTrackerParser(), object : RuTrackerTorrentClient.SessionProvider {
            override fun getCookies() = error("Must not contact HTML")
            override fun getUserAgent() = error("Must not contact HTML")
        })).prepareMagnet(item))
    }

    @Test fun mixedResponseKeepsPlayableRowsAndReportsSkippedMagnets() = runBlocking {
        val empty = record.replace(magnet, "")
        val unsupported = record.replace(magnet, "magnet:?xt=urn:btmh:1220" + "0".repeat(64))
        val result = client { response(it, """{"Results":[$empty,$record,$unsupported,$record]}""") }
            .searchWithDiagnostics("Дюна")
        assertEquals(magnet, result.items.single().magnetUrl)
        assertEquals(2, result.skippedMagnets)
        fails("magnet") { client { response(it, """{"Results":[$empty,$unsupported]}""") }.search("Дюна") }
    }

    @Test fun sameBtihInTwoEncodingsKeepsOneResultAndTheOriginalTracker() = runBlocking {
        val hex = "magnet:?xt=urn:btih:" + "A".repeat(40)
        val encoded = "magnet:?xt=urn:btih:" + "vk".repeat(16) + "&tr=udp%3A%2F%2Ftracker.example"
        val first = record.replace(magnet, encoded)
        val other = record.replace(magnet, hex)
        val item = client { response(it, """{"Results":[$first,$other]}""") }.search("Дюна").single()
        assertEquals(RuTrackerTorrentClient.normalizeMagnet(encoded), item.magnetUrl)
        assertEquals(TorrentHistoryStore.itemKey(item.copy(magnetUrl = hex)), TorrentHistoryStore.itemKey(item))
        assertEquals("magnet:?xt=urn:btih:" + "0".repeat(40),
            RuTrackerTorrentClient.magnetIdentity("magnet:?xt=urn:btih:" + "A".repeat(32)))
    }

    @Test fun falselyLabeledSoftwareDoesNotBecomeAMovie() = runBlocking {
        val bad = org.json.JSONObject(record).put("Title", "Jetbrains IntelliJ IDEA Ultimate 2023.1 [En]")
        val repack = org.json.JSONObject(record).put("Title", "JetBrains 2026.1.4 Repack IDE`a")
        assertTrue(client { response(it, "{\"Results\":[$bad,$repack]}") }.search("Sintel").isEmpty())
    }
    private val hash = "B".repeat(40)
    private val magnet get() = "magnet:?xt=urn:btih:$hash"
    private val record get() = """{"Title":"Дюна 1080p","Details":"https://kinozal.example/topic?t=123","Tracker":"kinozal","Category":[2000],"CategoryDesc":"Movies","Size":1073741824,"Seeders":12,"Peers":3,"PublishDate":"2026-11-30T12:30:00Z","MagnetUri":"$magnet"}"""
    private fun response(request: Request, body: String, code: Int = 200) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("test").body(body.toResponseBody()).build()
    private fun client(reply: (Request) -> Response) = JacRedClient("https://jacred.example/prefix", "secret",
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build())
    private suspend fun fails(message: String, block: suspend () -> Unit) {
        try { block(); fail("Expected $message") }
        catch (error: Exception) { assertTrue(error.message.orEmpty(), error.message.orEmpty().contains(message)) }
    }

    @Test fun searchUsesJackettApiWithIsolatedKeyAndAllTrackers() = runBlocking {
        var calls = 0
        val items = client {
            calls++
            assertEquals("/prefix/api/v2.0/indexers/all/results", it.url.encodedPath)
            assertEquals("Дюна & +", it.url.queryParameter("query"))
            assertEquals("secret", it.header("X-Api-Key"))
            assertNull(it.header("Cookie")); assertNull(it.header("Authorization"))
            assertNull(it.url.queryParameter("apikey")); assertNull(it.url.queryParameter("page"))
            response(it, "{\"Results\":[$record,$record]}")
        }.search("Дюна & +")
        assertEquals(1, calls); assertEquals(1, items.size)
        val item = items.single()
        assertEquals(TorrentSource.JACRED, item.source)
        assertEquals("kinozal", item.tracker)
        assertEquals(magnet, item.magnetUrl)
        assertEquals("1.0 GB", item.size)
        assertEquals("30.11.2026", item.addedDate)
        assertEquals("12", item.seeds)
        assertEquals("", item.downloadUrl)
    }

    @Test fun availabilityChecksAuthenticatedSearchAndNeverClaimsLiveTrackerHealth() = runBlocking {
        assertTrue(client {
            assertEquals("", it.url.queryParameter("query"))
            assertEquals("secret", it.header("X-Api-Key"))
            response(it, "{\"Results\":[]}")
        }.checkAvailability())
        fails("API-ключ") { client { response(it, "", 401) }.checkAvailability() }
        fails("Results") { client { response(it, "{\"status\":\"OK\"}") }.checkAvailability() }
        assertTrue(JacRedClient("http://localhost:9117", httpClient = OkHttpClient.Builder().addInterceptor {
            assertNull(it.request().header("X-Api-Key"))
            response(it.request(), "{\"Results\":[]}")
        }.build()).checkAvailability())
    }

    @Test fun schemaErrorsRedirectsAndMissingMagnetsAreNotEmptySuccess() = runBlocking {
        assertTrue(client { response(it, "{\"Results\":[]}") }.search("none").isEmpty())
        fails("Results") { client { response(it, "{\"Results\":null}") }.search("x") }
        fails("ошибке") { client { response(it, "{\"Results\":[],\"Errors\":[\"failed\"]}") }.search("x") }
        fails("ошибке") { client { response(it, "{\"Results\":[],\"Errors\":\"failed\"}") }.search("x") }
        fails("HTTP 302") { client { response(it, "", 302).newBuilder().header("Location", "https://foreign.example").build() }.search("x") }
        fails("JSON") { client { response(it, "<html>login</html>") }.search("x") }
        fails("magnet") { client { response(it, "{\"Results\":[${record.replace(magnet, "")}]}") }.search("x") }
        fails("большой") { client { response(it, " ".repeat(8 * 1024 * 1024 + 1)) }.search("x") }
        fails("адрес") { JacRedClient("").search("x") }
        assertFalse(RuTrackerInteraction.isValidApiKey("key\nInjected: value"))
        assertEquals(SourceSearchMode.JACRED, RuTrackerInteraction.readMode("JACRED"))
    }

    @Test fun knownNonVideoCategoriesAreExcludedAndAlternateDetailsFieldWorks() = runBlocking {
        val audio = record.replace("[2000]", "[3000]").replace("Movies", "Audio")
        assertTrue(client { response(it, "{\"Results\":[$audio]}") }.search("x").isEmpty())
        val alternate = record.replace("\"Details\"", "\"InfoUrl\"")
        assertTrue(client { response(it, "{\"Results\":[$alternate]}") }.search("x").single().url.contains("kinozal"))
        val withInfo = org.json.JSONObject(record).put("CategoryDesc", org.json.JSONObject.NULL)
            .put("info", org.json.JSONObject().put("sizeName", org.json.JSONObject.NULL)
                .put("voices", org.json.JSONArray(listOf("LostFilm", "Дубляж"))))
        val item = client { response(it, "{\"Results\":[$withInfo]}") }.search("x").single()
        assertEquals("LostFilm / Дубляж", item.voiceOver)
        assertEquals("1.0 GB", item.size)
        assertEquals("", item.forumName)
        fails("категории") { client { response(it, "{\"Results\":[${record.replace("[2000]", "[\"bad\"]")}]}") }.search("x") }
    }

    @Test fun foreignItemsOpenOfflineAndCannotFetchRuTrackerTorrent() = runBlocking {
        val item = client { response(it, "{\"Results\":[$record]}") }.search("x").single()
        val html = RuTrackerTorrentClient(RuTrackerParser(), object : RuTrackerTorrentClient.SessionProvider {
            override fun getCookies(): String = error("Must not contact RuTracker")
            override fun getUserAgent(): String = error("Must not contact RuTracker")
        })
        val useCase = TorrServerUseCase(html)
        assertTrue(useCase.canOpen(item))
        assertFalse(useCase.supportsTorrentFile(item))
        assertEquals(magnet, useCase.prepareMagnet(item))
        fails("magnet") { useCase.prepareTorrentPayload(item) }
        fails("нет сохранённого magnet") { useCase.prepareMagnet(item.copy(magnetUrl = "")) }
        assertNotEquals(TorrentHistoryStore.itemKey(item), TorrentHistoryStore.itemKey(TorrentItem(url = "https://rutracker.org/forum/viewtopic.php?t=123")))
        assertNotEquals(TorrentHistoryStore.itemKey(item), TorrentHistoryStore.itemKey(item.copy(magnetUrl = "magnet:?xt=urn:btih:" + "C".repeat(40))))
    }

    @Test fun cancellationInterruptsJacRedRequest() = runBlocking {
        val cancelled = CountDownLatch(1)
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.countDown() }
        }).addInterceptor { assertTrue(cancelled.await(3, TimeUnit.SECONDS)); throw IOException("cancelled") }.build()
        assertNull(withTimeoutOrNull(100) { JacRedClient("https://example.test", httpClient = http).search("x") })
        assertTrue(cancelled.await(1, TimeUnit.SECONDS))
    }

    @Test fun jacRedStateDoesNotUseCachedRuTrackerLogin() {
        val state = AuthUiState(source = SourceSearchMode.JACRED, authenticated = true, ruTrackerSiteAvailable = true)
        assertFalse(state.ruTrackerLoggedIn); assertTrue(state.ruTrackerReady)
        assertEquals("JacRed: API поиска доступен", state.ruTrackerSiteStatus)
        assertFalse(state.copy(ruTrackerSiteAvailable = false).ruTrackerSearchAvailable)
    }

    @Test fun choosingAnotherServerDoesNotSendThePreviousServersKey() {
        val settings = RuTrackerInteraction(mode = SourceSearchMode.JACRED,
            jacRedUrl = "https://private.example", jacRedApiKey = "private-secret")
        val public = settings.withJacRedServer("jac.black?utm_source=chatgpt.com")
        assertEquals("https://jac.black", public.jacRedUrl)
        assertEquals("", public.jacRedApiKey)
        assertEquals(settings.mode, public.mode)
        assertEquals("private-secret", settings.withJacRedServer("https://private.example/").jacRedApiKey)
    }
}
