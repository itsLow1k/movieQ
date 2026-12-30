package ru.movieq.tv.data.source.hdrezka

import ru.movieq.tv.data.network.ServerHealth
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes

internal data class HdRezkaSearchBatch(
    val titles: List<HdRezkaTitle>,
    val quickSearchReason: String? = null,
    val repeatedPage: Boolean = false
)
internal data class HdRezkaCataloguePage(val titles: List<HdRezkaTitle>, val hasNext: Boolean)

private val cataloguePagePath = Regex("""/page/([1-9]\d*)/?""")

internal class HdRezkaEpisodeCatalogue(
    private val byTranslation: Map<HdRezkaTranslation, Set<HdRezkaEpisode>>,
    val incomplete: Boolean
) {
    val episodes = byTranslation.values.flatten().distinct()
        .sortedWith(compareBy(HdRezkaEpisode::season, HdRezkaEpisode::number))

    fun translationsFor(episode: HdRezkaEpisode) =
        byTranslation.filterValues { episode in it }.keys.toList()
}

internal class HdRezkaPremiumRequiredException(message: String = "Все качества для выбранной озвучки требуют подписки HDRezka") :
    IOException(message)

internal class HdRezkaOptions(
    val episode: HdRezkaEpisode?,
    val translations: List<HdRezkaTranslation>,
    val load: suspend (HdRezkaTranslation) -> List<HdRezkaQuality>
)

internal class HdRezkaAccessException(val problem: String) : IOException(problem)
internal class HdRezkaRedirect(val target: HttpUrl) : IOException("HDRezka перенаправляет на ${target.host}")
internal class HdRezkaSearchLoginRequired(val origin: HttpUrl) : IOException(HdRezkaSite.LOGIN_REQUIRED)
internal data class HdRezkaLanding(val url: HttpUrl, val error: IOException? = null)

internal class HdRezkaSession(private val shareBrowserCookies: Boolean = true) : CookieJar {
    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (shareBrowserCookies && HdRezkaBrowserSession.save(url, cookies)) return
        for (cookie in cookies) {
            this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            if (cookie.expiresAt > System.currentTimeMillis()) this.cookies.add(cookie)
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (shareBrowserCookies) HdRezkaBrowserSession.load(url)?.let { return it }
        return cookies.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
    }
}

