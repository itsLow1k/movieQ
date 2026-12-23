package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.poster.PosterQuery

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException

class CinemetaSourceTest {
    private val query = PosterQuery(listOf("Дюна", "Dune"), 2021, false)
    private val json = """{"metas":[{"id":"tt1160419","name":"Dune","type":"movie","releaseInfo":"2021","poster":"https://images.metahub.space/poster/small/tt1160419/img"},{"id":"tt0087182","name":"Dune","type":"movie","releaseInfo":"1984","poster":"https://images.metahub.space/poster/small/tt0087182/img"}]}"""

    @Test fun searchesWithoutCredentialsAndUsesMatchingYearAndSmallPoster() = runBlocking {
        val calls = mutableListOf<Request>()
        val api = client { request ->
            calls += request
            assertNull(request.header("Cookie")); assertNull(request.header("Authorization")); assertNull(request.header("X-API-KEY"))
            if (request.url.host == "v3-cinemeta.strem.io") {
                assertEquals("/catalog/movie/top/search=Dune.json", request.url.encodedPath)
                response(request, json)
            } else {
                assertEquals("/poster/small/tt1160419/img", request.url.encodedPath)
                response(request, "poster")
            }
        }
        assertEquals("poster", api.fetch(query, PosterSettings(tmdbToken = "not-forwarded", kinopoiskKey = "not-forwarded"))!!.toString(Charsets.UTF_8))
        assertEquals(2, calls.size)
    }

    @Test fun yearAloneNeverIdentifiesARussianTitle() = runBlocking {
        val russian = query.copy(titles = listOf("Дюна"))
        val unrelated = client { request ->
            assertEquals("v3-cinemeta.strem.io", request.url.host)
            response(request, json.replace("Dune", "Unrelated"))
        }
        assertNull(unrelated.fetch(russian, PosterSettings()))
        val translated = client { request ->
            response(request, if (request.url.host == "v3-cinemeta.strem.io") json.replace("Dune", "Дюна") else "poster")
        }
        assertNotNull(translated.fetch(russian, PosterSettings()))
    }

    @Test fun triesSeriesCatalogAndRecognizesSeriesYearRanges() = runBlocking {
        val types = mutableListOf<String>()
        val series = """{"metas":[{"id":"tt1190634","name":"The Boys","type":"series","releaseInfo":"2019–","poster":"https://images.metahub.space/poster/small/tt1190634/img"}]}"""
        val api = client { request ->
            if (request.url.host == "v3-cinemeta.strem.io") {
                types += request.url.pathSegments[1]
                response(request, if (types.last() == "movie") """{"metas":[]}""" else series)
            } else response(request, "series-poster")
        }
        assertNotNull(api.fetch(PosterQuery(listOf("The Boys"), 2019, false), PosterSettings()))
        assertEquals(listOf("movie", "series"), types)
        val parsed = CinemetaSource.parse(JSONObject(series), "series").single()
        assertTrue(parsed.series); assertEquals(2019, parsed.year)
        assertTrue(CinemetaSource.parse(JSONObject(series), "movie").isEmpty())
    }

    @Test fun encodesSearchAsOnePathSegmentAndRejectsForeignImagesAndNonImdbItems() {
        val url = CinemetaSource.request("Дюна / ?search=evil & #", "movie").url
        assertEquals(4, url.pathSegments.size)
        assertEquals("search=Дюна / ?search=evil & #.json", url.pathSegments.last())
        assertNull(url.query); assertNull(url.fragment)
        for (url in listOf("https://evil.test/p.jpg", "http://images.metahub.space/p.jpg", "https://images.metahub.space.evil.test/p.jpg", "https://secret@images.metahub.space/p.jpg")) {
            val rows = json.replace("https://images.metahub.space/poster/small/tt1160419/img", url)
                .replace("https://images.metahub.space/poster/small/tt0087182/img", url)
            assertTrue(CinemetaSource.parse(JSONObject(rows), "movie").isEmpty())
        }
        assertTrue(CinemetaSource.parse(JSONObject(json.replace("tt1160419", "custom:1").replace("tt0087182", "custom:2")), "movie").isEmpty())
    }

    @Test fun boundedKeylessRedirectsStayOnAllowedHttpsHosts() = runBlocking {
        val api = client { request ->
            assertNull(request.header("Authorization")); assertNull(request.header("Cookie")); assertNull(request.header("X-API-KEY"))
            when (request.url.host) {
                "v3-cinemeta.strem.io" -> response(request, "", 307).newBuilder().header("Location", "https://cinemeta-catalogs.strem.io/catalog/movie/top/search=Dune.json").build()
                "cinemeta-catalogs.strem.io" -> response(request, json)
                "images.metahub.space" -> response(request, "", 302).newBuilder().header("Location", "https://image.tmdb.org/t/p/w185/poster.jpg").build()
                else -> response(request, "image")
            }
        }
        assertNotNull(api.fetch(query, PosterSettings()))
        for (target in listOf("http://cinemeta-catalogs.strem.io/file", "https://evil.test/file", "https://secret@cinemeta-catalogs.strem.io/file")) {
            try {
                client { response(it, "", 302).newBuilder().header("Location", target).build() }.fetch(query, PosterSettings())
                fail("Unsafe redirect accepted")
            } catch (_: IOException) { }
        }
        var count = 0
        try {
            client { count++; response(it, "", 302).newBuilder().header("Location", it.url.toString()).build() }.fetch(query, PosterSettings())
            fail("Redirect loop accepted")
        } catch (_: IOException) { assertEquals(3, count) }
    }

    @Test fun disabledOrUnconfiguredProviderMakesNoHttpCalls() = runBlocking {
        val api = client { throw AssertionError("Unexpected HTTP request") }
        assertNull(api.fetch(query, PosterSettings(enabled = false)))
        assertNull(api.fetch(query, PosterSettings(PosterProvider.TMDB)))
        assertNull(api.fetch(query, PosterSettings(PosterProvider.OFF)))
    }

    @Test fun missingArtworkIsANoMatchRatherThanAServiceError() = runBlocking {
        for (code in listOf(404, 410)) {
            val api = client { request -> response(request, if (request.url.host == "v3-cinemeta.strem.io") json else "", if (request.url.host == "v3-cinemeta.strem.io") 200 else code) }
            assertNull(api.fetch(query, PosterSettings()))
        }
    }

    @Test fun liveKeylessMovieAndSeriesPosters() = runBlocking {
        assumeTrue("Opt-in live network check", System.getenv("RUTORRENT_LIVE_POSTERS") == "1")
        // Keep desktop smoke cases independent; the Android live test uses the production pool.
        val api = PosterApiClient(OkHttpClient.Builder().connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS)).addNetworkInterceptor { chain ->
            println("Live poster request: ${chain.request().url.host}${chain.request().url.encodedPath}")
            chain.proceed(chain.request()).also { println("Live poster response: ${it.code} ${it.protocol}") }
        }.build())
        for (query in listOf(PosterQuery(listOf("Дюна", "Dune"), 2021, false), PosterQuery(listOf("Матрица", "The Matrix"), 1999, false), PosterQuery(listOf("The Boys"), 2019, true))) {
            val bytes = api.fetch(query, PosterSettings())
            assertTrue("Missing ${query.titles}", bytes != null && bytes.size > 1000)
        }
    }

    private fun client(block: (Request) -> Response) = PosterApiClient(OkHttpClient.Builder().addInterceptor { block(it.request()) }.build())
    private fun response(request: Request, body: String, code: Int = 200) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("test").body(body.toResponseBody()).build()
}
