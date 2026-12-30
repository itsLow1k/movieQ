package ru.movieq.tv.data.source.hdrezka

import java.io.IOException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class HdRezkaClientTest {
    @Test fun keepsAllDistinctStreamAddressesForTheSameQuality() {
        val quality = HdRezkaParser.qualities("[720p]https://a.example/a.mp4 or https://b.example/b.m3u8 or " +
            "https://a.example/a.mp4 or https://c.example/c.m3u8").single()
        assertEquals("b.example", quality.url.host)
        assertEquals(listOf("a.example", "c.example"), quality.alternatives.map { it.host })
    }

    private val origin = "https://catalog.example/".toHttpUrl()

    @Test fun discoveryUsesTheSelectedFilterAndOnlyOpensTitlesFromItsMirror() = runBlocking {
        val source = client { request ->
            assertEquals(origin.newBuilder().addQueryParameter("filter", "watching").build(), request.url)
            "<div id='dle-content'>" + card("/films/12-film.html", "Фильм", "2025") +
                card("https://other.example/films/13-film.html", "Чужая карточка", "") + "</div>"
        }
        val title = source.catalogue("watching").titles.single()
        assertEquals(origin.resolve("/films/12-film.html"), title.url)
        assertEquals("2025", title.metadata)
    }

    @Test fun detailsReadCastInOrderWithoutDirectorsOrDuplicates() {
        val title = HdRezkaTitle(origin.resolve("/films/12-film.html")!!, "Фильм", "", "Фильм")
        fun cast(html: String) = HdRezkaParser.details(Jsoup.parse(
            """<script>sof.tv.initCDNMoviesEvents(12, 4, {});</script>$html"""
        ), title).actors.map { it.name }
        val director = """<span itemprop="director"><span itemprop="name">Режиссёр</span></span>"""
        assertTrue(cast(director).isEmpty())
        assertEquals(listOf("Анна", "Иван"), cast("""$director
            <span itemprop="actor"><a itemprop="name">Анна</a> (роль)</span>
            <span itemprop="actor">Иван</span><span itemprop="actor">Анна</span>"""))
        assertEquals(listOf("Иван"), cast("""<table class="b-post__info">
            <tr><td>Режиссёр:</td><td><a href="/person/1">Анна</a></td></tr>
            <tr><td>В ролях:</td><td><a href="/person/2">Иван</a></td></tr></table>"""))
    }

    @Test fun portraitsStayWithTheirActorsAndNeverReplaceFilmArtwork() = runBlocking {
        val source = client { request ->
            when (request.url.encodedPath) {
                "/films/12-film.html" -> """<script>sof.tv.initCDNMoviesEvents(12, 4, {});</script>
                    <span itemprop="actor"><img itemprop="image" data-src="/a.jpg"><a href="/person/1">Анна</a></span>
                    <span itemprop="actor"><a href="/person/2">Иван</a></span>
                    <span itemprop="actor"><a href="https://other.example/person/3" data-photo="/c.jpg">Ирина</a></span>"""
                "/person/2" -> """<meta property="og:image" content="/b.jpg">"""
                else -> error("Unexpected request")
            }
        }
        val title = HdRezkaTitle(origin.resolve("/films/12-film.html")!!, "Фильм", "", "Фильм")
        val details = source.details(title)
        val actors = details.actors
        assertEquals(origin.resolve("/a.jpg"), actors[0].photo)
        assertEquals(origin.resolve("/b.jpg"), source.actorPhoto(actors[1].profile!!))
        assertNull(actors[2].profile)
        assertEquals(origin.resolve("/c.jpg"), actors[2].photo)
        assertTrue(details.extraPosters.isEmpty())
    }

    @Test fun discoveryRequestsWholePagesAndStopsAtTheAdvertisedEnd() = runBlocking {
        val source = client { request ->
            assertEquals("popular", request.url.queryParameter("filter"))
            when (request.url.encodedPath) {
                "/" -> (1..18).joinToString("") { card("/films/$it-film.html", "Фильм $it", "") } +
                    "<a href='/page/2/?filter=popular'>2</a>"
                "/page/2/" -> card("/films/19-film.html", "Последний фильм", "") +
                    "<a href='/page/2/?filter=popular'>2</a><a href='/page/3/?filter=watching'>3</a>"
                else -> error("Unexpected request")
            }
        }
        val first = source.catalogue("popular")
        val last = source.catalogue("popular", 2)
        assertEquals(18, first.titles.size)
        assertTrue(first.hasNext)
        assertEquals("Последний фильм", last.titles.single().title)
        assertFalse(last.hasNext)
    }

    @Test fun commentsUseTheTitleRefererAndRequestedPage() = runBlocking {
        val title = HdRezkaTitle(origin.resolve("/films/12-film.html")!!, "Фильм", "", "")
        val source = client { request ->
            assertEquals("/ajax/get_comments/", request.url.encodedPath)
            assertEquals("12", request.url.queryParameter("news_id"))
            assertEquals("2", request.url.queryParameter("cstart"))
            assertEquals(title.url.toString(), request.header("Referer"))
            JSONObject().put("success", true).put("has_more", false).put("comments", """
                <div id='comment-id-31'><article class='b-comment'>
                <span class='name'>Зритель</span><time>Сегодня</time>
                <div class='message'><div class='text'>История &amp; герои<br>Хорошая игра.</div></div>
                </article></div>
            """.trimIndent()).toString()
        }
        val page = source.comments(title, null, 2)
        assertEquals(HdRezkaComment("comment-id-31", "Зритель", "Сегодня", "История & герои\nХорошая игра."),
            page.comments.single())
        assertFalse(page.hasMore)
    }

    @Test fun descriptionDoesNotRequirePoster() {
        val full = "Длинное описание. ".repeat(120) + "Конец."
        val page = Jsoup.parse("""<meta itemprop="description" content="Анонс">
            <div class="b-post__description_text">$full</div>
            <script>sof.tv.initCDNMoviesEvents(12, 4, {});</script>""")
        val item = HdRezkaTitle(origin.resolve("/films/fiction/12-film.html")!!, "Фильм", "", "")
        assertEquals(full, HdRezkaParser.details(page, item).description)
    }

    @Test fun loginUsesTheSelectedOriginAndRetainsItsSession() = runBlocking {
        var stored = emptyList<Cookie>()
        val jar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { stored = cookies }
            override fun loadForRequest(url: HttpUrl) = stored.filter { it.matches(url) }
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(origin.resolve("/ajax/login/"), request.url)
            assertEquals("POST", request.method)
            val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertTrue(form.contains("login_name=user%40example.com"))
            assertTrue(form.contains("login_password=secret"))
            assertTrue(form.contains("login_not_save=0"))
            jar.saveFromResponse(request.url, listOf(checkNotNull(Cookie.parse(request.url, "dle_user_id=fixture; Path=/; Secure"))))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"success":true}""".toResponseBody()).build()
        }.build()
        HdRezkaClient(origin, http, jar).login("user@example.com", "secret")
        assertEquals("fixture", jar.loadForRequest(origin).single().value)
        assertTrue(jar.loadForRequest("https://other.example/".toHttpUrl()).isEmpty())
    }

    @Test fun loginReportsRejectionAndUnexpectedForms() = runBlocking {
        for (body in listOf("""{"success":false,"message":"Неверный пароль"}""", "<h1>Проверка браузера</h1>")) {
            val error = runCatching { client { body }.login("user", "secret") }.exceptionOrNull()
            assertTrue(error is IOException)
            assertFalse(error?.message.orEmpty().contains("secret"))
        }
    }

    @Test fun loginDiscoveryReturnsOnlyTheSelectedOrPreviouslyKnownMirror() = runBlocking {
        val mirror = "https://mirror.example/".toHttpUrl()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
            if (request.url == origin) {
                response.code(302).header("Location", "${mirror}login/").body("".toResponseBody())
            } else {
                response.code(200).body("<title>HDRezka</title>".toResponseBody())
            }
            response.build()
        }.build()
        val client = HdRezkaClient(origin, http)

        assertEquals(mirror, client.resolveLoginOrigin(setOf(mirror)))
        val error = runCatching { client.resolveLoginOrigin(emptySet()) }.exceptionOrNull()
        assertEquals(HdRezkaSite.BROWSER_REQUIRED, (error as? HdRezkaAccessException)?.problem)
    }

    @Test fun playerResponsePreservesExternalSubtitlesForEveryQuality() = runBlocking {
        val title = HdRezkaTitle(origin.resolve("/films/12-film.html")!!, "Film", "", "")
        val translation = HdRezkaTranslation(1, "Original")
        val details = HdRezkaDetails(title, 12, false, listOf(translation))
        val client = client {
            JSONObject().put("url", "[1080p]https://cdn.example/full.m3u8,[720p]https://cdn.example/low.m3u8")
                .put("subtitle", "[Русский]https://cdn.example/ru.srt,[English]https://cdn.example/en.vtt").toString()
        }
        val qualities = client.qualities(details, translation)
        assertEquals(2, qualities.size)
        qualities.forEach {
            assertEquals(listOf("Русский", "English"), it.subtitles.map { subtitle -> subtitle.title })
            assertEquals("/ru.srt", it.subtitles.first().url.encodedPath)
        }
    }

    @Test fun posterLinksUseLazyArtworkAndCanFallBackToTheTitlePage() {
        val listing = Jsoup.parse(
            """<div class="b-content__inline_item">
                <div class="b-content__inline_item-cover">
                    <img src="/blank.gif" data-src="//cdn.example/covers/film.jpg" data-original="/covers/film.jpg">
                </div>
                <div class="b-content__inline_item-link"><a href="/films/12-film.html">Фильм</a><div>1999</div></div>
            </div>""", origin.toString()
        )
        val title = HdRezkaParser.titles(listing, origin).single()
        assertEquals(
            listOf("https://catalog.example/covers/film.jpg", "https://cdn.example/covers/film.jpg"),
            title.posterUrls.map { it.toString() }
        )
        val detail = Jsoup.parse("""
            <meta property="og:image" content="/covers/detail.jpg">
            <div class="b-sidecover"><img src="//cdn.example/covers/full.jpg"></div>
        """.trimIndent())
        assertEquals(
            listOf("https://catalog.example/covers/detail.jpg", "https://cdn.example/covers/full.jpg"),
            HdRezkaParser.detailPosters(detail, title.url).map { it.toString() }
        )
    }

    @Test fun cleartextPostersAreLimitedToThePublicRezkaImageHost() {
        val cdn = "http://images.rzk.ist/uploads/film.jpg".toHttpUrl()
        val document = Jsoup.parse("""<meta property="og:image" content="$cdn">""")
        assertEquals(listOf(cdn), HdRezkaParser.detailPosters(document, origin))
        assertEquals(cdn, HdRezkaSite.cleartextPosterFallback("https://images.rzk.ist/uploads/film.jpg".toHttpUrl()))
        assertNull(HdRezkaSite.cleartextPosterFallback("https://images.rzk.ist/uploads/film.jpg?token=private".toHttpUrl()))
        assertNull(HdRezkaSite.cleartextPosterFallback("https://other.example/uploads/film.jpg".toHttpUrl()))
    }

    @Test fun searchPreservesDifferentTitlesAcrossPagesEvenWhenNamesMatch() = runBlocking {
        val pages = mutableListOf<Int>()
        val client = client { request ->
            assertEquals("Матрица & кино", request.url.queryParameter("q"))
            val page = request.url.queryParameter("page")?.toInt() ?: 1
            pages.add(page)
            val film = card("/films/fiction/12-film.html", "Матрица", "1999, фантастика")
            when (page) {
                1 -> film + card("/films/fiction/14-remake.html", "Матрица", "2021, фантастика") +
                    """<a href="?q=Матрица%20%26%20кино&amp;page=3">3</a>"""
                2 -> film
                3 -> card("/series/fiction/23-series.html", "Матрица", "2025, драма")
                else -> error("Unexpected page $page")
            }
        }
        val matches = client.search("Матрица & кино").toList().flatMap { it.titles }
        assertEquals(listOf(1, 2, 3), pages)
        assertEquals(listOf("Фильм", "Фильм", "Сериал"), matches.map { it.type })
        assertEquals(listOf("1999", "2021", "2025"), matches.map { it.metadata.substringBefore(',') })
    }

    @Test fun filmAndEpisodeUseTheirOwnRequestsAndQualities() = runBlocking {
        val actions = mutableListOf<String>()
        val client = client { request ->
            when (request.url.encodedPath) {
                "/search/" -> card("/films/fiction/12-film.html", "Фильм", "1999") +
                    card("/series/fiction/23-series.html", "Сериал", "2025")
                "/films/fiction/12-film.html" -> "<script>sof.tv.initCDNMoviesEvents(12, 4, {});</script>"
                "/series/fiction/23-series.html" -> """
                    <script>sof.tv.initCDNSeriesEvents(23, 8, {});</script>
                    <ul id="translators-list"><li data-translator_id="8">Original</li><li data-translator_id="11">Studio</li></ul>
                """
                "/ajax/get_cdn_series/" -> {
                    val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    actions.add(form)
                    if ("action=get_episodes" in form) JSONObject().put("episodes", """
                        <li class="b-simple_episode__item" data-season_id="2" data-episode_id="3">Серия 3</li>
                        <li class="b-simple_episode__item" data-season_id="1" data-episode_id="1">Серия 1</li>
                    """).toString()
                    else JSONObject().put("url", "[720p]https://cdn.example/720.mp4," +
                        "[<b>1080p Ultra</b>]https://cdn.example/full.mp4 or https://cdn.example/full.m3u8").toString()
                }
                else -> error("Unexpected request")
            }
        }
        val (film, series) = client.search("Матрица").toList().single().titles
        val details = client.details(film)
        val filmOptions = client.qualities(details, details.translations.single())
        assertEquals(listOf("1080p Ultra", "720p"), filmOptions.map { it.title })
        assertEquals("/full.m3u8", filmOptions.first().url.encodedPath)

        val show = client.details(series)
        val dub = show.translations.last()
        val episodes = client.episodes(show, dub)
        assertEquals(listOf(HdRezkaEpisode(1, 1), HdRezkaEpisode(2, 3)), episodes)
        assertEquals(filmOptions, client.qualities(show, dub, episodes.last()))
        assertEquals(listOf(
            "action=get_movie&id=12&translator_id=4",
            "action=get_episodes&id=23&translator_id=11",
            "action=get_stream&id=23&translator_id=11&season=2&episode=3"
        ), actions)
    }

    @Test fun emptyFirstPageIsRetriedWithTheNewSessionBeforePagingThroughFullResults() = runBlocking {
        val pages = mutableListOf<Int>()
        val session = object : CookieJar {
            private var cookies = emptyList<Cookie>()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { this.cookies = cookies }
            override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.filter { it.matches(url) }
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.encodedPath == "/search/")
            val page = request.url.queryParameter("page")?.toInt() ?: 1
            pages.add(page)
            val content = if (session.loadForRequest(request.url).isEmpty()) {
                session.saveFromResponse(request.url, listOf(checkNotNull(Cookie.parse(request.url, "PHPSESSID=fixture; Path=/"))))
                "<p>Нам не удалось ничего найти. Нет ли грамматических ошибок в запросе?</p>"
            } else if (page == 1) {
                card("/films/12-film.html", "Матрица", "1999") +
                    """<a href="?q=Матрица&amp;page=2">2</a>"""
            } else card("/series/15-series.html", "Матрица", "2024")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(content.toResponseBody()).build()
        }.build()
        val batches = HdRezkaClient(origin, http, session).search("Матрица").toList()
        assertEquals(listOf(1, 1, 2), pages)
        assertTrue(batches.all { it.quickSearchReason == null })
        assertEquals(listOf("1999", "2024"), batches.flatMap { it.titles }.map { it.metadata })
    }

    @Test fun loginPageRaisesAnErrorInsteadOfAnEmptyCatalogue() = runBlocking {
        val client = client { "<title>Вход на HDrezka</title><input type=password>" }
        val error = runCatching { client.search("Фильм").toList() }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error is HdRezkaAccessException)
        assertEquals(HdRezkaSite.LOGIN_REQUIRED, error?.message)
    }

    @Test fun loginPageVariantsAreRecognizedWithoutTreatingTheNormalLoginPopupAsAGate() {
        val gates = listOf(
            "<title>Вход на сайт</title><input type=password><input name=q>",
            "<h1>Sign in</h1><form><input type=password></form>",
            "<h2>Авторизация</h2><input type=password><div class=g-recaptcha></div>",
            "<p>Для доступа к сайту авторизуйтесь</p>",
            "<p>Please log in to continue</p>"
        )
        gates.forEach { assertEquals(it, HdRezkaSite.LOGIN_REQUIRED, HdRezkaParser.accessProblem(Jsoup.parse(it))) }
        val catalogue = card("/films/12-film.html", "Вход", "2024") +
            "<div><h2>Вход</h2><input type=password><div class=g-recaptcha></div></div>"
        assertNull(HdRezkaParser.accessProblem(Jsoup.parse(catalogue, origin.toString())))
        assertNull(HdRezkaParser.accessProblem(Jsoup.parse(
            "<title>Поиск</title><input name=q><div role=dialog><h2>Вход</h2><input type=password><div class=g-recaptcha></div></div><p>Ничего не найдено</p>"
        )))
        assertEquals(HdRezkaSite.BROWSER_REQUIRED,
            HdRezkaParser.accessProblem(Jsoup.parse("<title>Just a moment...</title><form id=challenge-form></form>")))
    }

    @Test fun aRenderedLoginGateIsDetectedEvenWhenTheHtmlContainsHiddenCatalogueCards() {
        val html = card("/films/12-film.html", "Матрица", "1999") +
            "<input type=password><h1>Вход</h1>"
        val document = Jsoup.parse(html, origin.toString())
        assertEquals(HdRezkaSite.LOGIN_REQUIRED,
            HdRezkaParser.renderedAccessProblem(document, passwordVisible = true, catalogueVisible = false))
        assertNull(HdRezkaParser.renderedAccessProblem(document, passwordVisible = false, catalogueVisible = true))
    }

    @Test fun httpLoginResponsesDoNotFallBackToQuickSearch() = runBlocking {
        for (code in listOf(401, 403, 302)) {
            var requests = 0
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                requests++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Login")
                    .header("Location", "/login/")
                    .body((if (code == 403) "<h1>Авторизация</h1><input type=password>" else "").toResponseBody()).build()
            }.build()
            val error = runCatching { HdRezkaClient(origin, http).search("Матрица").toList() }.exceptionOrNull()
            assertTrue("HTTP $code", error is HdRezkaAccessException)
            assertEquals(HdRezkaSite.LOGIN_REQUIRED, error?.message)
            assertEquals(1, requests)
        }
    }

    @Test fun searchRedirectReportsTheDestination() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Redirect")
                .header("Location", "https://another-fixture.example/")
                .body("".toResponseBody()).build()
        }.build()
        val error = runCatching { HdRezkaClient(origin, http).search("Матрица").toList() }.exceptionOrNull()
        assertEquals("https://another-fixture.example/".toHttpUrl(), (error as? HdRezkaRedirect)?.target)
    }

    @Test fun redirectedLoginReturnsTheLandingPageWithoutRepostingCredentials() = runBlocking {
        val requests = mutableListOf<Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(307).message("Redirect")
                .header("Location", "https://mirror.example/login/")
                .body("".toResponseBody()).build()
        }.build()

        val landing = HdRezkaClient(origin, http).login("user", "password")

        assertEquals("https://mirror.example/login/".toHttpUrl(), landing)
        assertEquals(listOf("POST"), requests.map { it.method })
        assertEquals(listOf(origin.host), requests.map { it.url.host })
    }

    @Test fun premiumFilterUsesPlayerMarkersAndReportsWhenEveryQualityIsLocked() = runBlocking {
        val free = HdRezkaTranslation(4, "Оригинал")
        val locked = HdRezkaTranslation(5, "Студия")
        val film = HdRezkaTitle(checkNotNull(origin.resolve("/films/12-film.html")), "Фильм", "1999", "Фильм")
        val details = HdRezkaDetails(film, 12, false, listOf(free, locked))
        val premium = """[<span class="pjs-prem-quality">1080p Ultra</span>]https://cdn.example/ultra.m3u8,""" +
            """[<b>720p</b><img src="/images/prem-icon.svg">]https://cdn.example/locked.m3u8"""
        val client = client { request ->
            val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val variants = if ("translator_id=4" in form) {
                "$premium,[1080p]https://cdn.example/1080.m3u8,[720p]https://cdn.example/free.m3u8"
            } else premium
            JSONObject().put("url", variants).toString()
        }

        assertEquals(
            listOf("1080p Ultra", "1080p", "720p"),
            client.qualities(details, free).map { it.title }
        )
        val filtered = client.qualities(details, free, hidePremium = true)
        assertEquals(listOf("1080p", "720p"), filtered.map { it.title })
        assertEquals("/free.m3u8", filtered.last().url.encodedPath)
        assertTrue(client.qualities(details, locked).all { it.requiresPremium })
        val error = runCatching { client.qualities(details, locked, hidePremium = true) }.exceptionOrNull()
        assertTrue(error is HdRezkaPremiumRequiredException)
    }

    @Test fun translationFilterIsScopedToTheEpisodeAndKeepsUnconfirmedVoices() = runBlocking {
        val title = HdRezkaTitle(checkNotNull(origin.resolve("/series/12-show.html")), "Сериал", "", "")
        val details = HdRezkaParser.details(Jsoup.parse("""
            <ul id="translators-list">
                <li data-translator_id="1">Обычная</li>
                <li data-translator_id="2">Студия</li>
                <li data-translator_id="3" data-premium="1">Платная</li>
                <li data-translator_id="4">Нет ответа</li>
                <li data-translator_id="5">Только платные качества</li>
            </ul>
        """), title)
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val mixed = """[<span class="pjs-prem-quality">1080p</span>]https://cdn.example/high,[720p]https://cdn.example/free"""
        val client = client { request ->
            val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            calls.add(form)
            when {
                "translator_id=2" in form && "episode=1" in form ->
                    JSONObject().put("premium_content", true)
                        .put("url", "[720p]https://cdn.example/clip,[480p]https://cdn.example/clip")
                "translator_id=4" in form -> throw IOException("Unavailable")
                "translator_id=5" in form -> JSONObject().put("url", mixed.substringBefore(','))
                else -> JSONObject().put("url", mixed)
            }.toString()
        }
        val first = HdRezkaEpisode(1, 1)
        val voices = details.translations
        val normal = client.options(details, first, voices, hidePremium = false, hideTranslations = false)
        assertEquals(voices, normal.translations)
        assertTrue(calls.isEmpty())
        assertTrue(runCatching { normal.load(voices[1]) }.exceptionOrNull() is HdRezkaPremiumRequiredException)
        calls.clear()
        val visible = client.options(details, first, voices, hidePremium = false, hideTranslations = true)
        assertEquals(listOf(1, 4), visible.translations.map { it.id })
        val streams = visible.load(voices.first())
        assertEquals(2, streams.size)
        assertEquals("720p", streams.preferredQuality("1080p").title)
        assertEquals(4, calls.size)
        assertFalse(calls.any { "translator_id=3" in it })
        val second = client.options(details, HdRezkaEpisode(1, 2), voices, hidePremium = true, hideTranslations = true)
        assertEquals(listOf(1, 2, 4), second.translations.map { it.id })
        assertEquals("720p", second.load(voices[1]).single().title)
    }

    @Test fun premiumFlagDoesNotBlockDistinctStandardStreams() = runBlocking {
        val voice = HdRezkaTranslation(1, "Студия")
        val title = HdRezkaTitle(checkNotNull(origin.resolve("/films/12-film.html")), "Фильм", "", "")
        val details = HdRezkaDetails(title, 12, false, listOf(voice))
        val client = client { JSONObject().put("premium_content", 1)
            .put("url", "[720p]https://cdn.example/a,[480p]https://cdn.example/b").toString() }
        assertEquals(2, client.qualities(details, voice).size)
    }

    @Test fun duplicateUrlsDoNotCreateFakeChoicesOrProveAPremiumRestriction() = runBlocking {
        val voice = HdRezkaTranslation(1, "Студия")
        val title = HdRezkaTitle(checkNotNull(origin.resolve("/films/12-film.html")), "Фильм", "", "")
        val details = HdRezkaDetails(title, 12, false, listOf(voice))
        val client = client { JSONObject().put("url",
            "[1080p]https://cdn.example/a,[720p]https://cdn.example/a,[480p]https://cdn.example/b").toString() }
        val options = client.options(details, null, listOf(voice), hidePremium = false, hideTranslations = true)
        assertEquals(listOf(voice), options.translations)
        assertEquals(listOf("/a", "/b"), options.load(voice).map { it.url.encodedPath })
    }

    @Test fun allPremiumVoicesCanBeHiddenWithoutARequestForPlayback() = runBlocking {
        val voice = HdRezkaTranslation(1, "Студия", requiresPremium = true)
        val title = HdRezkaTitle(checkNotNull(origin.resolve("/films/12-film.html")), "Фильм", "", "")
        val details = HdRezkaDetails(title, 12, false, listOf(voice))
        val client = client { error("Unexpected playback request") }
        val options = client.options(details, null, listOf(voice), hidePremium = false, hideTranslations = true)
        assertTrue(options.translations.isEmpty())
    }

    @Test fun quickSearchRecoversTitlesFromAnUnsupportedFullSearch() = runBlocking {
        val client = client { request ->
            when (request.url.encodedPath) {
                "/search/" -> "<title>HDRezka</title><p>Добро пожаловать</p>"
                "/engine/ajax/search.php" -> {
                    assertEquals("XMLHttpRequest", request.header("X-Requested-With"))
                    """<div class="b-search__live_section"><ul><li>
                        <a href="/films/fiction/12-film.html"><span class="enty">Матрица</span> 1999</a>
                    </li></ul></div>"""
                }
                else -> error("Unexpected request")
            }
        }
        val batch = searchHdRezkaMirrors(listOf(origin), "Матрица") { address ->
            assertEquals(origin, address)
            client
        }.toList().single().second
        assertEquals("Зеркало вернуло страницу без поисковой выдачи", batch.quickSearchReason)
        assertEquals("Матрица", batch.titles.single().title)
        assertEquals("1999", batch.titles.single().metadata)
    }

    @Test fun blockedMirrorYieldsToTheFirstReachableCatalogue() = runBlocking {
        val blocked = "https://blocked.example/".toHttpUrl()
        val full = "https://full.example/".toHttpUrl()
        val unused = "https://unused.example/".toHttpUrl()
        val quickHtml = """<div class="b-search__live_section"><ul><li>
            <a href="/films/12-film.html"><span class="enty">Подсказка</span></a>
        </li></ul></div>"""
        val batches = searchHdRezkaMirrors(listOf(blocked, full, unused), "Матрица") { origin ->
            when (origin) {
                blocked -> client(origin, 403, quickSearchBody = quickHtml) { "Forbidden" }
                full -> client(origin) {
                    card("/films/12-film.html", "Матрица", "1999") + card("/series/15-series.html", "Матрица", "2024")
                }
                else -> error("Search continued after a valid answer")
            }
        }.toList()
        assertNull(batches.single().second.quickSearchReason)
        assertEquals(listOf("1999", "2024"), batches.single().second.titles.map { it.metadata })
        assertTrue(batches.single().second.titles.all { it.url.host == full.host })
    }

    @Test fun searchStopsAtTheDomainThatRequiresLogin() = runBlocking {
        val locked = "https://login.example/".toHttpUrl()
        val unused = "https://unused.example/".toHttpUrl()
        val visited = mutableListOf<okhttp3.HttpUrl>()
        val failure = runCatching {
            searchHdRezkaMirrors(listOf(origin, locked, unused), "Матрица", onAttempt = visited::add) { address ->
                if (address == locked) client(address, 401) { "Unauthorized" }
                else client(address, 503) { "Unavailable" }
            }.toList()
        }.exceptionOrNull()
        assertEquals(locked, (failure as HdRezkaSearchLoginRequired).origin)
        assertEquals(listOf(origin, locked), visited)
    }

    @Test fun aLockedFallbackDoesNotDiscardWorkingQuickSearch() = runBlocking {
        val locked = "https://login.example/".toHttpUrl()
        val quickHtml = """<div class="b-search__live_section"><ul><li>
            <a href="/films/12-film.html"><span class="enty">Матрица</span></a>
        </li></ul></div>"""
        val results = searchHdRezkaMirrors(listOf(origin, locked), "Матрица") { address ->
            if (address == locked) client(address, 401) { "Unauthorized" }
            else client(address, 403, quickSearchBody = quickHtml) { "Forbidden" }
        }.toList()

        assertEquals(origin.host, results.single().second.titles.single().url.host)
    }

    @Test fun aHiddenLoginPopupDoesNotBlockAnEmptySearch() = runBlocking {
        val results = client { request ->
            if (request.url.encodedPath == "/search/") {
                """<form id="login-popup" hidden><input type="password"></form>
                    <p>По вашему запросу ничего не найдено</p>"""
            } else ""
        }.search("Несуществующий фильм").toList()

        assertTrue(results.isEmpty())
    }

    @Test fun quickSearchExplainsARealEmptyResponseAndAnHttpFailureDifferently() = runBlocking {
        val quickHtml = """<div class="b-search__live_section"><ul><li>
            <a href="/films/12-film.html"><span class="enty">Матрица</span></a>
        </li></ul></div>"""
        val empty = client { request ->
            if (request.url.encodedPath == "/search/") "<p>Ничего не найдено</p>" else quickHtml
        }.search("Матрица").toList().single()
        assertEquals("Страница поиска не нашла совпадений", empty.quickSearchReason)

        val blocked = client(status = 403, quickSearchBody = quickHtml) { "Forbidden" }
            .search("Матрица").toList().single()
        assertEquals("Доступ отклонён · HTTP 403", blocked.quickSearchReason)
    }

    @Test fun unavailableMirrorsReportTheCauseAndRealEmptySearchStaysEmpty() = runBlocking {
        val failed = runCatching {
            searchHdRezkaMirrors(listOf(origin), "Матрица") { client(it, 403) { "Forbidden" } }.toList()
        }.exceptionOrNull()
        assertTrue(failed is IOException)
        assertTrue(failed?.message.orEmpty().contains("catalog.example · Доступ отклонён · HTTP 403"))

        val other = "https://other.example/".toHttpUrl()
        val empty = searchHdRezkaMirrors(listOf(origin, other), "Несуществующий фильм") { address ->
            assertEquals(origin, address)
            client(address) { "<p>По вашему запросу ничего не найдено</p>" }
        }.toList()
        assertTrue(empty.isEmpty())
    }

    private val seriesTitle = HdRezkaTitle(origin.resolve("/series/23-test.html")!!, "Test", "", "Сериал")
    private val seriesHtml = """
        <script>initCDNSeriesEvents(23,8,{})</script>
        <ul id="simple-seasons-tabs">
          <li class="b-simple_season__item active" data-tab_id="1"></li>
          <li class="b-simple_season__item" data-tab_id="2"></li>
        </ul>
        <ul id="simple-episodes-list-1" class="b-simple_episodes__list">
          <li class="b-simple_episode__item active" data-id="23" data-season_id="1" data-episode_id="1"></li>
          <li class="b-simple_episode__item" data-id="23" data-season_id="1" data-episode_id="2"></li>
        </ul>
        <ul id="simple-episodes-list-2" class="b-simple_episodes__list" style="display:none">
          <li class="b-simple_episode__item" data-id="23" data-season_id="2" data-episode_id="1"></li>
        </ul>
    """
    private val voicesHtml = """
        <ul id="translators-list">
          <li class="b-translator__item" data-translator_id="5">B</li>
          <li class="b-translator__item active" data-translator_id="8">A</li>
        </ul>
    """

    @Test fun singleVoiceUsesBothSeasonsWithoutAjax() = runBlocking {
        var requests = 0
        val source = client { requests++; seriesHtml }
        val catalogue = source.episodeCatalogue(source.details(seriesTitle))
        assertEquals(1, requests)
        assertFalse(catalogue.incomplete)
        assertEquals(listOf(HdRezkaEpisode(1, 1), HdRezkaEpisode(1, 2), HdRezkaEpisode(2, 1)), catalogue.episodes)
    }

    @Test fun onlyActiveVoiceUsesInlineEpisodesAndOtherVoicesCanHaveDifferentEpisodes() = runBlocking {
        val details = HdRezkaParser.details(Jsoup.parse(voicesHtml + seriesHtml), seriesTitle)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val source = client { request ->
            requests.add(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            JSONObject().put("episodes", """<li class="b-simple_episode__item" data-season_id="3" data-episode_id="1"></li>""").toString()
        }
        val catalogue = source.episodeCatalogue(details)
        assertEquals(listOf("action=get_episodes&id=23&translator_id=5"), requests)
        assertEquals(listOf(8), catalogue.translationsFor(HdRezkaEpisode(2, 1)).map { it.id })
        assertEquals(listOf(5), catalogue.translationsFor(HdRezkaEpisode(3, 1)).map { it.id })
        val partial = client { throw IOException("offline") }.episodeCatalogue(details)
        assertTrue(partial.incomplete)
        assertEquals(3, partial.episodes.size)
    }

    @Test fun ambiguousVoiceOrBrokenSeasonListsFallBackToAjax() = runBlocking {
        val samples = listOf(
            voicesHtml.replace("item active", "item") + seriesHtml,
            voicesHtml.replace("item\"", "item active\"") + seriesHtml,
            voicesHtml.replace("id=\"8\"", "id=\"7\"") + seriesHtml,
            seriesHtml.replace("data-id=\"23\"", "data-id=\"24\""),
            seriesHtml.replace("data-episode_id=\"2\"", "data-episode_id=\"3\""),
            seriesHtml.substringBefore("<ul id=\"simple-episodes-list-2")
        )
        var requests = 0
        val source = client {
            requests++
            JSONObject().put("episodes", """<li class="b-simple_episode__item" data-season_id="4" data-episode_id="1"></li>""").toString()
        }
        for (html in samples) {
            val details = HdRezkaParser.details(Jsoup.parse(html), seriesTitle)
            assertEquals(listOf(HdRezkaEpisode(4, 1)), source.episodes(details, details.translations.last()))
        }
        assertEquals(samples.size, requests)
    }

    @Test fun cataloguePreservesRatingsAndOnlyDeduplicatesCanonicalLocalTitles() {
        val html = card("/films/12-film.html?ref=home#top", "Фильм", "2024")
            .replace("2024", """2024<span class="rating">7,5</span>""") +
            card("/films/12-film.html", "Повтор", "2024") +
            card("https://user@catalog.example/films/13-test.html", "Чужой", "2025") +
            card("https://catalog.example:8443/films/14-test.html", "Другой порт", "2026") +
            card("/series/15-test.html", "Сериал", "2023")
        val titles = HdRezkaParser.titles(Jsoup.parse(html, origin.toString()), origin)
        assertEquals(listOf("Фильм", "Сериал"), titles.map { it.title })
        assertEquals(listOf("7.5", ""), titles.map { it.rating })
        assertEquals(origin.resolve("/films/12-film.html"), titles.first().url)
    }

    @Test fun quickTitlesResolveRelativeLinksAndRejectForeignAndCredentialedUrls() {
        val html = """<div class="b-search__live_section"><ul>
            <li><a href="12-film.html">Local</a></li>
            <li><a href="//other.example/films/13-film.html">Foreign</a></li>
            <li><a href="//user@catalog.example/films/14-film.html">Credentials</a></li>
        </ul></div>"""
        val document = Jsoup.parse(html, "https://catalog.example/films/")
        assertEquals(origin.resolve("/films/12-film.html"), HdRezkaParser.quickTitles(document, origin).single().url)
    }

    private fun client(
        origin: okhttp3.HttpUrl = this.origin, status: Int = 200, quickSearchBody: String? = null,
        body: (Request) -> String
    ): HdRezkaClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val quick = quickSearchBody?.takeIf { request.url.encodedPath == "/engine/ajax/search.php" }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (quick == null) status else 200)
                .message("Fixture").body((quick ?: body(request)).toResponseBody()).build()
        }.build()
        return HdRezkaClient(origin, http)
    }

    private fun card(url: String, name: String, data: String) = """
        <div class="b-content__inline_item"><div class="b-content__inline_item-link">
        <a href="$url">$name</a><div>$data</div></div></div>
    """
}
