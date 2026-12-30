package ru.movieq.tv.data.source.hdrezka

import java.io.IOException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HdRezkaSearchRequestsTest {
    private val origin = "https://catalog.example/".toHttpUrl()
    private val calls = mutableListOf<HttpUrl>()
    private val film = """
        <div class="b-content__inline_item"><div class="b-content__inline_item-link">
        <a href="/films/fiction/12-film.html">Test</a><div>1999</div></div></div>
    """

    private fun client(reply: (HttpUrl) -> Pair<Int, String>): HdRezkaClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls.add(request.url)
            val (code, html) = reply(request.url)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(html.toResponseBody()).build()
        }.build()
        return HdRezkaClient(origin, http)
    }

    @Test fun repeatedPageStopsWithoutDiscardingTheFirstBatch() = runBlocking {
        val batches = searchHdRezkaMirrors(listOf(origin), "Test") {
            client { 200 to (film + """<a href="?page=40">40</a>""") }
        }.toList().map { it.second }
        assertEquals(listOf(null, "2", "3"), calls.map { it.queryParameter("page") })
        assertEquals(listOf("Test"), batches.flatMap { it.titles }.map { it.title })
        assertTrue(batches.last().repeatedPage)
    }

    @Test fun isolatedRepeatsDoNotHideLaterResults() = runBlocking {
        val batches = client { url ->
            val page = url.queryParameter("page")?.toInt() ?: 1
            val id = (page + 1) / 2
            200 to (film.replace("12-film", "12$id-film") + """<a href="?page=5">5</a>""")
        }.search("Test").toList()
        assertEquals(5, calls.size)
        assertEquals(3, batches.sumOf { it.titles.size })
        assertTrue(batches.none { it.repeatedPage })
    }

    @Test fun unrelatedPaginationDoesNotTriggerMoreRequests() = runBlocking {
        val batches = client {
            200 to (film + """
                <a href="https://other.example/search/?page=5">5</a>
                <a href="/comments/?page=6">6</a>
                <a href="?q=Other&amp;page=7">7</a>
            """)
        }.search("Test").toList()
        assertEquals("Test", batches.single().titles.single().title)
        assertEquals(listOf("/search/"), calls.map { it.encodedPath })
    }

    @Test fun rateLimitDoesNotTriggerSuggestionsOrRetryOnTheSameMirror() = runBlocking {
        val error = runCatching { client { 429 to "Too many requests" }.search("Test").toList() }.exceptionOrNull()
        assertTrue(error is IOException && "429" in error.message.orEmpty())
        assertEquals(listOf("/search/"), calls.map { it.encodedPath })
    }

    @Test fun failureAfterFirstPageKeepsResultsWithoutRestartingOnAnotherMirror() = runBlocking {
        val results = mutableListOf<String>()
        val error = runCatching {
            searchHdRezkaMirrors(listOf(origin, "https://other.example/".toHttpUrl()), "Test") { mirror ->
                check(mirror == origin)
                client { url ->
                    if (url.queryParameter("page") == null) 200 to (film + """<a href="?page=2">2</a>""")
                    else 503 to "Unavailable"
                }
            }.collect { (_, batch) -> results.addAll(batch.titles.map { it.title }) }
        }.exceptionOrNull()
        assertTrue(error is IOException && "503" in error.message.orEmpty())
        assertEquals(listOf("Test"), results)
        assertEquals(listOf(null, "2"), calls.map { it.queryParameter("page") })
    }

    // Minimal anonymous response observed on hdrezkavktest.org, including its nonstandard status.
    private val loginPage = """
        <title>Вход на HDrezka</title><h1>Вход</h1>
        <form id="loginForm" action="/ajax/login/">
            <input type="email" name="login_name"><input type="password" name="login_password">
        </form>
    """

    @Test fun loginPageWith404StopsSearchBeforeSuggestionsOrOtherMirrors() = runBlocking {
        val error = runCatching {
            searchHdRezkaMirrors(listOf(origin, "https://other.example/".toHttpUrl()), "Test") { mirror ->
                check(mirror == origin)
                client { 404 to loginPage }
            }.toList()
        }.exceptionOrNull()
        assertTrue(error is HdRezkaSearchLoginRequired && error.origin == origin)
        assertEquals(listOf("/search/"), calls.map { it.encodedPath })
    }

    @Test fun loginPageWith404IsNotTheEndOfTheCatalogue() = runBlocking {
        val error = runCatching { client { 404 to loginPage }.catalogue("popular", 2) }.exceptionOrNull()
        assertTrue(error is HdRezkaAccessException && error.problem == HdRezkaSite.LOGIN_REQUIRED)
        assertEquals(listOf("/page/2/"), calls.map { it.encodedPath })
    }
}