internal class HdRezkaClient(
    val origin: HttpUrl,
    private val httpClient: OkHttpClient? = null,
    private val session: CookieJar = HdRezkaSession()
) {
    private val http = calls(session)
    private val posterHttp = ExternalNetwork.calls(httpClient) {
        cookieJar(object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                if (HdRezkaSite.isSameOrigin(origin, url)) session.loadForRequest(url) else emptyList()

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                if (HdRezkaSite.isSameOrigin(origin, url)) session.saveFromResponse(url, cookies)
            }
        })
        followRedirects(true)
        followSslRedirects(false)
        connectTimeout(4, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
    }
    private val cleartextPosterHttp = ExternalNetwork.calls(httpClient) {
        cookieJar(CookieJar.NO_COOKIES)
        followRedirects(false)
        connectTimeout(4, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
    }
    private val loginHttp by lazy {
        if (session is HdRezkaSession && HdRezkaBrowserSession.hasCookieStore) {
            calls(object : CookieJar by session {
                // The login response is stored from its original Set-Cookie headers.
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            })
        } else http
    }

    private fun calls(jar: CookieJar) = ExternalNetwork.calls(httpClient) {
        cookieJar(jar)
        followRedirects(false)
        followSslRedirects(false)
        connectTimeout(7, TimeUnit.SECONDS)
        callTimeout(20, TimeUnit.SECONDS)
    }

    fun search(query: String) = flow {
        val search = HdRezkaSite.startUrl(origin, query)
        val seen = mutableSetOf<HttpUrl>()
        var page = 1
        var lastPage = 1
        var previous: List<HdRezkaTitle> = emptyList()
        var identicalPages = 0
        while (page <= lastPage) {
            val url = if (page == 1) search else search.newBuilder().addQueryParameter("page", page.toString()).build()
            val (document, titles) = try {
                searchPage(url, allowSessionRetry = page == 1)
            } catch (error: IOException) {
                if (error is HdRezkaAccessException || error is HdRezkaRedirect) throw error
                if (page != 1 || error is HdRezkaHttpException &&
                    error.code !in listOf(403, 404, 405) && error.code !in 300..399
                ) throw error
                quickSearch(query, error)?.let { emit(it) }
                return@flow
            }
            if (titles.isEmpty()) {
                val problem = if (HdRezkaParser.isEmptySearch(document)) null
                    else IOException("Зеркало вернуло страницу без поисковой выдачи")
                if (page == 1) {
                    quickSearch(query, problem)?.let { emit(it) }
                } else if (problem != null) {
                    throw problem
                }
                return@flow
            }
            val items = titles.filter { seen.add(it.url) }
            if (items.isNotEmpty()) emit(HdRezkaSearchBatch(items))
            val links = document.select("a[href*='page='], link[rel=next]")
            val advertised = links.mapNotNull { link ->
                val target = url.resolve(link.attr("href")) ?: return@mapNotNull null
                if (!HdRezkaSite.isSameOrigin(origin, target) || target.encodedPath != search.encodedPath ||
                    target.queryParameter("q")?.let { it != query } == true
                ) return@mapNotNull null
                target.queryParameter("page")?.toIntOrNull()
            }.maxOrNull()
            lastPage = maxOf(lastPage, advertised ?: page)
            // One duplicate page can precede fresh results. Compare the entire ordered URL list.
            val samePage = items.isEmpty() && titles.size == previous.size &&
                titles.indices.all { titles[it].url == previous[it].url }
            identicalPages = if (samePage) identicalPages + 1 else 1
            if (page >= lastPage) return@flow
            if (identicalPages >= 3) {
                emit(HdRezkaSearchBatch(emptyList(), repeatedPage = true))
                return@flow
            }
            previous = titles
            page++
        }
    }.flowOn(Dispatchers.Default)

    private suspend fun searchPage(url: HttpUrl, allowSessionRetry: Boolean): Pair<Document, List<HdRezkaTitle>> {
        val previousCookies = if (allowSessionRetry) session.loadForRequest(url) else emptyList()
        val document = html(url)
        val titles = HdRezkaParser.titles(document, origin)
        if (allowSessionRetry && titles.isEmpty()) {
            val cookies = session.loadForRequest(url)
            if (cookies.isNotEmpty() && cookies != previousCookies) {
                // A mirror can open an anonymous session and return an empty first response.
                val retry = html(url)
                return retry to HdRezkaParser.titles(retry, origin)
            }
        }
        return document to titles
    }

    private suspend fun quickSearch(query: String, fullSearchProblem: IOException?): HdRezkaSearchBatch? {
        val url = checkNotNull(origin.resolve("/engine/ajax/search.php"))
            .newBuilder().addQueryParameter("q", query).build()
        val document = try {
            html(url, ajax = true)
        } catch (error: IOException) {
            if (error is HdRezkaAccessException || error is HdRezkaRedirect) throw error
            if (fullSearchProblem != null) throw fullSearchProblem
            return null
        }
        val titles = HdRezkaParser.quickTitles(document, origin)
        if (titles.isNotEmpty()) {
            val reason = when {
                fullSearchProblem == null -> "Страница поиска не нашла совпадений"
                else -> fullSearchProblem.message ?: "Не удалось загрузить страницу поиска"
            }
            return HdRezkaSearchBatch(titles, reason)
        }
        if (fullSearchProblem != null) throw fullSearchProblem
        return null
    }

    suspend fun details(title: HdRezkaTitle): HdRezkaDetails = withContext(Dispatchers.Default) {
        HdRezkaParser.details(html(title.url), title)
    }

    suspend fun catalogue(filter: String, page: Int = 1): HdRezkaCataloguePage = withContext(Dispatchers.Default) {
        val url = origin.newBuilder().encodedPath(if (page == 1) "/" else "/page/$page/")
            .addQueryParameter("filter", filter).build()
        val document = try {
            html(url)
        } catch (error: HdRezkaHttpException) {
            if (page == 1 || error.code != 404) throw error
            return@withContext HdRezkaCataloguePage(emptyList(), hasNext = false)
        }
        val titles = HdRezkaParser.titles(document, origin)
        if (page == 1 && titles.isEmpty()) throw IOException("Подборка HDRezka недоступна")
        val lastAdvertisedPage = document.select("a[href*='/page/'], link[rel=next]").mapNotNull { link ->
            val target = url.resolve(link.attr("href")) ?: return@mapNotNull null
            if (!HdRezkaSite.isSameOrigin(origin, target) ||
                target.queryParameter("filter")?.let { it != filter } == true ||
                target.queryParameter("genre")?.let { it != "0" } == true
            ) return@mapNotNull null
            cataloguePagePath.matchEntire(target.encodedPath)?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull()
        HdRezkaCataloguePage(titles, hasNext = titles.isNotEmpty() &&
            page < Int.MAX_VALUE && (lastAdvertisedPage == null || lastAdvertisedPage > page))
    }

    suspend fun comments(title: HdRezkaTitle, id: Int?, page: Int): HdRezkaCommentPage = withContext(Dispatchers.Default) {
        if (!HdRezkaSite.isSameOrigin(origin, title.url)) throw IOException("HDRezka сменила домен")
        val newsId = id ?: HdRezkaParser.titleId(title.url)
            ?: throw IOException("Не удалось определить ID карточки HDRezka")
        val url = origin.newBuilder().encodedPath("/ajax/get_comments/")
            .addQueryParameter("t", System.currentTimeMillis().toString())
            .addQueryParameter("news_id", newsId.toString())
            .addQueryParameter("cstart", page.toString())
            .addQueryParameter("type", "0")
            .addQueryParameter("comment_id", "0")
            .addQueryParameter("skin", "hdrezka")
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json, text/html")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", title.url.toString())
            .build()
        try {
            val response = bytes(request).toString(Charsets.UTF_8)
            val json = if (response.trimStart().startsWith("{")) {
                try {
                    JSONObject(response)
                } catch (_: JSONException) {
                    throw IOException("HDRezka вернула неизвестный формат комментариев")
                }
            } else null
            if (json?.optBoolean("success", true) == false) {
                throw IOException("HDRezka не выдала комментарии")
            }
            val fragment = if (json == null) response else {
                val data = json.optJSONObject("data") ?: json
                listOf("comments", "html", "content", "data").firstNotNullOfOrNull { data.opt(it) as? String }
                    ?: throw IOException("HDRezka вернула неизвестный формат комментариев")
            }
            val document = Jsoup.parseBodyFragment(fragment, title.url.toString())
            val comments = HdRezkaParser.comments(document)
            if (json == null && comments.isEmpty() && document.getElementById("hd-comments-list") == null) {
                HdRezkaParser.accessProblem(document)?.let { throw HdRezkaAccessException(it) }
                throw IOException("HDRezka вернула неизвестный формат комментариев")
            }
            HdRezkaCommentPage(comments, comments.isNotEmpty() && (json?.optBoolean("has_more", true) ?: true))
        } catch (error: IOException) {
            if (page != 1 || error is HdRezkaAccessException || error is HdRezkaRedirect) throw error
            val document = html(title.url)
            val comments = HdRezkaParser.comments(document)
            if (comments.isEmpty() && document.getElementById("hd-comments-list") == null) throw error
            HdRezkaCommentPage(comments, false)
        }
    }

    suspend fun resolveLoginOrigin(knownOrigins: Set<HttpUrl>): HttpUrl {
        val landing = checkLanding(origin)
        val target = checkNotNull(HdRezkaSite.pageOrigin(landing.url.toString()))
        if ((target != origin && target !in knownOrigins) ||
            (landing.error as? HdRezkaAccessException)?.problem == HdRezkaSite.BROWSER_REQUIRED
        ) throw HdRezkaAccessException(HdRezkaSite.BROWSER_REQUIRED)
        return target
    }

    suspend fun login(username: String, password: String): HttpUrl = withContext(Dispatchers.IO) {
        val url = checkNotNull(origin.resolve("/ajax/login/"))
        val form = FormBody.Builder().add("login_name", username.trim()).add("login_password", password)
            .add("login_not_save", "0").add("login", "submit").build()
        val request = Request.Builder().url(url).header("Referer", origin.toString())
            .header("Origin", origin.toString().removeSuffix("/"))
            .header("X-Requested-With", "XMLHttpRequest").post(form).build()
        val result = try {
            JSONObject(loginBody(request).toString(Charsets.UTF_8))
        } catch (redirect: HdRezkaRedirect) {
            return@withContext redirect.target
        } catch (error: HdRezkaHttpException) {
            if (error.code in listOf(403, 404, 405)) throw HdRezkaAccessException(HdRezkaSite.BROWSER_REQUIRED)
            throw error
        } catch (_: JSONException) {
            throw HdRezkaAccessException(HdRezkaSite.BROWSER_REQUIRED)
        }
        if (!result.optBoolean("success")) {
            val message = Jsoup.parseBodyFragment(result.optString("message")).text().take(180)
            throw IOException(message.ifBlank { "Не удалось войти. Проверьте логин и пароль или откройте сайт." })
        }
        origin
    }

    private suspend fun loginBody(request: Request): ByteArray {
        var setCookieHeaders = emptyList<String>()
        try {
            return bytes(request, loginNavigation = true, calls = loginHttp, onSetCookies = { setCookieHeaders = it })
        } finally {
            HdRezkaBrowserSession.persistLoginCookies(request.url, setCookieHeaders)
        }
    }

    suspend fun checkLanding(start: HttpUrl): HdRezkaLanding {
        var target = start
        val visited = mutableSetOf<HttpUrl>()
        while (visited.size < 8 && visited.add(target)) {
            try {
                html(target, loginNavigation = true)
                return HdRezkaLanding(target)
            } catch (redirect: HdRezkaRedirect) {
                target = redirect.target
            } catch (error: IOException) {
                return HdRezkaLanding(target, error)
            }
        }
        throw IOException("Не удалось открыть страницу после входа · цикл или слишком много перенаправлений")
    }

    suspend fun actorPhoto(profile: HttpUrl): HttpUrl? = withContext(Dispatchers.Default) {
        HdRezkaParser.actorPhoto(html(profile), profile)
    }

    fun posterReferer(url: HttpUrl, page: HttpUrl): HttpUrl {
        if (!HdRezkaSite.isSameOrigin(page, url)) {
            if (page.host == origin.host && page.port == origin.port) return origin
            return page.newBuilder().encodedPath("/").query(null).fragment(null).build()
        }
        return if (page.query == null && page.fragment == null) page
            else page.newBuilder().query(null).fragment(null).build()
    }

    fun posterCall(url: HttpUrl, page: HttpUrl): Call {
        val request = Request.Builder().url(url).header("Accept", "image/*")
        if (HdRezkaSite.isCleartextPoster(url)) return cleartextPosterHttp.newCall(request.build())
        require(url.isHttps) { "Неизвестный HTTP-адрес постера HDRezka" }
        request.header("Referer", posterReferer(url, page).toString()).apply {
            HdRezkaBrowserSession.userAgent?.let { header("User-Agent", it) }
        }
        return posterHttp.newCall(request.build())
    }

    suspend fun episodes(
        details: HdRezkaDetails,
        translation: HdRezkaTranslation
    ): List<HdRezkaEpisode> = withContext(Dispatchers.Default) {
        details.inlineEpisodes?.takeIf { it.translationId == translation.id }?.let { return@withContext it.episodes }
        val response = playerRequest(details, translation, "get_episodes")
        HdRezkaParser.episodes(response.optString("episodes")).ifEmpty {
            throw IOException("HDRezka не вернула список серий")
        }
    }

    suspend fun episodeCatalogue(details: HdRezkaDetails): HdRezkaEpisodeCatalogue = coroutineScope {
        val requests = Semaphore(4)
        val results = details.translations.map { translation ->
            async {
                requests.withPermit {
                    try {
                        translation to Result.success(episodes(details, translation).toSet())
                    } catch (error: IOException) {
                        translation to Result.failure(error)
                    }
                }
            }
        }.awaitAll()
        val entries = results.mapNotNull { (translation, result) ->
            result.getOrNull()?.let { translation to it }
        }.toMap()
        if (entries.isEmpty()) throw results.first().second.exceptionOrNull()
            ?: IOException("HDRezka не вернула список серий")
        HdRezkaEpisodeCatalogue(entries, entries.size < results.size)
    }

    /** Only inspect the selected film or episode. A timeout is not evidence of a paywall. */
    suspend fun options(
        details: HdRezkaDetails, episode: HdRezkaEpisode?, translations: List<HdRezkaTranslation>,
        hidePremium: Boolean, hideTranslations: Boolean
    ): HdRezkaOptions {
        suspend fun load(voice: HdRezkaTranslation): List<HdRezkaQuality> {
            val streams = qualities(details, voice, episode, hidePremium)
            if (hideTranslations && streams.all { it.requiresPremium }) throw HdRezkaPremiumRequiredException()
            return streams
        }
        if (!hideTranslations) return HdRezkaOptions(episode, translations, ::load)

        val permits = Semaphore(3)
        val checked = coroutineScope {
            translations.filterNot { it.requiresPremium }.map { voice ->
                async {
                    val streams = withTimeoutOrNull(6_000L) {
                        try { permits.withPermit { load(voice) } }
                        catch (_: HdRezkaPremiumRequiredException) { emptyList() }
                        catch (_: IOException) { null }
                    }
                    voice to streams
                }
            }.awaitAll().toMap()
        }
        val visible = checked.filterValues { it == null || it.isNotEmpty() }.keys.toList()
        // A long playback can outlive a signed stream URL. Only reuse fresh setup responses.
        val ready = checked.toMutableMap()
        val checkedAt = System.nanoTime()
        return HdRezkaOptions(episode, visible) { voice ->
            if (voice !in visible) throw HdRezkaPremiumRequiredException()
            ready.remove(voice)?.takeIf { System.nanoTime() - checkedAt < TimeUnit.MINUTES.toNanos(1) }
                ?: load(voice)
        }
    }

    suspend fun qualities(
        details: HdRezkaDetails,
        translation: HdRezkaTranslation,
        episode: HdRezkaEpisode? = null,
        hidePremium: Boolean = false
    ): List<HdRezkaQuality> = withContext(Dispatchers.Default) {
        val response = playerRequest(details, translation, if (episode == null) "get_movie" else "get_stream", episode)
        val subtitles = HdRezkaParser.subtitles(response.optString("subtitle"))
        val parsed = HdRezkaParser.qualities(response.optString("url"))
        // A subscription clip can be returned as the same file for every resolution.
        val byUrl = parsed.groupBy { it.url }
        val regular = parsed.filterNot { it.requiresPremium || it.title.contains("Ultra", ignoreCase = true) }
        if (response.premiumContent() && (byUrl.size <= 1 ||
                (regular.size > 1 && regular.all { it.url == regular.first().url }))) {
            throw HdRezkaPremiumRequiredException("Эта озвучка доступна только с HDRezka Premium")
        }
        // Multiple labels for one file cannot be switched by ExoPlayer.
        val qualities = byUrl.values.map { labels ->
            (labels.firstOrNull { !it.requiresPremium } ?: labels.first()).copy(subtitles = subtitles)
        }.ifEmpty {
            throw IOException("HDRezka не вернула доступные качества")
        }
        if (hidePremium) qualities.filterNot { it.requiresPremium }.ifEmpty {
            throw HdRezkaPremiumRequiredException()
        } else qualities
    }

    private fun JSONObject.premiumContent() = optBoolean("premium_content") || optInt("premium_content") == 1

    private suspend fun playerRequest(
        details: HdRezkaDetails,
        translation: HdRezkaTranslation,
        action: String,
        episode: HdRezkaEpisode? = null
    ): JSONObject {
        val body = FormBody.Builder().add("action", action)
            .add("id", details.id.toString()).add("translator_id", translation.id.toString())
        if (episode != null) {
            body.add("season", episode.season.toString()).add("episode", episode.number.toString())
        }
        val url = checkNotNull(origin.resolve("/ajax/get_cdn_series/"))
            .newBuilder().addQueryParameter("t", System.currentTimeMillis().toString()).build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", origin.toString().removeSuffix("/"))
            .header("Referer", details.title.url.toString())
            .post(body.build()).build()
        val response = try {
            JSONObject(bytes(request).toString(Charsets.UTF_8))
        } catch (_: JSONException) {
            throw IOException("HDRezka вернула неизвестный ответ плеера")
        }
        if (!response.optBoolean("success", true)) {
            if (response.premiumContent())
                throw HdRezkaPremiumRequiredException("Эта озвучка доступна только с HDRezka Premium")
            val message = Jsoup.parseBodyFragment(response.optString("message")).text().take(180)
            throw IOException(message.ifBlank { "Плеер HDRezka отклонил запрос" })
        }
        return response
    }

    private suspend fun html(url: HttpUrl, ajax: Boolean = false, loginNavigation: Boolean = false): Document {
        val request = Request.Builder().url(url).header("Accept", "text/html").apply {
            if (ajax) header("X-Requested-With", "XMLHttpRequest")
        }.build()
        return readResponse(request, loginNavigation) { body, code, redirect ->
            val document = try {
                Jsoup.parse(body.inputStream(), null, url.toString())
            } catch (error: IllegalArgumentException) {
                // Older Android ICU decoders can fail when a UTF-8 character crosses a Jsoup buffer boundary.
                if (error.message?.startsWith("Bad position") != true) throw error
                Jsoup.parse(body.toString(Charsets.UTF_8), url.toString())
            }
            HdRezkaParser.accessProblem(document)?.let { throw HdRezkaAccessException(it) }
            if (code == 401) throw HdRezkaAccessException(HdRezkaSite.LOGIN_REQUIRED)
            if (redirect != null) {
                if (!HdRezkaSite.isSameOrigin(origin, redirect)) {
                    if (HdRezkaSite.pageOrigin(redirect.toString()) != null) throw HdRezkaRedirect(redirect)
                    throw IOException("HDRezka вернула некорректный адрес перенаправления")
                }
                if (Regex("/(?:login|signin|sign-in|auth)(?:[/.]|$)", RegexOption.IGNORE_CASE)
                        .containsMatchIn(redirect.encodedPath)
                ) throw HdRezkaAccessException(HdRezkaSite.LOGIN_REQUIRED)
            }
            document
        }
    }

    private suspend fun bytes(
        request: Request,
        loginNavigation: Boolean = false,
        calls: Call.Factory = http,
        onSetCookies: ((List<String>) -> Unit)? = null
    ): ByteArray = readResponse(request, loginNavigation, calls, onSetCookies) { body, _, _ -> body }

    private suspend fun <T> readResponse(
        request: Request,
        loginNavigation: Boolean,
        calls: Call.Factory = http,
        onSetCookies: ((List<String>) -> Unit)? = null,
        parse: (ByteArray, Int, HttpUrl?) -> T
    ): T {
        if (!HdRezkaSite.isSameOrigin(origin, request.url) &&
            !(loginNavigation && request.method == "GET" && HdRezkaSite.pageOrigin(request.url.toString()) != null)
        ) throw IOException("HDRezka сменила домен")
        val sessionRequest = HdRezkaBrowserSession.userAgent?.let {
            request.newBuilder().header("User-Agent", it).build()
        } ?: request
        return calls.newCall(sessionRequest).readCancellable { response ->
            onSetCookies?.invoke(response.headers("Set-Cookie"))
            val redirect = response.header("Location")?.let(request.url::resolve)?.takeIf { response.isRedirect }
            if (loginNavigation && redirect != null) {
                if (HdRezkaSite.pageOrigin(redirect.toString()) == null) {
                    throw IOException("HDRezka вернула некорректный адрес перенаправления")
                }
                // The caller can inspect the destination with a GET. Never replay the login form.
                throw HdRezkaRedirect(redirect)
            }
            val body = response.body.readLimitedBytes(4 * 1024 * 1024) { IOException("Ответ HDRezka слишком большой") }
            // Inspect login/challenge pages before classifying a generic HTTP error.
            val result = parse(body, response.code, redirect)
            if (!response.isSuccessful) {
                val status = when {
                    response.code == 401 -> "Требуется вход"
                    response.code == 403 -> "Доступ отклонён"
                    response.isRedirect -> "Сайт перенаправляет запрос"
                    else -> "Ошибка запроса"
                }
                throw HdRezkaHttpException(response.code, "$status · HTTP " + response.code, response.header("Retry-After"))
            }
            result
        }
    }
}

