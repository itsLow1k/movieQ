package ru.movieq.tv.ui.settings

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaRenderedPage
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class SourceAvailabilityTest {
    private val unreachable = AvailabilityResult(false, "Недоступен")

    @Test fun jacRedFallsBackAfterAnAttemptTimeoutAndStopsAtFirstSuccess() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = checkJacRedAddresses(listOf(1, 2, 3), budgetMs = 2_000, attemptMs = 40) {
            calls += it
            if (it == 1) kotlinx.coroutines.awaitCancellation()
            AvailabilityResult(true, null)
        }
        assertEquals(2, result.address)
        assertEquals(listOf(1, 2), calls)
    }

    @Test fun jacRedOverallDeadlineStopsTheCurrentAttemptAndQueue() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = checkJacRedAddresses(listOf(1, 2, 3), budgetMs = 80, attemptMs = 1_000) {
            calls += it
            kotlinx.coroutines.awaitCancellation()
        }
        assertEquals(listOf(1), calls)
        assertEquals(false, result.status.available)
        assertEquals(null, result.address)
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun jacRedPropagatesCancellation() = runBlocking<Unit> {
        checkJacRedAddresses(listOf(1, 2)) { throw kotlinx.coroutines.CancellationException("Back") }
    }

    @Test fun loginFollowsTheLandingPageAndChecksSearchOnTheFinalMirror() = runBlocking {
        val requests = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += "${request.method} ${request.url.host}${request.url.encodedPath}"
            if (request.method == "GET") {
                assertEquals(null, request.body)
                assertEquals(null, request.header("Origin"))
                assertEquals(null, request.header("Referer"))
            }
            val redirect = when (request.url.encodedPath) {
                "/ajax/login/" -> "https://mirror.example/welcome/"
                "/welcome/" -> "https://final.example/catalog/"
                else -> null
            }
            val body = if (request.url.encodedPath == "/search/") {
                """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                    <a href="/films/12-film.html">Матрица</a></div></div>"""
            } else "<title>HDRezka</title>"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (redirect == null) 200 else 307).message("Fixture")
                .apply { if (redirect != null) header("Location", redirect) }
                .body(body.toResponseBody()).build()
        }.build()
        val landing = HdRezkaClient("https://rezka.ag/".toHttpUrl(), http).login("user", "password")

        assertEquals(
            AddressAvailability("https://final.example/", AvailabilityResult(true, null)),
            checkHdRezkaAfterLogin(landing) { HdRezkaClient(it, http) }
        )
        assertEquals(listOf(
            "POST rezka.ag/ajax/login/", "GET mirror.example/welcome/", "GET final.example/catalog/",
            "GET final.example/search/"
        ), requests)
    }

    @Test fun redirectBackToTheLoginFormDoesNotReportSearchAsAvailable() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(true, request.url.encodedPath in listOf("/login/", "/search/"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("<title>Вход на HDrezka</title><h1>Вход</h1><input type=password>".toResponseBody()).build()
        }.build()

        val result = checkHdRezkaAfterLogin("https://mirror.example/login/".toHttpUrl()) { HdRezkaClient(it, http) }

        assertEquals(AvailabilityResult(true, HdRezkaSite.LOGIN_REQUIRED), result.status)
    }

    @Test fun aSuccessfulLandingPageDoesNotMakeAFailingSearchAvailable() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val landing = request.url.encodedPath == "/catalog/"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (landing) 200 else 503)
                .message("Fixture").body("<title>HDRezka</title>".toResponseBody()).build()
        }.build()

        val result = checkHdRezkaAfterLogin("https://mirror.example/catalog/".toHttpUrl()) { HdRezkaClient(it, http) }

        assertEquals(false, result.status.available)
        assertEquals("Ошибка запроса · HTTP 503", result.status.problem)
        assertEquals(503, (result.status.error as ru.movieq.tv.data.source.hdrezka.HdRezkaHttpException).code)
    }

    @Test fun workingSearchTakesPrecedenceOverTheHomepageLoginForm() = runBlocking {
        val requests = mutableListOf<String>()
        val result = checkHdRezkaDomain("https://fixture.example/") { origin ->
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request.url.encodedPath
                val body = if (request.url.encodedPath == "/") {
                    "<title>Вход на HDrezka</title><h1>Вход</h1><input type=password>"
                } else {
                    """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                        <a href="/films/12-film.html">Матрица</a></div></div>"""
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody()).build()
            }.build()
            HdRezkaClient(origin, http)
        }
        assertEquals(AvailabilityResult(true, null), result.status)
        assertEquals(listOf("/", "/search/"), requests)
    }

    @Test fun aHomepageChallengeDoesNotHideWorkingSearch() = runBlocking {
        val result = checkHdRezkaDomain("https://fixture.example/",
            inspectBrowser = { error("Working search already confirms availability") }) { origin ->
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val home = request.url.encodedPath == "/"
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (home) 403 else 200)
                    .message("Response").body((if (home) "<title>Just a moment...</title><form id=challenge-form></form>" else
                        """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                        <a href="/films/12-film.html">Матрица</a></div></div>""").toResponseBody()).build()
            }.build()
            HdRezkaClient(origin, http)
        }
        assertEquals(AvailabilityResult(true, null), result.status)
    }

    @Test fun availabilityFollowsHomepageAndSearchRedirectsToAWorkingMirror() = runBlocking {
        val requests = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val route = request.url.host + request.url.encodedPath
            requests += route
            val location = when (route) {
                "rezka.ag/" -> "https://mirror.example/catalog/"
                "mirror.example/search/" -> "https://final.example/catalog/"
                else -> null
            }
            val body = if (route == "final.example/search/") {
                """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                    <a href="/films/12-film.html">Матрица</a></div></div>"""
            } else "<title>HDRezka</title>"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (location == null) 200 else 302).message("Fixture")
                .apply { if (location != null) header("Location", location) }
                .body(body.toResponseBody()).build()
        }.build()

        val result = checkHdRezkaDomain("https://rezka.ag/") { HdRezkaClient(it, http) }

        assertEquals(AddressAvailability("https://final.example/", AvailabilityResult(true, null)), result)
        assertEquals(listOf("rezka.ag/", "mirror.example/catalog/", "mirror.example/search/",
            "final.example/catalog/", "final.example/search/"), requests)
    }

    @Test fun browserLandingOnAMirrorTriggersARealSearchThere() = runBlocking {
        val mirror = "https://mirror.example/catalog/".toHttpUrl()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val blocked = request.url.host == "rezka.ag"
            val body = when {
                blocked -> "<title>Just a moment...</title><form id=challenge-form></form>"
                request.url.encodedPath == "/search/" ->
                    """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                        <a href="/films/12-film.html">Матрица</a></div></div>"""
                else -> "<title>HDRezka</title>"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (blocked) 403 else 200).message("Fixture").body(body.toResponseBody()).build()
        }.build()

        val result = checkHdRezkaDomain("https://rezka.ag/", inspectBrowser = {
            HdRezkaRenderedPage(mirror, null)
        }) { HdRezkaClient(it, http) }

        assertEquals(AddressAvailability("https://mirror.example/", AvailabilityResult(true, null)), result)
    }

    @Test fun hdRezkaDeadlineKeepsLoginAndCancelsPendingMirrors() = runBlocking {
        val calls = mutableListOf<String>()
        val login = AvailabilityResult(true, HdRezkaSite.LOGIN_REQUIRED)
        val result = findAvailableHdRezkaDomain("active", listOf("active", "slow", "unused"), budgetMs = 100) {
            calls += it
            if (it != "active") kotlinx.coroutines.awaitCancellation()
            AddressAvailability(it, login)
        }
        assertEquals(listOf("active", "slow"), calls)
        assertEquals(AddressAvailability("active", login), result)
    }

    @Test fun hdRezkaDeadlineWithoutResponseDoesNotSelectAnAddress() = runBlocking {
        val result = findAvailableHdRezkaDomain("slow", listOf("unused"), budgetMs = 50) {
            kotlinx.coroutines.awaitCancellation()
        }
        assertEquals(null, result.address)
        assertEquals(false, result.status.available)
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun hdRezkaPropagatesCancellation() = runBlocking<Unit> {
        findAvailableHdRezkaDomain("active", listOf("unused")) {
            throw kotlinx.coroutines.CancellationException("Back")
        }
    }

    @Test fun hdRezkaPrefersPublicSearchOverTheActiveDomainThatRequiresLogin() = runBlocking {
        val login = AvailabilityResult(true, HdRezkaSite.LOGIN_REQUIRED)
        val available = AvailabilityResult(true, null)
        val visited = mutableListOf<String>()
        val result = findAvailableHdRezkaDomain("login", listOf("login", "offline", "public", "unused")) { address ->
            visited += address
            AddressAvailability(address, when (address) {
                "login" -> login
                "public" -> available
                else -> unreachable
            })
        }
        assertEquals(listOf("login", "offline", "public"), visited)
        assertEquals(AddressAvailability("public", available), result)
    }

    @Test fun hdRezkaKeepsTheActiveLoginRequiredDomainWhenNoPublicMirrorWorks() = runBlocking {
        val login = AvailabilityResult(true, HdRezkaSite.LOGIN_REQUIRED)
        val result = findAvailableHdRezkaDomain("login", listOf("login", "offline")) {
            AddressAvailability(it, if (it == "login") login else unreachable)
        }
        assertEquals(AddressAvailability("login", login), result)
    }

    @Test fun hdRezkaKeepsTheLoginReasonWhenOnlyRestrictedDomainsAreReachable() = runBlocking {
        val login = AvailabilityResult(true, HdRezkaSite.LOGIN_REQUIRED)
        val result = findAvailableHdRezkaDomain("offline", listOf("offline", "login")) {
            AddressAvailability(it, if (it == "login") login else unreachable)
        }
        assertEquals(AddressAvailability("login", login), result)
    }

    @Test fun hdRezkaChecksActiveDomainFirstAndStopsAtFirstAvailableMirror() = runBlocking {
        val available = AvailabilityResult(true, null)
        val visited = mutableListOf<String>()
        val result = findAvailableHdRezkaDomain("active", listOf("first", "active", "second", "unused")) { address ->
            visited += address
            if (address == "second") AddressAvailability("resolved", available)
            else AddressAvailability(address, unreachable)
        }
        assertEquals(listOf("active", "first", "second"), visited)
        assertEquals(AddressAvailability("resolved", available), result)
    }

    @Test fun verificationStaysOnTheSelectedHostAndNetworkErrorsAllowFallback() = runBlocking {
        val challenge = AvailabilityResult(false, RuTrackerAvailabilityPolicy.CLOUDFLARE)
        val hosts = listOf("current", "mirror")
        val visited = mutableListOf<String>()
        val result = checkRuTrackerAddresses(hosts) { visited += it; challenge }
        assertEquals(listOf("current"), visited)
        assertEquals(AddressAvailability("current", challenge), result)
        val online = AvailabilityResult(true, null)
        assertEquals(AddressAvailability("mirror", online), checkRuTrackerAddresses(hosts) {
            if (it == "current") unreachable else online
        })
    }

    @Test fun acceptsAReachableDomainThatRequiresLoginAndSkipsTheRest() = runBlocking {
        val login = AvailabilityResult(true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED)
        val visited = mutableListOf<String>()
        val result = firstAvailableAddress(listOf("current", "mirror", "unused"), unreachable) { address ->
            visited += address
            if (address == "mirror") login else unreachable
        }
        assertEquals(listOf("current", "mirror"), visited)
        assertEquals(AddressAvailability("mirror", login), result)
    }

    @Test fun exhaustsTheListAndPreservesTheCurrentAddressFailure() = runBlocking {
        val challenge = AvailabilityResult(false, RuTrackerAvailabilityPolicy.CLOUDFLARE)
        val visited = mutableListOf<String>()
        val result = firstAvailableAddress(listOf("current", "mirror"), unreachable) { address ->
            visited += address
            if (address == "current") challenge else unreachable
        }
        assertEquals(listOf("current", "mirror"), visited)
        assertEquals(AddressAvailability<String>(null, challenge), result)
    }
}
