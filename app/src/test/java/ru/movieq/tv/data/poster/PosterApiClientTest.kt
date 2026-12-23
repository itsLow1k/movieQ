package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.poster.PosterQuery

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PosterApiClientTest {
    @Test fun kinopoiskMetadataAndImageAreReusedAcrossAliasesAndRestarts() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("kp-api-cache").toFile()
        try {
            var apiCalls = 0
            var imageCalls = 0
            var encodes = 0
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host == "kinopoiskapiunofficial.tech") {
                    apiCalls++
                    response(request, kp.replace("\"nameRu\":\"Матрица\"", "\"nameRu\":\"Матрица\",\"nameOriginal\":\"The Matrix\""))
                } else { imageCalls++; assertNull(request.header("X-API-KEY")); response(request, "original-image") }
            }.build()
            fun client() = PosterApiClient(http, KinopoiskCatalog(PosterCache(java.io.File(directory, "metadata")),
                KinopoiskBudget(java.io.File(directory, "quota"))), PosterCache(java.io.File(directory, "images")),
                { encodes++; "compact".toByteArray() })
            val settings = PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "fixture")
            assertEquals("compact", client().fetch(query, settings)!!.toString(Charsets.UTF_8))
            assertEquals("compact", client().fetch(query.copy(titles = listOf("The Matrix")), settings)!!.toString(Charsets.UTF_8))
            assertEquals(1, apiCalls); assertEquals(1, imageCalls); assertEquals(1, encodes)
        } finally { directory.deleteRecursively() }
    }

    @Test fun kinopoiskDoesNotSpendExtraCallsOnAlternateTitlesWhenNoMatchExists() = runBlocking {
        var calls = 0
        val api = client { calls++; response(it, "{\"items\":[]}") }
        assertNull(api.fetch(query.copy(titles = listOf("Матрица", "The Matrix", "Matrix")),
            PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "fixture")))
        assertEquals(1, calls)
    }

    private val query = PosterQuery(listOf("Матрица"), 1999, false)
    private val tmdb = """{"results":[{"id":1,"media_type":"movie","title":"Матрица","original_title":"The Matrix","release_date":"1999-03-30","poster_path":"/matrix.jpg"}]}"""
    private val kp = """{"films":[{"filmId":1,"type":"FILM","nameRu":"Матрица","year":"1999","posterUrlPreview":"https://st.kp.yandex.net/images/film_iphone/1.jpg"}]}"""

    @Test fun tmdbUsesBearerOnlyOnApiAndSkipsPeople() = runBlocking {
        val calls = mutableListOf<Request>()
        val api = client { request ->
            calls += request
            assertNull(request.header("Cookie"))
            assertNull(request.url.queryParameter("api_key"))
            if (request.url.host == "api.themoviedb.org") {
                assertEquals("Матрица", request.url.queryParameter("query"))
                assertEquals("Bearer personal", request.header("Authorization"))
                response(request, tmdb)
            } else {
                assertEquals("image.tmdb.org", request.url.host)
                assertNull(request.header("Authorization")); assertNull(request.header("X-API-KEY"))
                response(request, "image-bytes")
            }
        }
        assertEquals("image-bytes", api.fetch(query, PosterSettings(PosterProvider.TMDB, tmdbToken = "personal"))!!.toString(Charsets.UTF_8))
        assertEquals(2, calls.size)
        assertTrue(api.parse(JSONObject("""{"results":[{"id":2,"media_type":"person","name":"Матрица","poster_path":"/p.jpg"}]}"""), PosterProvider.TMDB).isEmpty())
    }

    @Test fun tvmazeDownloadsSeriesArtworkWithoutCredentialsAndSkipsFilms() = runBlocking {
        val calls = mutableListOf<Request>()
        val api = client { request ->
            calls += request
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("X-API-KEY"))
            if (request.url.host == "api.tvmaze.com") {
                assertEquals("/search/shows", request.url.encodedPath)
                assertEquals("The Office", request.url.queryParameter("q"))
                response(request, tvmazeShows)
            } else {
                assertEquals("https://static.tvmaze.com/poster.jpg", request.url.toString())
                response(request, "series-poster")
            }
        }
        val series = PosterQuery(listOf("Офис", "The Office"), 2009, true)
        assertNull(api.fetchTvmaze(series.copy(series = false)))
        assertEquals(0, calls.size)
        assertEquals("series-poster", api.fetchTvmaze(series)?.toString(Charsets.UTF_8))
        assertEquals(2, calls.size)
    }

    @Test fun tvmazeRejectsAmbiguousTitlesOutOfRangeYearsAndForeignImages() {
        val query = PosterQuery(listOf("The Office"), null, true)
        assertNull(TvmazeSource.match(JSONArray(tvmazeShows), query))
        assertNull(TvmazeSource.match(JSONArray(tvmazeShows), query.copy(year = 2024)))
        assertNull(TvmazeSource.match(JSONArray(tvmazeShows), query.copy(titles = listOf("The Office Australia"), year = 2024)))
        assertNull(TvmazeSource.match(JSONArray(tvmazeShows.replace("static.tvmaze.com", "foreign.example")), query.copy(year = 2005)))
        assertNull(TvmazeSource.match(JSONArray(tvmazeShows.replaceFirst(
            """{"medium":"https://static.tvmaze.com/poster.jpg"}""", "null"
        )), query.copy(year = 2005)))
    }

    private val tvmazeShows = """
        [
          {"show":{"id":1,"name":"The Office","status":"Ended","premiered":"2005-03-24",
            "ended":"2013-05-16","image":{"medium":"https://static.tvmaze.com/poster.jpg"}}},
          {"show":{"id":2,"name":"The Office","status":"Ended","premiered":"2001-07-09",
            "ended":"2003-12-27","image":{"medium":"https://static.tvmaze.com/other.jpg"}}}
        ]
    """.trimIndent()

    @Test fun kinopoiskUsesItsOwnHeaderAndAllowsMoviesAndSeries() = runBlocking {
        val api = client { request ->
            assertNull(request.header("Authorization")); assertNull(request.header("Cookie"))
            if (request.url.host == "kinopoiskapiunofficial.tech") {
                assertEquals("/api/v2.1/films/search-by-keyword", request.url.encodedPath)
                assertEquals("kp-personal", request.header("X-API-KEY"))
                response(request, kp)
            } else {
                assertNull(request.header("X-API-KEY"))
                response(request, "image")
            }
        }
        assertNotNull(api.fetch(query, PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "kp-personal")))
        val series = kp.replace("FILM", "TV_SERIES")
        assertTrue(api.parse(JSONObject(series), PosterProvider.KINOPOISK).single().series)
    }

    @Test fun descriptionSurvivesMissingArtwork() {
        val response = JSONObject("""{"results":[{"media_type":"movie","title":"Дюна","id":9,"overview":"Описание"}]}""")
        val match = PosterApiClient().parse(response, PosterProvider.TMDB).single()
        assertEquals("Описание", match.description)
        assertTrue(match.url.isEmpty())
    }

    @Test fun untrustedImageHostsAndUnsafePathsAreIgnored() {
        val api = PosterApiClient()
        for (url in listOf("http://st.kp.yandex.net/a.jpg", "https://evil.test/a.jpg", "https://st.kp.yandex.net.evil.test/a.jpg", "https://secret@st.kp.yandex.net/a.jpg")) {
            val json = kp.replace("https://st.kp.yandex.net/images/film_iphone/1.jpg", url)
            assertTrue(api.parse(JSONObject(json), PosterProvider.KINOPOISK).isEmpty())
        }
        assertTrue(api.parse(JSONObject(tmdb.replace("/matrix.jpg", "//evil.test/file.jpg")), PosterProvider.TMDB).isEmpty())
    }

    @Test fun kinopoiskArtworkRedirectsToItsCdnWithoutForwardingCredentials() = runBlocking {
        val calls = mutableListOf<Request>()
        val api = client { request ->
            calls += request
            when {
                request.url.encodedPath.startsWith("/api/") -> response(request, kp.replace("https://st.kp.yandex.net/images/film_iphone/1.jpg", "https://kinopoiskapiunofficial.tech/images/posters/kp_small/1.jpg"))
                request.url.host == "kinopoiskapiunofficial.tech" -> {
                    assertNull(request.header("X-API-KEY"))
                    response(request, "", 301).newBuilder().header("Location", "https://st.kp.yandex.net/images/film_iphone/1.jpg").build()
                }
                else -> {
                    assertNull(request.header("X-API-KEY")); assertNull(request.header("Authorization")); assertNull(request.header("Cookie"))
                    response(request, "cdn-image")
                }
            }
        }
        assertEquals("cdn-image", api.fetch(query, PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "fixture"))!!.toString(Charsets.UTF_8))
        assertEquals(3, calls.size)
    }

    @Test fun artworkCannotRedirectToForeignHostsOrBackToHttp() = runBlocking {
        for (redirect in listOf("https://foreign.example/poster.jpg", "http://st.kp.yandex.net/1.jpg", "https://st.kp.yandex.net:8443/1.jpg")) {
            var requests = 0
            val api = client { request ->
                requests++
                if (request.url.encodedPath.startsWith("/api/")) response(request, kp)
                else response(request, "", 302).newBuilder().header("Location", redirect).build()
            }
            try { api.fetch(query, PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "fixture")); fail("Unsafe redirect followed") }
            catch (_: IOException) { }
            assertEquals(2, requests)
        }
        assertTrue(PosterApiClient().parse(JSONObject(kp.replace("https://st.kp.yandex.net/images/film_iphone/1.jpg",
            "https://kinopoiskapiunofficial.tech/images/posters/kp/no-poster.png")), PosterProvider.KINOPOISK).isEmpty())
    }

    @Test fun cancellationInterruptsHttpAndDoesNotTurnIntoNoMatch() = runBlocking {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.countDown() }
        }).addInterceptor {
            entered.countDown()
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
            throw IOException("cancelled")
        }.build()
        assertNull(withTimeoutOrNull(200) { PosterApiClient(http).fetch(query, PosterSettings(PosterProvider.TMDB, tmdbToken = "personal")) })
        assertTrue(entered.await(1, TimeUnit.SECONDS)); assertTrue(cancelled.await(1, TimeUnit.SECONDS))
    }

    @Test fun quotaAndAuthenticationErrorsKeepTheirStatusWithoutSecrets() = runBlocking {
        for (code in listOf(401, 402, 403, 429)) {
            try {
                client { response(it, "", code).newBuilder().header("Retry-After", "120").build() }
                    .fetch(query, PosterSettings(PosterProvider.TMDB, tmdbToken = "personal"))
                fail("Expected HTTP error")
            } catch (error: PosterHttpException) {
                assertEquals(code, error.code); assertEquals(120L, error.retrySeconds)
                assertFalse(error.message!!.contains("personal"))
            }
        }
    }

    private fun client(block: (Request) -> Response) = PosterApiClient(OkHttpClient.Builder().addInterceptor { block(it.request()) }.build())
    private fun response(request: Request, body: String, code: Int = 200) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("test").body(body.toResponseBody()).build()
}
