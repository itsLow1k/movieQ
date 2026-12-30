package ru.movieq.tv

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.main.HomeScrollColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
import okio.Buffer
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle
import ru.movieq.tv.data.source.hdrezka.HdRezkaCataloguePage
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisode
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.HdRezkaFeature
import ru.movieq.tv.data.settings.HdRezkaContentSettings
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.ui.hdrezka.HdRezkaActivity
import ru.movieq.tv.ui.hdrezka.HdRezkaPosterGrid
import ru.movieq.tv.ui.hdrezka.HdRezkaResults
import ru.movieq.tv.ui.main.HdRezkaShelf
import ru.movieq.tv.ui.main.HdRezkaShelfRow
import ru.movieq.tv.ui.main.HdRezkaShelfWindow
import ru.movieq.tv.ui.main.hdRezkaShelves
import ru.movieq.tv.ui.settings.HdRezkaDomainsDialog
import ru.movieq.tv.ui.settings.HdRezkaLoginDialog
import ru.movieq.tv.ui.settings.SettingsController
import ru.movieq.tv.ui.settings.SourceWebsitePreview
import kotlinx.coroutines.flow.MutableStateFlow
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.state.SearchUiState
import ru.movieq.tv.ui.state.TorrServerUiState
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.data.source.hdrezka.HdRezkaSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaBrowserSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentialsStore
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentials
import ru.movieq.tv.data.source.hdrezka.hdRezkaLoginPrefillScript
import android.webkit.CookieManager

class HdRezkaModeUiTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as MovieQApp
    private val seed = object : ExternalResource() {
        private val keys = listOf(
            "interaction_mode", "hdrezka_origin", "hdrezka_origins", "hdrezka_hidden_origins",
            "hdrezka_hide_premium_qualities", "hdrezka_hide_premium_translations", "hdrezka_origin_manual"
        ) + HdRezkaFeature.entries.map { it.key }
        private lateinit var saved: Map<String, *>
        private var previousResults: HdRezkaResults? = null
        private val prefs get() = context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)

        override fun before() {
            previousResults = app.hdRezkaResults
            app.hdRezkaResults = null
            saved = prefs.all.filterKeys(keys::contains)
            assertTrue(prefs.edit().apply {
                keys.forEach(::remove)
                putString("interaction_mode", SourceSearchMode.HD_REZKA.name)
                putBoolean(HdRezkaFeature.WATCHING.key, false)
                putBoolean(HdRezkaFeature.POPULAR.key, false)
            }.commit())
        }

        override fun after() {
            app.hdRezkaResults = previousResults
            prefs.edit().apply {
                keys.forEach(::remove)
                saved.forEach { (key, value) ->
                    when (value) {
                        is String -> putString(key, value)
                        is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                        is Boolean -> putBoolean(key, value)
                    }
                }
            }.commit()
        }
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(seed).around(compose)

    @Test fun searchSettingsOnlyShowHistoryForHdRezka() {
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNodeWithText("Поиск и история").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Сначала показывать").assertDoesNotExist()
        compose.onNodeWithText("Результатов за один раз").assertDoesNotExist()
        compose.onNodeWithText("Источник постеров").assertDoesNotExist()
        compose.onNodeWithText("Количество недавних открытий").assertExists()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Сохранять запросы").assertIsFocused()
    }

    @Test fun returningFromRecentShowsTheEntireContinueWatchingCard() {
        val item = TorrentItem(title = "На полпути", url = "https://example.test/films/return.html",
            source = TorrentSource.HD_REZKA)
        val progress = HdRezkaProgress(context)
        val key = TorrentHistoryStore.itemKey(item)
        progress.save(key, 18_000L, 70_000L)
        val activity = compose.activity
        fun press(keyCode: Int) {
            instrumentation.sendKeyDownUpSync(keyCode)
            compose.waitForIdle()
        }
        val up = KeyEvent.KEYCODE_DPAD_UP
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        try {
            compose.runOnUiThread {
                val screen = MainScreenView(activity,
                    MutableStateFlow(AuthUiState(source = SourceSearchMode.HD_REZKA, ruTrackerSiteAvailable = true)),
                    MutableStateFlow(SearchUiState(results = listOf(item), history = listOf("Один", "Два"))),
                    MutableStateFlow(TorrServerUiState()), object : MainScreenView.Callback {
                        override fun onSettingsRequested() = Unit
                        override fun onVoiceSearchRequested() = Unit
                        override fun onSearchRequested(query: String?) = Unit
                        override fun onHistoryQuerySelected(query: String?) = Unit
                        override fun onClearHistoryRequested() = Unit
                        override fun onTorrentSelected(item: TorrentItem?) = Unit
                    })
                val height = (340 * activity.resources.displayMetrics.density).toInt()
                activity.setContentView(screen.build(), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))
                screen.onUserInteraction()
            }
            val play = compose.onNodeWithTag("continue-watching-play")
            val card = compose.onNodeWithTag("continue-watching")
            compose.waitUntil(5_000) { play.isDisplayed() }
            compose.onNodeWithTag("search-input").performSemanticsAction(SemanticsActions.RequestFocus)
            repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            press(down)
            compose.onNodeWithText("Все запросы").assertIsFocused()
            press(down)
            compose.onNode(hasText(item.title) and hasAnyAncestor(hasTestTag("main-recent-list"))).assertIsFocused()
            card.assertIsNotDisplayed()
            press(up)
            compose.onNodeWithText("Все запросы").assertIsFocused()
            press(up)
            compose.onNodeWithText("Искать").assertIsFocused()
            fun checkCard() {
                press(up)
                play.assertIsFocused()
                val row = card.fetchSemanticsNode()
                assertEquals(row.size.height.toFloat(), row.boundsInRoot.height, 1f)
                compose.onNodeWithText("00:18 / 01:10").assertIsDisplayed()
            }
            checkCard()
            press(up)
            compose.onNodeWithTag("main-library").assertIsFocused()
            press(down)
            play.assertIsFocused()
            press(down)
            compose.onNodeWithTag("search-source-selector").assertIsFocused()
            press(down)
            compose.onNodeWithTag("search-input").assertIsFocused()
            press(down)
            compose.onNodeWithText("Один").assertIsFocused()
            press(up)
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithContentDescription("Голосовой поиск").assertIsFocused()
            checkCard()
        } finally {
            progress.save(key, 0, 70_000L)
        }
    }

    @Test fun shortHomeViewportRevealsTheWholeFocusedShelfInBothDirections() {
        val origin = "https://shelf-scroll.invalid/".toHttpUrl()
        val client = HdRezkaClient(origin)
        val posters = HdRezkaPosterLoader()
        fun shelf(feature: HdRezkaFeature, id: Int) = HdRezkaShelf(feature, client, posters).apply {
            val title = HdRezkaTitle(origin.resolve("/films/$id-film.html")!!, "Film $id", "", "")
            window = HdRezkaShelfWindow(HdRezkaCataloguePage(listOf(title), hasNext = false))
        }
        val first = shelf(HdRezkaFeature.WATCHING, 1)
        val second = shelf(HdRezkaFeature.POPULAR, 2)
        val activity = compose.activity
        compose.runOnUiThread {
            activity.setContent {
                HomeScrollColumn(Modifier.height(180.dp), Arrangement.spacedBy(16.dp)) {
                    HdRezkaShelfRow(first, true, null, second.focusTarget) { _, _ -> }
                    HdRezkaShelfRow(second, true, first.focusTarget, null) { _, _ -> }
                }
            }
        }
        fun checkRow(id: Int, shelf: HdRezkaShelf) {
            compose.onNode(hasText("Film $id") and hasClickAction()).assertIsFocused()
            val row = compose.onNodeWithTag("hdrezka-shelf-${shelf.feature.catalogueFilter}").fetchSemanticsNode()
            assertTrue("Clipped row $id: ${row.boundsInRoot} / ${row.size}", row.boundsInRoot.height >= row.size.height - 1f)
        }
        compose.onNode(hasText("Film 1") and hasClickAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(2) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            checkRow(2, second)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            checkRow(1, first)
        }
    }

    @Test fun delayedHdRezkaShelfDoesNotMoveTheFocusedRow() {
        val origin = "https://shelf-focus-fixture.invalid/".toHttpUrl()
        val client = HdRezkaClient(origin)
        val posters = HdRezkaPosterLoader()
        val watching = HdRezkaShelf(HdRezkaFeature.WATCHING, client, posters)
        val popular = HdRezkaShelf(HdRezkaFeature.POPULAR, client, posters)
        fun title(id: Int, name: String) = HdRezkaTitle(origin.resolve("/films/$id-film.html")!!, name, "", "")
        val watchingTitle = title(1, "Ожидавшийся фильм")
        val secondPopular = title(3, "Второй популярный фильм")
        val activity = compose.activity
        compose.runOnUiThread {
            popular.window = HdRezkaShelfWindow(HdRezkaCataloguePage(
                listOf(title(2, "Первый популярный фильм"), secondPopular), hasNext = false))
            activity.setContent {
                Column {
                    HdRezkaShelfRow(watching, false, null, popular.focusTarget) { _, _ -> }
                    HdRezkaShelfRow(popular, false, watching.focusTarget, null) { _, _ -> }
                }
            }
        }
        compose.runOnIdle { popular.focusTarget!!.requestFocus() }
        compose.onNode(hasText("Первый популярный фильм") and hasClickAction()).assertIsFocused()
        val tile = compose.onNode(hasText(secondPopular.title) and hasClickAction())
        tile.performSemanticsAction(SemanticsActions.RequestFocus)
        val tileTop = tile.assertIsFocused().fetchSemanticsNode().positionInRoot.y
        compose.runOnIdle { watching.window = HdRezkaShelfWindow(HdRezkaCataloguePage(listOf(watchingTitle), hasNext = false)) }
        assertEquals(tileTop, tile.assertIsFocused().fetchSemanticsNode().positionInRoot.y, 1f)

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNode(hasText(watchingTitle.title) and hasClickAction()).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        tile.assertIsFocused()
    }

    @Test fun shelfCatalogueAppendsTilesOnDownAndRetries() {
        val origin = "https://shelf-pages-fixture.invalid/"
        val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val secondPageAttempts = java.util.concurrent.atomic.AtomicInteger()
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        fun card(id: Int) = """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
            <a href="/films/$id-film.html">Видео №$id</a><div>2024, Канада, драма</div></div>
            <span class="rating">${if (id == 1) "8,4" else ""}</span></div>"""
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val correctFilter = request.url.queryParameter("filter") == "popular"
            val (code, body) = when {
                !correctFilter -> 404 to ""
                request.url.encodedPath == "/" -> 200 to
                    (1..15).joinToString("", transform = ::card).plus("<a href='/page/2/?filter=popular'>2</a>")
                secondPageAttempts.incrementAndGet() == 1 -> 503 to ""
                else -> 200 to (card(16) + "<a href='/page/2/?filter=popular'>2</a>")
            }
            if (correctFilter || request.url.encodedPath.startsWith("/films/")) requests.add(request.url.encodedPath)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        val activity = compose.activity
        val row = compose.onNodeWithTag("hdrezka-popular-tiles")
        val retry = compose.onNodeWithTag("catalogue-retry")
        fun tile(id: Int) = hasText("Видео №$id") and hasClickAction()
        fun waitForFocused(id: Int) {
            compose.waitUntil(5_000) { compose.onAllNodes(tile(id) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            clientField.set(ExternalNetwork, fixture)
            compose.runOnUiThread {
                activity.setContent {
                    val shelves = hdRezkaShelves(HdRezkaContentSettings(origin, setOf(HdRezkaFeature.POPULAR)))
                    HdRezkaShelfRow(shelves.single(), true, null, null) { _, _ -> }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("hdrezka-popular-tiles").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("★ 8.4")).assertExists()
            row.performScrollToIndex(11)
            compose.onNode(tile(12)).performSemanticsAction(SemanticsActions.RequestFocus)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithTag("hdrezka-popular-more").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            waitForFocused(1)
            compose.onNode(tile(1) and hasText("Фильм · 2024") and hasText("Канада, драма")).assertIsDisplayed()
            compose.onNode(hasText("★ 8.4")).assertExists()
            compose.onNode(hasText("Без оценки")).assertDoesNotExist()
            repeat(2) { index ->
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                waitForFocused(7 + index * 6)
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("catalogue-retry").fetchSemanticsNodes().isNotEmpty() }
            retry.performSemanticsAction(SemanticsActions.RequestFocus)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) { compose.onAllNodes(tile(16)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(tile(13)).assertExists()
            assertEquals(listOf("/", "/page/2/", "/page/2/"), requests.toList())
        } finally {
            clientField.set(ExternalNetwork, previousClient)
        }
    }

    @Test fun shelvesAndCommentsRespectSettingsAndRemoteNavigation() {
        val origin = "https://discovery-fixture.invalid/"
        val synopsis = """
            Команда возвращается домой по маршруту, которого нет на карте. На рассвете капитан замечает
            у скал старый маяк. По судовому журналу его свет погас тридцать лет назад, но теперь смотритель
            снова подаёт сигналы. Моряки узнают позывные пропавшего исследовательского судна.

            Пока радист пытается установить связь с берегом, на палубе находят мокрую записку.
            На ней знакомым почерком выведены имена всех членов экипажа и время следующего прилива.
            До него остаётся меньше часа. Если команда решит зайти в бухту, придётся оставить корабль
            и продолжить путь по узкой тропе, которую скоро скроет вода.
        """.trimIndent().lines().filter(String::isNotBlank).joinToString(" ")
        val poster = Bitmap.createBitmap(240, 360, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(poster)
        canvas.drawColor(0xFF3D4770.toInt())
        val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFBC81.toInt() }
        canvas.drawCircle(156f, 128f, 68f, ink)
        ink.color = 0xFF90E1E0.toInt()
        canvas.drawRect(0f, 247f, 240f, 360f, ink)
        val picture = ByteArrayOutputStream().also { poster.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        poster.recycle()
        val artwork = PosterServices.get(context).store
        var savedArtwork = artwork.state.value
        val requests = java.util.concurrent.ConcurrentLinkedQueue<okhttp3.HttpUrl>()
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            requests.add(url)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture")
            if (url.encodedPath in listOf("/art.png", "/portrait.png")) return@addInterceptor response.body(picture.toResponseBody()).build()
            val body = when (url.encodedPath) {
                "/ajax/get_comments/" -> {
                    val first = url.queryParameter("cstart") == "1"
                    val text = if (first) "Отзыв зрителя" else "Следующий отзыв"
                    """{"success":true,"has_more":$first,"comments":"<div class='b-comment'><div class='message'><div class='text'>$text</div></div></div>"}"""
                }
                "/person/7" -> """<meta property="og:image" content="/portrait.png">"""
                "/films/23-movie.html" -> """<h1 class="b-post__title">Карточка фильма</h1>
                    <meta property="og:image" content="/art.png">
                    <span itemprop="genre">Приключения</span>
                    <span itemprop="actor"><span itemprop="name">Анна Иванова</span><img data-src="/portrait.png"></span>
                    <span itemprop="actor"><a href="/person/7">Иван Петров</a></span>
                    ${(3..12).joinToString("") { "<span itemprop='actor'>Актёр $it</span>" }}
                    <div class="b-post__description_text">$synopsis</div>
                    <script>sof.tv.initCDNMoviesEvents(23, 4, {});</script>"""
                "/ajax/get_cdn_series/" -> """{"success":true,"url":"[720p]https://discovery-fixture.invalid/video.m3u8"}"""
                else -> {
                    val title = if (url.queryParameter("filter") == "popular") "Популярный фильм" else "Актуальный фильм"
                    """<div id="dle-content"><div class="b-content__inline_item"><div class="b-content__inline_item-link">
                        <a href="/films/23-movie.html">$title</a></div>
                        <div class="b-content__inline_item-cover"><img src="/art.png"></div></div></div>"""
                }
            }
            response.body(body.toResponseBody()).build()
        }.build()
        val preferences = SearchSourcePreferences(context)
        val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
            .get(compose.activity) as MovieQViewModel
        val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
            .get(compose.activity) as SettingsController
        val monitor = instrumentation.addMonitor(HdRezkaActivity::class.java.name, null, false)
        try {
            clientField.set(ExternalNetwork, fixture)
            runBlocking { artwork.update {
                savedArtwork = it
                it.copy(provider = PosterProvider.CINEMETA, enabled = true)
            } }
            compose.runOnIdle {
                settings.destroyRuTrackerAvailabilityCheck()
                preferences.selectHdRezkaOrigin(origin)
                preferences.saveHdRezkaFeature(HdRezkaFeature.WATCHING, true)
                preferences.saveHdRezkaFeature(HdRezkaFeature.COMMENTS, false)
                model.setRuTrackerSiteCheckState(false, true)
            }
            val watching = compose.onNode(hasText("Актуальный фильм") and hasClickAction())
            compose.waitUntil(5_000) { watching.isDisplayed() }
            compose.onNodeWithTag("hdrezka-shelf-popular").assertDoesNotExist()
            assertFalse(requests.any { it.queryParameter("filter") == "popular" })

            compose.onNodeWithTag("main-settings").performClick()
            val popularSetting = compose.onNode(hasText("Популярное") and hasClickAction())
            popularSetting.performScrollTo().assertIsOff().performClick()
            popularSetting.assertIsOn()
            val commentsSetting = compose.onNode(hasText("Комментарии") and hasClickAction())
            commentsSetting.performScrollTo().assertIsOff()
            compose.onNode(hasText("Готово") and hasClickAction()).performClick()

            val popular = compose.onNode(hasText("Популярный фильм") and hasClickAction())
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Популярный фильм") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
            }
            watching.performSemanticsAction(SemanticsActions.RequestFocus)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            popular.assertIsFocused()
            captureTitleCard("hdrezka-shelves")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            val detail = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
            assertTrue(detail is HdRezkaActivity)
            compose.waitUntil(5_000) { compose.onNodeWithTag("hdrezka-catalog").isDisplayed() }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag("hdrezka-play") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            val play = compose.onNodeWithTag("hdrezka-play")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag("hdrezka-play") and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(5_000) { compose.onNodeWithTag("torrent-poster-image").isDisplayed() }
            compose.onNodeWithText("Приключения").assertIsDisplayed()
            compose.onNodeWithText("Анна Иванова").assertIsDisplayed()
            compose.onNodeWithTag("hdrezka-synopsis", useUnmergedTree = true).assertTextEquals(synopsis).assertIsDisplayed()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("hdrezka-actor-photo", useUnmergedTree = true).fetchSemanticsNodes().size == 2
            }
            assertEquals(1, requests.count { it.encodedPath == "/person/7" })
            captureTitleCard("hdrezka-film")
            compose.onNodeWithTag("hdrezka-track-picker").assertDoesNotExist()
            val parameters = compose.onNodeWithTag("hdrezka-parameters").assertTextEquals("Озвучка и качество")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            parameters.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithTag("hdrezka-tab-quality").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            parameters.assertIsFocused()
            val read = compose.onNodeWithText("Подробнее")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            read.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            compose.onNodeWithTag("hdrezka-setup-back").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            read.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithTag("title-full-description").assertTextEquals(synopsis).assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            read.assertIsFocused()
            val more = compose.onNodeWithTag("title-more")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            parameters.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            more.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithTag("hdrezka-open-comments").assertDoesNotExist()
            assertFalse(requests.any { it.encodedPath == "/ajax/get_comments/" })

            compose.runOnIdle { preferences.saveHdRezkaFeature(HdRezkaFeature.COMMENTS, true) }
            val comments = compose.onNodeWithTag("hdrezka-open-comments")
            comments.assertExists()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            more.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("hdrezka-actor-0").assertIsFocused()
            repeat(10) { index ->
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                compose.onNodeWithTag("hdrezka-actor-${index + 1}").assertIsFocused()
            }
            compose.onNodeWithTag("hdrezka-actor-10").assertIsFocused().assertIsDisplayed()
            compose.onNodeWithText("Популярный фильм", useUnmergedTree = true).assertIsDisplayed()
            captureTitleCard("hdrezka-actors")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.onNodeWithTag("hdrezka-actor-9").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            comments.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("hdrezka-actor-9").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            comments.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) { compose.onNodeWithText("Отзыв зрителя").isDisplayed() }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("hdrezka-comments-list").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("hdrezka-comments-more").assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) { compose.onNodeWithText("Следующий отзыв").isDisplayed() }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            comments.assertIsFocused()
            assertEquals(listOf("1", "2"), requests.filter { it.encodedPath == "/ajax/get_comments/" }
                .map { it.queryParameter("cstart") })
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            parameters.assertIsFocused()
            compose.onNodeWithTag("hdrezka-setup-back").performSemanticsAction(SemanticsActions.OnClick)
            val returnedToTile = hasText("Популярный фильм") and hasClickAction() and isFocused()
            compose.waitUntil(5_000) { compose.onAllNodes(returnedToTile).fetchSemanticsNodes().isNotEmpty() }

            compose.runOnIdle { preferences.saveHdRezkaFeature(HdRezkaFeature.WATCHING, false) }
            compose.onNodeWithTag("hdrezka-shelf-watching").assertDoesNotExist()
            assertEquals(1, requests.count { it.queryParameter("filter") == "watching" })
            compose.runOnIdle { model.selectSource(SourceSearchMode.JACRED, false) }
            compose.onNodeWithTag("hdrezka-shelf-watching").assertDoesNotExist()
            compose.onNodeWithTag("hdrezka-shelf-popular").assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
            clientField.set(ExternalNetwork, previousClient)
            runBlocking { artwork.update { savedArtwork } }
        }
    }

    @Test fun aVisibleWebsitePausesBackgroundRenderingChecks() {
        instrumentation.runOnMainSync { HdRezkaBrowserSession.beginVisibleBrowser() }
        try {
            assertNull(runBlocking {
                HdRezkaBrowserSession.inspectPage("https://no-background-request.invalid/".toHttpUrl())
            })
        } finally {
            instrumentation.runOnMainSync { HdRezkaBrowserSession.endVisibleBrowser() }
        }
    }

    @Test fun knownLoginRequirementReplacesSearchWithTheHdRezkaLoginAction() {
        val address = SearchSourcePreferences(context).hdRezkaOrigin
        val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
            .get(compose.activity) as SettingsController
        val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
            .get(compose.activity) as MovieQViewModel
        compose.runOnUiThread {
            settings.destroyRuTrackerAvailabilityCheck()
            model.setRuTrackerSiteCheckState(true, true, HdRezkaSite.LOGIN_REQUIRED)
        }
        compose.onNodeWithText("Проверяем подключение…").assertIsDisplayed()
        compose.onNodeWithTag("connection-action").assertDoesNotExist()
        compose.onNodeWithTag("search-input").assertDoesNotExist()

        compose.runOnUiThread { settings.requireHdRezkaLogin(address) }

        compose.onNodeWithTag("search-input").assertDoesNotExist()
        compose.onNodeWithTag("site-status").assertTextEquals("Нужен вход")
        val login = compose.onNodeWithText("Войти в HDRezka", substring = false)
        login.assertIsDisplayed().performClick()
        compose.onNodeWithText("Вход в HDRezka").assertIsDisplayed()
        compose.onNode(hasText(address) and hasAnyAncestor(hasTestTag("source-editor-window"))).assertIsDisplayed()
        compose.onNodeWithText("Назад").performClick()
        login.assertIsFocused()
        compose.onNodeWithTag("search-input").assertDoesNotExist()
    }

    @Test fun automaticDomainSelectionSkipsLoginAndKeepsManualChoice() {
        val restricted = "https://restricted-selection-fixture.invalid/"
        val public = "https://public-selection-fixture.invalid/"
        val preferences = SearchSourcePreferences(context)
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
            .get(compose.activity) as SettingsController
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val origin = HdRezkaSite.pageOrigin(request.url.toString()).toString()
            val body = when (origin) {
                restricted -> "<title>Вход на HDrezka</title><h1>Вход</h1><input type=password>"
                public -> if (request.url.encodedPath == "/search/") {
                    """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                        <a href="/films/12-film.html">Матрица</a></div></div>"""
                } else "<title>HDRezka</title>"
                else -> "Unavailable"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (origin == restricted || origin == public) 200 else 503).message("Fixture")
                .body(body.toResponseBody()).build()
        }.build()
        try {
            compose.runOnUiThread {
                clientField.set(ExternalNetwork, fixture)
                preferences.selectHdRezkaOrigin(public, manuallySelected = false)
                preferences.selectHdRezkaOrigin(restricted, manuallySelected = false)
                settings.checkRuTrackerAvailability(showToast = false, restart = true)
            }
            compose.waitUntil(10_000) { preferences.hdRezkaOrigin == public }
            compose.onNodeWithTag("site-status").assertTextEquals("Поиск доступен")
            compose.onNodeWithTag("search-input").assertIsDisplayed()

            compose.runOnUiThread {
                preferences.selectHdRezkaOrigin(restricted)
                settings.checkRuTrackerAvailability(showToast = false, restart = true)
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Нужен вход").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(restricted, preferences.hdRezkaOrigin)
            compose.onNodeWithTag("search-input").assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                settings.destroyRuTrackerAvailabilityCheck()
                clientField.set(ExternalNetwork, previousClient)
            }
        }
    }

    @Test fun loginRequiredDuringSearchReturnsToTheLoginFormWithTheQueryPreserved() {
        val address = SearchSourcePreferences(context).hdRezkaOrigin
        val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
            .get(compose.activity) as MovieQViewModel
        val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
            .get(compose.activity) as SettingsController
        val result = Instrumentation.ActivityResult(
            Activity.RESULT_OK, Intent().putExtra(HdRezkaActivity.EXTRA_LOGIN_ORIGIN, address)
        )
        val monitor = instrumentation.addMonitor(HdRezkaActivity::class.java.name, result, true)
        try {
            compose.runOnUiThread {
                settings.destroyRuTrackerAvailabilityCheck()
                model.setRuTrackerSiteCheckState(true, source = SourceSearchMode.HD_REZKA)
                compose.activity.onHistoryQuerySelected("Матрица")
            }
            compose.onNodeWithText("Проверяем подключение…").assertIsDisplayed()
            compose.onNodeWithTag("search-input").assertDoesNotExist()
            assertEquals(0, monitor.hits)

            compose.runOnUiThread {
                model.setRuTrackerSiteCheckState(false, true, source = SourceSearchMode.HD_REZKA)
            }
            compose.onNodeWithTag("search-input").assertTextContains("Матрица")
            compose.runOnUiThread {
                compose.activity.onSearchRequested("Матрица")
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Вход в HDRezka").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, monitor.hits)
            assertEquals("Матрица", model.searchState.value.query)
            compose.onNodeWithText("Назад").performClick()
            compose.onNodeWithText("Войти в HDRezka", substring = false).assertIsFocused()
            compose.runOnUiThread {
                model.setRuTrackerSiteCheckState(false, true, source = SourceSearchMode.HD_REZKA)
            }
            compose.onNodeWithTag("search-input").assertTextContains("Матрица")
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun websitePrefillHandlesQuotesAndRejectsADifferentDomain() {
        val address = "https://prefill-fixture.invalid/"
        val credentials = HdRezkaCredentials("user'@example.com", "pass';window.injected=true;//")
        val loaded = CountDownLatch(1)
        lateinit var view: android.webkit.WebView
        instrumentation.runOnMainSync {
            compose.activity.setContent {
                androidx.compose.ui.viewinterop.AndroidView(factory = { activity ->
                    android.webkit.WebView(activity).apply {
                        view = this
                        settings.javaScriptEnabled = true
                        webViewClient = object : android.webkit.WebViewClient() {
                            override fun onPageFinished(view: android.webkit.WebView, url: String) { loaded.countDown() }
                        }
                        loadDataWithBaseURL(address, """
                            <a class="login-link-popup" href="#" onclick="event.preventDefault(); document.querySelector('form').hidden = false">Вход</a>
                            <form hidden action="/login/" onsubmit="event.preventDefault(); window.submissions = (window.submissions || 0) + 1">
                            <input name="email"><input type="password"><button type="submit">Войти</button></form>
                        """.trimIndent(), "text/html", "UTF-8", null)
                    }
                }, onRelease = { it.destroy() })
            }
        }
        compose.waitForIdle()
        assertTrue(loaded.await(5, TimeUnit.SECONDS))
        fun evaluate(script: String): String {
            val done = CountDownLatch(1)
            var value = ""
            instrumentation.runOnMainSync { view.evaluateJavascript(script) { value = it; done.countDown() } }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            return value
        }
        assertEquals("opening", org.json.JSONTokener(evaluate(
            hdRezkaLoginPrefillScript(address, credentials, openLoginPopup = true)
        )).nextValue())
        assertEquals("submitted", org.json.JSONTokener(evaluate(hdRezkaLoginPrefillScript(address, credentials))).nextValue())
        assertEquals("wrong-origin", org.json.JSONTokener(evaluate(
            hdRezkaLoginPrefillScript("https://other-prefill-fixture.invalid/", HdRezkaCredentials("other", "other"))
        )).nextValue())
        val fields = org.json.JSONArray(org.json.JSONTokener(evaluate(
            "JSON.stringify([document.querySelector('[name=email]').value, document.querySelector('[type=password]').value, !!window.injected])"
        )).nextValue() as String)
        assertEquals(credentials.login, fields.getString(0))
        assertEquals(credentials.password, fields.getString(1))
        assertFalse(fields.getBoolean(2))
        assertEquals("1", evaluate("window.submissions"))
    }

    @Test fun oneClickSubmitsTheLoginFormWhenItOpensAsynchronously() = withCleanHdRezkaCredentials {
        HdRezkaCredentialsStore(context).save(HdRezkaCredentials("fixture@example.com", "fixture-password"))
        val address = "https://delayed-prefill.invalid/"
        compose.runOnUiThread {
            compose.activity.setContent { SourceWebsitePreview(address, listOf(address), onDismiss = {}) }
        }
        lateinit var browser: WebView
        onView(isAssignableFrom(WebView::class.java)).inRoot(isDialog()).check { view, _ ->
            browser = view as WebView
        }
        compose.runOnUiThread {
            browser.loadDataWithBaseURL(address, """
                <title>Login fixture</title>
                <button class="login-link-popup"
                    onclick="setTimeout(() => document.querySelector('form').hidden = false, 300)">Вход</button>
                <form hidden onsubmit="event.preventDefault(); document.title =
                    document.querySelector('[name=email]').value === 'fixture@example.com' &&
                    document.querySelector('[type=password]').value === 'fixture-password' ? 'Submitted' : 'Invalid'">
                    <input type="email" name="email"><input type="password"><button type="submit">Войти</button>
                </form>
            """.trimIndent(), "text/html", "UTF-8", address)
        }
        compose.waitUntil(5_000) {
            compose.runOnUiThread { browser.title == "Login fixture" && browser.url == address }
        }
        compose.onNodeWithTag("hdrezka-website-prefill").performClick()
        try {
            compose.waitUntil(5_000) { compose.runOnUiThread { browser.title == "Submitted" } }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError(compose.onNodeWithTag("source-website-controls").printToString(), failure)
        }
    }

    @Test fun brokenSearchPostersFallBackToTheHdRezkaTitlePage() = runBlocking {
        val origin = "https://poster-fixture.invalid/".toHttpUrl()
        val page = checkNotNull(origin.resolve("/films/12-film.html"))
        val mirrorPoster = checkNotNull(origin.resolve("/search-poster.jpg"))
        val cdnPoster = "https://cdn-fixture.invalid/search-poster.jpg".toHttpUrl()
        val image = java.io.ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
        val requested = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requested.add(request.url.toString())
            val (code, body) = when (request.url) {
                mirrorPoster -> {
                    assertEquals(page.toString(), request.header("Referer"))
                    403 to "".toResponseBody()
                }
                cdnPoster -> {
                    assertEquals(origin.toString(), request.header("Referer"))
                    assertNull(request.header("Cookie"))
                    404 to "".toResponseBody()
                }
                page -> 200 to """<meta property="og:image" content="/detail-poster.jpg">
                    <div class="b-sidecover"><img src="/search-poster.jpg"></div>
                    <div class="b-translator__item" data-translator_id="1">Оригинал</div>""".toResponseBody()
                else -> 200 to image.toResponseBody()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(body).build()
        }.build()
        val title = HdRezkaTitle(page, "Фильм", "", "", listOf(mirrorPoster, cdnPoster))
        val loader = HdRezkaPosterLoader()
        val client = HdRezkaClient(origin, http)
        val details = client.details(title)
        val poster = loader.loadForCard(title, client) { details.extraPosters }
        assertEquals(32, poster?.width)
        assertSame(poster, loader.load(title, client))
        assertEquals(
            listOf(page.toString(), mirrorPoster.toString(), cdnPoster.toString(), "${origin}detail-poster.jpg"),
            requested
        )
    }

    @Test fun rezkaPosterCdnTimeoutCanRecoverWithoutLoadingTheTitlePage() = runBlocking {
        val origin = "https://poster-fixture.invalid/".toHttpUrl()
        val cdn = "https://images.rzk.ist/uploads/film.png".toHttpUrl()
        val image = java.io.ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
        val requested = mutableListOf<okhttp3.HttpUrl>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requested.add(request.url)
            assertEquals(cdn.host, request.url.host)
            if (request.url.isHttps) throw java.net.SocketTimeoutException("HTTPS unavailable")
            assertNull(request.header("Cookie"))
            assertNull(request.header("Referer"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(image.toResponseBody()).build()
        }.build()
        val title = HdRezkaTitle(origin.resolve("/films/12-film.html")!!, "Фильм", "", "", listOf(cdn))
        val client = HdRezkaClient(origin, http)
        assertEquals(32, HdRezkaPosterLoader().load(title, client)?.width)
        assertEquals(listOf(cdn, "http://images.rzk.ist/uploads/film.png".toHttpUrl()), requested)
    }

    private fun withCleanHdRezkaCredentials(block: (SharedPreferences) -> Unit) {
        val raw = context.getSharedPreferences("hdrezka_credentials", Context.MODE_PRIVATE)
        val original = raw.all.mapValues { it.value as String }
        assertTrue(raw.edit().clear().commit())
        try {
            block(raw)
        } finally {
            assertTrue(raw.edit().clear().apply {
                original.forEach { (key, value) -> putString(key, value) }
            }.commit())
        }
    }

    @Test fun savingCredentialsPrefillsTheLoginDialogForAnyDomain() = withCleanHdRezkaCredentials { raw ->
        val store = HdRezkaCredentialsStore(context)
        val credentials = HdRezkaCredentials("fixture@example.com", "fixture-password")
        val address = mutableStateOf("https://rezka.ag/")
        compose.runOnUiThread {
            compose.activity.setContent {
                key(address.value) {
                    HdRezkaLoginDialog(address.value, onSubmitted = {}, onBrowser = {}, onDismiss = {})
                }
            }
        }
        compose.onNodeWithTag("hdrezka-login-name").performTextReplacement(credentials.login)
        val password = compose.onNodeWithTag("hdrezka-login-password")
        val save = compose.onNodeWithTag("hdrezka-login-save")
        password.performTextReplacement(credentials.password)
        password.performSemanticsAction(SemanticsActions.RequestFocus)
        password.assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        save.assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Данные сохранены для всех доменов").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(credentials, store.load())
        assertFalse(raw.all.values.single().toString().contains(credentials.password))
        compose.runOnUiThread { address.value = "https://new-credentials-fixture.invalid/" }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(credentials.login).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("hdrezka-login-password").assert(
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Password))
    }

    @Test fun loginDialogValidatesEmptyFieldsAndOffersTheWebsite() = withCleanHdRezkaCredentials {
        var websiteRequested = false
        compose.runOnUiThread {
            compose.activity.setContent {
                HdRezkaLoginDialog("https://login-fixture.invalid/", onSubmitted = {},
                    onBrowser = { websiteRequested = true }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Войти").performClick()
        compose.onNodeWithText("Введите логин и пароль").assertIsDisplayed()
        compose.onNodeWithTag("hdrezka-login-browser").performClick()
        compose.runOnIdle { assertTrue(websiteRequested) }
    }

    @Test fun loginPasswordCanBeShownAndHiddenWithTheRemote() = withCleanHdRezkaCredentials {
        val credentials = HdRezkaCredentials("fixture@example.com", "fixture-password")
        val open = mutableStateOf(true)
        compose.runOnUiThread {
            compose.activity.setContent {
                if (open.value) {
                    HdRezkaLoginDialog("https://login-fixture.invalid/", onSubmitted = {},
                        onBrowser = {}, onDismiss = { open.value = false })
                }
            }
        }
        val password = compose.onNodeWithTag("hdrezka-login-password")
        val show = compose.onNodeWithContentDescription("Показать пароль")
        val hide = compose.onNodeWithContentDescription("Скрыть пароль")
        fun renderedPassword(): String {
            val layouts = mutableListOf<TextLayoutResult>()
            password.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().layoutInput.text.text
        }
        password.performTextReplacement(credentials.password)
        val masked = "•".repeat(credentials.password.length)
        assertEquals(masked, renderedPassword())
        password.performSemanticsAction(SemanticsActions.RequestFocus)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        show.assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        hide.assertIsFocused()
        assertEquals(credentials.password, renderedPassword())
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        show.assertIsFocused()
        assertEquals(masked, renderedPassword())
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        password.assertIsFocused()

        HdRezkaCredentialsStore(context).save(credentials)
        show.performClick()
        compose.onNodeWithText("Назад").performClick()
        compose.runOnIdle { open.value = true }
        show.assertIsDisplayed()
        assertEquals(masked, renderedPassword())
    }

    @Test fun aVerifiedLoginShowsTheSuccessMessageAndKeepsSearchOpen() = withCleanHdRezkaCredentials {
        val mirror = "https://login-success-fixture.invalid/"
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
            when (request.url.encodedPath) {
                "/" -> if (request.url.host != mirror.toHttpUrl().host) {
                    response.code(302).header("Location", "${mirror}login/").body("".toResponseBody())
                } else response.code(200).body("<title>HDRezka</title>".toResponseBody())
                "/ajax/login/" -> {
                    assertEquals(mirror.toHttpUrl().host, request.url.host)
                    assertEquals("POST", request.method)
                    response.code(303).header("Location", "/login/")
                        .addHeader("Set-Cookie", "dle_user_id=fixture-user; Path=/; Max-Age=600; Secure; HttpOnly; SameSite=Lax")
                        .addHeader("Set-Cookie", "dle_password=fixture-session; Path=/; Max-Age=600; Secure; HttpOnly; SameSite=Lax")
                        .body("".toResponseBody())
                }
                "/search/" -> {
                    val authenticated = HdRezkaSession().loadForRequest(request.url)
                        .any { it.name == "dle_password" && it.value == "fixture-session" }
                    response.code(if (authenticated) 200 else 401).body(
                        """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                        <a href="/films/12-film.html">Матрица</a></div></div>""".toResponseBody()
                    )
                }
                else -> response.code(200).body(
                    "<title>Вход на HDRezka</title><h1>Вход</h1><input type=password>".toResponseBody()
                )
            }.build()
        }.build()
        val sourcePreferences = SearchSourcePreferences(context)
        val address = sourcePreferences.hdRezkaOrigin
        val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
            .get(compose.activity) as SettingsController
        try {
            clientField.set(ExternalNetwork, fixture)
            compose.runOnUiThread {
                sourcePreferences.selectHdRezkaOrigin(mirror)
                sourcePreferences.selectHdRezkaOrigin(address)
                settings.requireHdRezkaLogin(address)
            }
            compose.onNodeWithText("Войти в HDRezka", substring = false).performClick()
            compose.onNodeWithTag("hdrezka-login-name").performTextReplacement("fixture@example.com")
            compose.onNodeWithTag("hdrezka-login-password").performTextReplacement("fixture-password")
            compose.onNodeWithText("Войти", substring = false).performClick()
            compose.waitUntil(7_000) {
                compose.runOnUiThread {
                    val popup = compose.activity.window.decorView.findViewWithTag<TextView>("hdrezka-login-result")
                    popup?.isShown == true && popup.text.toString() == "Вход успешен, поиск доступен"
                }
            }
            compose.onNodeWithTag("site-status").assertTextEquals("Поиск доступен")
            compose.onNodeWithTag("search-input").assertIsDisplayed()
            compose.onNodeWithText("Вход в HDRezka").assertDoesNotExist()
            assertEquals(mirror, sourcePreferences.hdRezkaOrigin)
            assertFalse(HdRezkaSession().loadForRequest(address.toHttpUrl()).any { it.value == "fixture-session" })
        } finally {
            clientField.set(ExternalNetwork, previousClient)
            val manager = CookieManager.getInstance()
            for (name in listOf("dle_user_id", "dle_password")) {
                manager.setCookie(mirror, "$name=; Path=/; Max-Age=0; Secure")
            }
            manager.flush()
        }
    }

    @Test fun browserLoginCookiesAreSharedWithClientsAndRemainScopedToTheirDomain() {
        val origin = "https://session-fixture.invalid/".toHttpUrl()
        val manager = CookieManager.getInstance()
        val saved = CountDownLatch(1)
        instrumentation.runOnMainSync {
            manager.setCookie(origin.toString(), "hdrezka_test_auth=fixture; Path=/; Secure; HttpOnly") { saved.countDown() }
        }
        try {
            assertTrue(saved.await(5, TimeUnit.SECONDS))
            HdRezkaBrowserSession.flush()
            assertEquals("fixture", HdRezkaSession().loadForRequest(origin).single { it.name == "hdrezka_test_auth" }.value)
            assertTrue(HdRezkaSession(shareBrowserCookies = false).loadForRequest(origin).isEmpty())
            assertFalse(HdRezkaSession().loadForRequest("https://other-fixture.invalid/".toHttpUrl())
                .any { it.name == "hdrezka_test_auth" })
        } finally {
            instrumentation.runOnMainSync {
                manager.setCookie(origin.toString(), "hdrezka_test_auth=; Path=/; Max-Age=0; Secure")
            }
        }
    }

    @Test fun domainPreviewOpensWithoutSelectingTheAddressAndReturnsToTheList() {
        val address = "https://preview-fixture.invalid/"
        var selected: String? = null
        compose.runOnUiThread {
            compose.activity.setContent {
                HdRezkaDomainsDialog(
                    current = address, addresses = listOf(address),
                    auth = AuthUiState(source = SourceSearchMode.HD_REZKA, ruTrackerSiteAvailable = true,
                        ruTrackerSiteProblem = HdRezkaSite.LOGIN_REQUIRED),
                    onRetryCurrent = {}, onCheckLoginPage = {}, onSelect = { selected = it }, onDelete = {}, onDismiss = {}
                )
            }
        }
        compose.onNodeWithTag("hdrezka-domain:$address")
            .assertTextContains("Доступен · требуется авторизация", substring = true)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("delete-hdrezka-domain:$address").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("source-details-panel").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("source-website-preview").assertIsDisplayed()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("source-website-close") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag("source-website-controls").assertDoesNotExist()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("source-website-close") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("source-website-controls").assertIsDisplayed()
        compose.onNodeWithTag("source-website-back").performClick()
        compose.onNodeWithTag("source-website-preview").assertDoesNotExist()
        compose.onNodeWithTag("hdrezka-domain:$address").assertIsDisplayed()
        compose.runOnIdle { assertNull(selected) }
    }

    @Test fun websiteCursorTogglesMovesAndClicksWithTheRemote() {
        val html = """
            <title>Cursor fixture</title><button autofocus style="position:fixed;inset:0;width:100%;height:100%"
                onclick="window.clicks=(window.clicks||0)+1; document.title='Clicks: '+window.clicks">Click</button>
        """.trimIndent()
        val address = "data:text/html,${Uri.encode(html)}"
        compose.runOnUiThread {
            compose.activity.setContent { SourceWebsitePreview(address, emptyList(), onDismiss = {}) }
        }
        val panelButton = compose.onNodeWithTag("source-website-close")
        val webView = onView(isAssignableFrom(WebView::class.java)).inRoot(isDialog())
        lateinit var browser: WebView
        lateinit var cursor: View
        webView.check { view, _ ->
            browser = view as WebView
            cursor = (browser.parent as ViewGroup).getChildAt(1)
        }
        fun assertCursor(visible: Boolean) = compose.runOnIdle {
            assertEquals(if (visible) View.VISIBLE else View.INVISIBLE, cursor.visibility)
        }
        fun pressOk(hold: Boolean) {
            val now = SystemClock.uptimeMillis()
            val ok = KeyEvent.KEYCODE_DPAD_CENTER
            instrumentation.sendKeySync(KeyEvent(now, now, KeyEvent.ACTION_DOWN, ok, 0))
            if (hold) instrumentation.sendKeySync(KeyEvent(now, now + 600, KeyEvent.ACTION_DOWN, ok, 1))
            instrumentation.sendKeySync(KeyEvent(now, now + if (hold) 650 else 50, KeyEvent.ACTION_UP, ok, 0))
        }
        compose.waitUntil(5_000) { compose.runOnUiThread { browser.title == "Cursor fixture" } }
        panelButton.assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        assertCursor(false)
        pressOk(hold = true)
        assertCursor(true)
        assertEquals("Cursor fixture", compose.runOnIdle { browser.title })
        val startX = compose.runOnIdle { cursor.x }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(compose.runOnIdle { cursor.x > startX })
        pressOk(hold = false)
        compose.waitUntil(5_000) { compose.runOnUiThread { browser.title == "Clicks: 1" } }

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("source-website-close") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        assertCursor(false)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        assertCursor(true)
        pressOk(hold = true)
        assertCursor(false)
        assertEquals("Clicks: 1", compose.runOnIdle { browser.title })
        pressOk(hold = false)
        compose.waitUntil(5_000) { compose.runOnUiThread { browser.title == "Clicks: 2" } }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        panelButton.assertIsDisplayed()
    }

    @Test fun resumeResultsRestoresTheSavedCatalogueAndFocusedPoster() {
        val origin = "https://mirror.invalid/".toHttpUrl()
        val films = listOf(
            HdRezkaTitle(checkNotNull(origin.resolve("/films/1-film.html")), "Сохранённый фильм", "1999", "Фильм"),
            HdRezkaTitle(checkNotNull(origin.resolve("/series/2-series.html")), "Сохранённый сериал", "2024", "Сериал")
        )
        compose.runOnIdle {
            app.hdRezkaResults = HdRezkaResults(
                "Сохранённый запрос", films, HdRezkaClient(origin), null, 0, 0, 0, HdRezkaPosterLoader()
            )
        }
        compose.activityRule.scenario.recreate()
        val resume = compose.onNodeWithTag("resume-search-results")
        fun waitForFocus(title: String) {
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(title) and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
        }
        fun reopen() {
            resume.assertIsDisplayed().performSemanticsAction(SemanticsActions.RequestFocus)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        reopen()
        waitForFocus("Сохранённый фильм")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForFocus("Сохранённый сериал")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        reopen()
        waitForFocus("Сохранённый сериал")
        compose.onNodeWithText("Сохранённый запрос").assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("main-settings").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNode(hasText("Домены HDRezka") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("Добавить домен").performClick()
        compose.onNodeWithTag("hdrezka-domain-address").performTextReplacement("new-mirror.invalid")
        compose.onNodeWithText("Сохранить и выбрать").performClick()
        compose.waitUntil(5_000) { app.hdRezkaResults == null }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        resume.assertDoesNotExist()
    }

    @Test fun postersAndPlaceholdersAreSelectableWithTheTvRemote() {
        val titles = listOf(
            HdRezkaTitle("https://fixture.example/films/1-film.html".toHttpUrl(), "Фильм один", "1999", "Фильм"),
            HdRezkaTitle("https://fixture.example/series/2-series.html".toHttpUrl(), "Сериал два", "2024", "Сериал")
        )
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.GREEN)
        }
        val artwork = mutableStateOf(true)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        var selected: HdRezkaTitle? = null
        compose.runOnUiThread {
            compose.activity.setContent {
                val focus = remember { FocusRequester() }
                HdRezkaPosterGrid(titles, rememberLazyGridState(), 0, focus, loadPoster = {
                    requests.incrementAndGet()
                    if (it == titles[0]) bitmap else null
                }, artwork = artwork.value) { _, title -> selected = title }
                LaunchedEffect(Unit) {
                    withFrameNanos { }
                    focus.requestFocus()
                }
            }
        }
        val image = compose.onNodeWithTag("hdrezka-poster-image", useUnmergedTree = true).assertIsDisplayed()
        val bounds = image.fetchSemanticsNode().boundsInWindow
        compose.onNodeWithText("Фильм · 1999", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Сериал · 2024", useUnmergedTree = true).assertIsDisplayed()
        // Check the portrait frame above the bottom caption.
        compose.waitUntil(5_000) {
            val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                listOf(0.08f, 0.80f).all { fraction ->
                    val y = (bounds.top + bounds.height * fraction).toInt()
                    val pixel = screenshot.getPixel(bounds.center.x.toInt(), y)
                    android.graphics.Color.green(pixel) > 180 && android.graphics.Color.red(pixel) < 60 &&
                        android.graphics.Color.blue(pixel) < 60
                }
            } finally {
                screenshot.recycle()
            }
        }
        compose.onNodeWithTag("hdrezka-poster-placeholder", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Фильм один").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Сериал два").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(titles[1], selected) }
        val count = requests.get()
        compose.runOnIdle { artwork.value = false }
        compose.onNodeWithTag("hdrezka-poster-image", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("hdrezka-poster-placeholder", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Сериал два").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(titles[0], selected)
            assertEquals(count, requests.get())
        }
    }

    @Test fun catalogueFavoritesAndPlaybackAppearInSharedLibrary() {
        val origin = "https://library-fixture.invalid/".toHttpUrl()
        val url = checkNotNull(origin.resolve("/series/827-fixture.html"))
        val title = "Сериал для истории"
        val query = "Запрос для истории"
        val library = AppPreferences(context)
        val settings = runBlocking { library.getSearchSettingsAsync() }
        val item = TorrentItem(title = title, url = url.toString(), source = TorrentSource.HD_REZKA,
            searchQuery = if (settings.historyEnabled) query else "")
        val progress = HdRezkaProgress(context)
        val titleKey = TorrentHistoryStore.itemKey(item)
        val episodeKey = TorrentHistoryStore.itemKey(item.copy(episode = LibraryEpisode(4, 3)))
        val studioRequested = CountDownLatch(1)
        val releaseStudio = CountDownLatch(1)
        val client = HdRezkaClient(origin, OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val form = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            val body = when {
                request.url == url -> """
                    <script>sof.tv.initCDNSeriesEvents(827, 4, {});</script>
                    <div class="b-post__description_text">Семья переезжает в маленький город у моря.
                    Новые соседи предлагают героям вместе восстановить старый маяк.</div>
                    <span itemprop="actor">Иван Петров</span><span itemprop="actor">Анна Иванова</span>
                    <ul id="translators-list"><li data-translator_id="4">Дубляж</li>
                    <li data-translator_id="5">Студия</li><li data-translator_id="6">Оригинал</li></ul>
                """
                "action=get_episodes" in form && "translator_id=4" in form ->
                    """{"episodes":"<li class='b-simple_episode__item' data-season_id='1' data-episode_id='1'>1</li><li class='b-simple_episode__item' data-season_id='4' data-episode_id='0'>0</li>"}"""
                "action=get_episodes" in form ->
                    """{"episodes":"<li class='b-simple_episode__item' data-season_id='4' data-episode_id='3'>3</li>"}"""
                "action=get_stream" in form && "season=4&episode=3" in form && "translator_id=4" !in form -> {
                    if ("translator_id=5" in form) {
                        studioRequested.countDown()
                        releaseStudio.await(15, TimeUnit.SECONDS)
                    }
                    """{"url":"[720p]https://media-fixture.invalid/video.m3u8,[1080p]https://media-fixture.invalid/video-full.m3u8"}"""
                }
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        try {
            progress.save(episodeKey, 30_000, 100_000)
            runBlocking {
                library.removeTorrentAsync(item)
                if (!settings.showLaunchedOnMain) library.saveSearchSettingsAsync(settings.copy(showLaunchedOnMain = true))
            }
            compose.runOnIdle {
                app.hdRezkaResults = HdRezkaResults(
                    query, listOf(HdRezkaTitle(url, title, "2024", "Сериал")),
                    client, null, 0, 0, 0, HdRezkaPosterLoader()
                )
            }
            compose.activityRule.scenario.recreate()
            compose.onNodeWithTag("resume-search-results").performClick()
            val poster = compose.onNode(hasTestTag("hdrezka-poster-tile") and hasText(title))
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(title) and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            captureTitleCard("hdrezka-search-grid")
            compose.waitUntil(5_000) { runBlocking { library.getTorrentLibraryAsync().any { it.item == item && it.favorite } } }
            poster.performClick()
            val variants = hasTestTag("hdrezka-track-choice")
            fun waitForChoiceFocus(text: String) = compose.waitUntil(5_000) {
                compose.onAllNodes(variants and hasText(text) and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
            fun clickRemote(node: SemanticsNodeInteraction) {
                node.performSemanticsAction(SemanticsActions.RequestFocus)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            }
            val back = compose.onNodeWithTag("hdrezka-setup-back")
            val series = compose.onNode(variants and hasText("Серия 1"))
            compose.waitUntil(5_000) { series.isDisplayed() }
            back.performSemanticsAction(SemanticsActions.RequestFocus)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            waitForChoiceFocus("Серия 1")
            compose.onNodeWithText("Сезонов: 2 · Серий: 3").assertIsDisplayed()

            val more = compose.onNodeWithTag("title-more")
            clickRemote(more)
            clickRemote(compose.onNodeWithText("Искать в другом источнике"))
            compose.onNodeWithTag("related-RuTracker").assertIsFocused()
            compose.onNodeWithText(query).assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText("Искать в другом источнике").assertIsFocused()
            val dismissActions = hasText("Назад") and hasAnyAncestor(androidx.compose.ui.test.isDialog())
            compose.onNode(dismissActions).performSemanticsAction(SemanticsActions.OnClick)
            more.assertIsFocused()

            series.performSemanticsAction(SemanticsActions.RequestFocus)
            waitForChoiceFocus("Серия 1")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            val seasons = compose.onNodeWithTag("hdrezka-tab-seasons")
            seasons.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            waitForChoiceFocus("Сезон 1")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            waitForChoiceFocus("Сезон 4")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            waitForChoiceFocus("Серия 0")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            waitForChoiceFocus("Серия 3")
            captureTitleCard("hdrezka-series")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            val play = compose.onNodeWithTag("hdrezka-play")
            val parameters = compose.onNodeWithTag("hdrezka-parameters").assertTextEquals("Озвучка и качество")
            assertTrue(studioRequested.await(5, TimeUnit.SECONDS))
            play.assertIsNotEnabled()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            parameters.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            val audioTab = compose.onNodeWithTag("hdrezka-tab-audio")
            val qualityTab = compose.onNodeWithTag("hdrezka-tab-quality")
            audioTab.assertIsFocused()
            compose.onNode(variants and hasText("Дубляж")).assertDoesNotExist()
            clickRemote(compose.onNode(variants and hasText("Оригинал")))
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag("hdrezka-play") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            releaseStudio.countDown()
            clickRemote(qualityTab)
            val low = compose.onNode(variants and hasText("720p"))
            clickRemote(low)
            low.assertIsSelected()
            play.assertIsNotFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            parameters.assertIsFocused()
            play.assertTextContains("Смотреть", substring = true)
            compose.onNodeWithTag("hdrezka-restart").assertDoesNotExist()
            assertFalse(runBlocking { item in library.getLaunchedTorrentsAsync() })
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            play.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("hdrezka-catalog").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("hdrezka-resume-dialog").assertIsDisplayed()
            compose.onNodeWithTag("hdrezka-resume-continue").assertTextContains("00:30", substring = true).performClick()
            assertFalse(runBlocking { item in library.getLaunchedTorrentsAsync() })
            // The fixture serves no media. Notify the real playback session of readiness.
            instrumentation.runOnMainSync {
                val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                val player = monitor.getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<HdRezkaActivity>().single()
                val playback = checkNotNull(player.playback)
                playback.onReady(playback.initial)
            }
            compose.waitUntil(5_000) {
                runBlocking { library.getLaunchedTorrentsAsync().filter { it.url == item.url } == listOf(item) }
            }
            // A visible transport overlay consumes an additional Back. Wait for each level.
            for (step in 1..3) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitForIdle()
                if (compose.onNodeWithTag("hdrezka-play").isDisplayed()) break
            }
            compose.onNodeWithTag("hdrezka-play").assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(5_000) { poster.isDisplayed() }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            val recent = hasAnyAncestor(hasTestTag("main-recent-list"))
            val recentShow = hasText("HDRezka") and hasText(title) and recent
            compose.waitUntil(8_000) {
                compose.runOnUiThread { compose.activity.hasWindowFocus() } &&
                    compose.onAllNodes(recentShow).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("main-library").performClick()
            compose.onNode(hasAnyAncestor(hasTestTag("torrent-library-list")) and hasText(title)).assertIsDisplayed()
            compose.onNodeWithText("Избранное (", substring = true).performClick()
            compose.onNodeWithText("HDRezka · ★ Избранное").assertIsDisplayed()
            compose.onNodeWithText("Закрыть").performClick()
            compose.runOnIdle { compose.activity.onSourceSelected(SourceSearchMode.JACRED) }
            fun openFromLibrary(node: SemanticsNodeInteraction): Intent {
                val monitor = instrumentation.addMonitor(HdRezkaActivity::class.java.name, null, false)
                try {
                    node.performSemanticsAction(SemanticsActions.OnClick)
                    val activity = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
                    assertTrue(activity is HdRezkaActivity)
                    // Read the extras on the main thread after the activity has finished starting.
                    return compose.runOnUiThread {
                        val intent = activity.intent
                        activity.finish()
                        assertEquals(url.toString(), intent.getStringExtra("title_url"))
                        assertEquals(title, intent.getStringExtra("title_name"))
                        assertEquals(item.searchQuery, intent.getStringExtra(HdRezkaActivity.EXTRA_QUERY))
                        intent
                    }
                } finally {
                    instrumentation.removeMonitor(monitor)
                }
            }
            compose.waitUntil(5_000) { compose.onNodeWithTag("continue-watching-play").isDisplayed() }
            val continued = openFromLibrary(compose.onNodeWithTag("continue-watching-play"))
            assertTrue(continued.getBooleanExtra("continue_watching", false))
            assertEquals(4, continued.getIntExtra("continue_season", -1))
            assertEquals(3, continued.getIntExtra("continue_episode", -1))
            // Wait until the previous activity has actually relinquished its window before clicking the shelf.
            compose.waitUntil(8_000) {
                compose.runOnUiThread { compose.activity.hasWindowFocus() } &&
                    compose.onAllNodes(recentShow).fetchSemanticsNodes().isNotEmpty()
            }
            val reopened = openFromLibrary(compose.onNode(recentShow and hasClickAction()))
            assertFalse(reopened.getBooleanExtra("continue_watching", false))
            assertFalse(reopened.hasExtra("continue_season"))
            assertFalse(reopened.hasExtra("continue_episode"))
        } finally {
            releaseStudio.countDown()
            progress.save(episodeKey, 0, 100_000)
            context.getSharedPreferences("hdrezka_progress", Context.MODE_PRIVATE).edit().apply {
                listOf(".season", ".episode", ".translation", ".quality").forEach { remove(titleKey + it) }
            }.apply()
            runBlocking {
                library.removeTorrentAsync(item)
                if (!settings.showLaunchedOnMain) library.saveSearchSettingsAsync(settings)
            }
        }
    }

    @Test fun searchShowsProgressBeforeAndBetweenPages() {
        val origin = "https://search-progress-fixture.invalid/"
        val query = "Задержанный поиск"
        val allowFirstPage = CountDownLatch(1)
        val allowSecondPage = CountDownLatch(1)
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val isSearch = request.url.host == origin.toHttpUrl().host && request.url.queryParameter("q") == query
            val first = request.url.queryParameter("page") == null
            if (isSearch) {
                val release = if (first) allowFirstPage else allowSecondPage
                if (!release.await(10, TimeUnit.SECONDS)) throw java.io.IOException("Search fixture timed out")
            }
            val item = if (first) "Первый фильм" else "Второй фильм"
            val path = if (first) "/films/11-first.html" else "/films/22-second.html"
            val nextPage = if (first) "<a href='/search/?page=2'>2</a>" else ""
            val body = """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                <a href="$path">$item</a></div></div>$nextPage"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (isSearch) 200 else 503).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            SearchSourcePreferences(context).selectHdRezkaOrigin(origin)
            clientField.set(ExternalNetwork, fixture)
            val intent = Intent(context, HdRezkaActivity::class.java).putExtra(HdRezkaActivity.EXTRA_QUERY, query)
            ActivityScenario.launch<HdRezkaActivity>(intent).use {
                val progress = compose.onNodeWithTag("hdrezka-search-progress")
                progress.assertIsDisplayed()
                val initialSize = progress.fetchSemanticsNode().boundsInRoot.width
                compose.onNodeWithTag("hdrezka-poster-grid").assertDoesNotExist()
                compose.onNodeWithText("Назад").assertIsFocused()

                allowFirstPage.countDown()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Первый фильм").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Первый фильм").assertIsDisplayed()
                progress.assertIsDisplayed()
                assertTrue(progress.fetchSemanticsNode().boundsInRoot.width < initialSize)

                allowSecondPage.countDown()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Второй фильм").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Второй фильм").assertIsDisplayed()
                progress.assertDoesNotExist()
            }
        } finally {
            allowFirstPage.countDown()
            allowSecondPage.countDown()
            clientField.set(ExternalNetwork, previousClient)
        }
    }

    @Test fun firstSearchRecoversFrom503AndRemembersWorkingDomain() {
        val sources = SearchSourcePreferences(context)
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previous = clientField.get(ExternalNetwork)
        val visited = java.util.concurrent.CopyOnWriteArrayList<String>()
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.queryParameter("q") == "Проверка") visited.add(request.url.host)
            val ok = request.url.host == "working.invalid"
            val body = if (ok) """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                <a href="/films/22-film.html">Резервный фильм</a></div></div>""" else ""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (ok) 200 else 503).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
                .get(compose.activity) as SettingsController
            val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
                .get(compose.activity) as MovieQViewModel
            compose.runOnIdle {
                settings.destroyRuTrackerAvailabilityCheck()
                clientField.set(ExternalNetwork, fixture)
                sources.selectHdRezkaOrigin("https://working.invalid/", manuallySelected = false)
                sources.selectHdRezkaOrigin("https://offline.invalid/", manuallySelected = false)
                context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE).edit()
                    .putStringSet("hdrezka_hidden_origins", HdRezkaSite.presetOrigins.toSet()).apply()
                model.setRuTrackerSiteCheckState(false, true)
                compose.activity.onSearchRequested("Проверка")
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Резервный фильм").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf("offline.invalid", "working.invalid"), visited.distinct())
            assertEquals("https://working.invalid/", sources.hdRezkaOrigin)
        } finally {
            clientField.set(ExternalNetwork, previous)
        }
    }

    @Test fun failedMirrorsDisplayAnErrorInsteadOfANoMatchesMessage() {
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val fixture = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val ok = online.get() && request.url.queryParameter("q") == "Матрица"
            val body = if (ok) """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                <a href="/films/22-film.html">Фильм после повтора</a></div></div>""" else ""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (ok) 200 else 503).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            clientField.set(ExternalNetwork, fixture)
            SearchSourcePreferences(context).selectHdRezkaOrigin("https://mirror.invalid/")
            context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE).edit()
                .putStringSet("hdrezka_hidden_origins", HdRezkaSite.presetOrigins.toSet()).commit()
            val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
                .get(compose.activity) as SettingsController
            val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
                .get(compose.activity) as MovieQViewModel
            compose.runOnIdle {
                settings.destroyRuTrackerAvailabilityCheck()
                model.setRuTrackerSiteCheckState(false, true)
                compose.activity.onSearchRequested("Матрица")
            }
            val error = hasTestTag("hdrezka-status") and hasText("Поиск HDRezka недоступен", substring = true)
            compose.waitUntil(10_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(error).assertIsDisplayed()
            compose.onNodeWithTag("hdrezka-search-progress").assertDoesNotExist()
            compose.onNodeWithText("Фильмы и сериалы не найдены").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText("Повторить поиск") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
            online.set(true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Фильм после повтора").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Повторить поиск").assertDoesNotExist()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("resume-search-results").assertIsDisplayed()
        } finally {
            clientField.set(ExternalNetwork, previousClient)
        }
    }

    @Test fun premiumQualitySwitchIsReachableByRemoteAndPersists() {
        val settings = compose.onNodeWithTag("main-settings")
        val toggle = compose.onNode(hasText("Скрывать премиум-качества") and hasClickAction())
        settings.performClick()
        compose.onNodeWithText("Курсор").assertDoesNotExist()
        toggle.assertIsOff()
        compose.onNode(hasText("Домены HDRezka") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        toggle.assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        toggle.assertIsOn()
        assertTrue(SearchSourcePreferences(context).hideHdRezkaPremiumQualities)
        val voices = compose.onNode(hasText("Скрывать премиум-озвучки") and hasClickAction())
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        voices.assertIsFocused().assertIsOff()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        voices.assertIsOn()
        assertTrue(SearchSourcePreferences(context).hideHdRezkaPremiumTranslations)

        compose.onNode(hasText("Готово") and hasClickAction()).performClick()
        settings.performClick()
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        assertFalse(SearchSourcePreferences(context).hideHdRezkaPremiumQualities)
        voices.assertIsOn().performClick()
        assertFalse(SearchSourcePreferences(context).hideHdRezkaPremiumTranslations)
    }

    private fun withAvailableSearchMirror(block: () -> Unit) {
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previous = clientField.get(ExternalNetwork)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.encodedPath == "/search/") {
                """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                    <a href="/films/12-film.html">Матрица</a></div></div>"""
            } else "<title>HDRezka</title>"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            clientField.set(ExternalNetwork, client)
            block()
        } finally {
            clientField.set(ExternalNetwork, previous)
        }
    }

    @Test fun useTheSharedDomainManagerAndOpenTheNativeCatalogue() = withCleanHdRezkaCredentials {
        withAvailableSearchMirror {
            val selector = compose.onNodeWithTag("search-source-selector")
            selector.performClick()
            compose.onNodeWithTag("search-source-HD_REZKA").assertIsSelected().performClick()
            selector.assertTextEquals("Источник поиска: HDRezka")
            val checkedStatus = hasTestTag("site-status") and
                (hasText("Поиск доступен") or hasText("Недоступен") or hasText("Нужен вход") or hasText("Нужна проверка"))
            compose.waitUntil(50_000) { compose.onAllNodes(checkedStatus).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("site-status-dot").assertExists()
            compose.onNodeWithTag("main-settings").performClick()
            val domainRow = compose.onNode(hasText("Домены HDRezka") and hasClickAction())
            domainRow.performScrollTo().performClick()

            val requested = "https://hdrezkavktest.org/"
            compose.onNodeWithTag("hdrezka-domain:$requested").performScrollTo().performClick()
            domainRow.performClick()
            compose.onNodeWithText("Добавить домен").performClick()
            compose.onNodeWithTag("hdrezka-domain-address").performTextReplacement("mirror.example")
            compose.onNodeWithText("Сохранить и выбрать").performClick()
            val custom = "https://mirror.example/"
            compose.waitUntil(5_000) { SearchSourcePreferences(context).hdRezkaOrigin == custom }
            compose.onNodeWithText("Авторизация на HDRezka").performClick()
            compose.onNode(hasText(custom) and hasAnyAncestor(hasTestTag("source-editor-window"))).assertIsDisplayed()
            compose.onNodeWithTag("hdrezka-login-browser").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("source-website-close").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("source-website-close").performClick()
            compose.onNode(hasText("Готово") and hasClickAction()).performClick()
            compose.waitUntil(50_000) { compose.onAllNodes(checkedStatus).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(custom, SearchSourcePreferences(context).hdRezkaOrigin)
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("search-input").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("main-settings").performClick()
            domainRow.performClick()
            compose.onNodeWithTag("hdrezka-domain:$requested").performScrollTo().performClick()
            domainRow.assertTextContains(requested)
            domainRow.performClick()
            compose.onNodeWithTag("hdrezka-domain:$custom").performScrollTo().performClick()
            compose.onNode(hasText("Готово") and hasClickAction()).performClick()

            val search = compose.onNodeWithTag("search-input")
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("search-input").fetchSemanticsNodes().isNotEmpty() }
            val monitor = instrumentation.addMonitor(HdRezkaActivity::class.java.name, null, false)
            try {
                search.performSemanticsAction(SemanticsActions.RequestFocus)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                search.performTextReplacement("Фильм & сериал")
                search.performImeAction()
                val catalogue = instrumentation.waitForMonitorWithTimeout(monitor, 10_000)
                assertTrue(catalogue is HdRezkaActivity)
                assertEquals("Фильм & сериал", catalogue.intent.getStringExtra(HdRezkaActivity.EXTRA_QUERY))
                compose.onNodeWithTag("hdrezka-catalog").assertIsDisplayed()
                compose.onNodeWithText("Фильм & сериал").assertIsDisplayed()
                instrumentation.runOnMainSync { catalogue.finish() }
            } finally {
                instrumentation.removeMonitor(monitor)
            }
        }
    }
}