internal class HdRezkaHttpException(val code: Int, message: String, val retryAfter: String? = null) : IOException(message)

internal fun searchHdRezkaMirrors(
    origins: List<HttpUrl>,
    query: String,
    onAttempt: (HttpUrl) -> Unit = {},
    health: ServerHealth? = null,
    createClient: (HttpUrl) -> HdRezkaClient = { HdRezkaClient(it) }
): Flow<Pair<HdRezkaClient, HdRezkaSearchBatch>> = flow {
    if (origins.isEmpty()) throw IOException("Добавьте домен HDRezka в настройках")
    var firstError: IOException? = null
    val failures = mutableListOf<String>()
    var quickResults: Pair<HdRezkaClient, HdRezkaSearchBatch>? = null
    for (origin in origins) {
        onAttempt(origin)
        val client = createClient(origin)
        var startedFullSearch = false
        try {
            client.search(query).collect { batch ->
                if (batch.quickSearchReason == null) {
                    startedFullSearch = true
                    emit(client to batch)
                } else if (quickResults == null) {
                    quickResults = client to batch
                }
            }
            health?.record(origin.toString(), true)
            if (startedFullSearch || quickResults == null) return@flow
        } catch (error: IOException) {
            if (startedFullSearch) throw error
            if (error is HdRezkaAccessException && error.problem == HdRezkaSite.LOGIN_REQUIRED) {
                if (quickResults == null) throw HdRezkaSearchLoginRequired(origin)
                continue
            }
            health?.record(origin.toString(), false)
            if (firstError == null) firstError = error
            failures.add(origin.host + " · " + (error.message ?: "ошибка поиска"))
        }
    }
    quickResults?.let {
        emit(it)
        return@flow
    }
    throw IOException("Поиск HDRezka недоступен на всех выбранных зеркалах\n" + failures.joinToString("\n"), firstError)
}
