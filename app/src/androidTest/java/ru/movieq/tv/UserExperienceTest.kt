package ru.movieq.tv

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.TorrentLibraryEntry
import ru.movieq.tv.data.LibraryFolder
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.data.TorrentStorageKind
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisode
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.main.AtvHelpDialog
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.search.SearchResultsView
import ru.movieq.tv.ui.state.*
import ru.movieq.tv.ui.theme.AppColors
import java.io.File

class UserExperienceTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var results: SearchResultsView
    private val selected = mutableListOf<TorrentItem>()
    private val favorites = mutableListOf<TorrentItem>()

    @Test fun helpTopicsAreReachableAndReadableWithTheRemote() {
        val selectedTopic = mutableIntStateOf(0)
        val visible = mutableStateOf(true)
        compose.runOnUiThread {
            compose.activity.setContentView(androidx.compose.ui.platform.ComposeView(compose.activity).apply {
                setContent {
                    if (visible.value) {
                        AtvHelpDialog(selectedTopic.intValue, { selectedTopic.intValue = it }) {
                            visible.value = false
                        }
                    }
                }
            })
        }
        fun press(key: Int) {
            instrumentation.sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        fun topic(title: String) = compose.onNode(hasText(title) and hasClickAction())
        topic("Как начать").assertIsFocused()
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        topic("Rutor").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Выберите Rutor над строкой поиска. Поиск работает без аккаунта.").assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        topic("Rutor").assertIsFocused()
        repeat(7) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        topic("Обновления movieQ").assertIsFocused().assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("movieQ проверяет новые выпуски на GitHub при запуске.", substring = true)
            .assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        topic("Данные и очистка").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        topic("Совместимость").assertIsFocused().assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("movieQ можно установить с Android 6.0", substring = true).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        topic("Совместимость").assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Справка").assertDoesNotExist()
    }

    @Test fun trailerSendsOnlyTheValidatedVideoAddress() {
        val link = "https://youtu.be/abcd1234XYZ"
        assertTrue(ru.movieq.tv.ui.main.openTrailer(link) {
            assertEquals(link, it.dataString)
            assertEquals(android.content.Intent.ACTION_VIEW, it.action)
            assertNull(it.extras)
        })
        assertFalse(ru.movieq.tv.ui.main.openTrailer(link) { throw android.content.ActivityNotFoundException() })
        assertFalse(ru.movieq.tv.ui.main.openTrailer("$link?token=private") { fail("Unexpected dispatch") })
    }

    @Test fun cardRequiresExplicitPlayAndOffersOtherSources() {
        val item = TorrentItem(title = "Дюна / Dune (2021) WEB-DL 1080p DUB")
        compose.runOnUiThread {
            compose.activity.setContentView(androidx.compose.ui.platform.ComposeView(compose.activity).apply {
                setContent { ru.movieq.tv.ui.main.TorrentCard(item, {}, {}) {
                    selected.add(item)
                } }
            })
        }
        compose.onNodeWithText("Открыть в TorrServe").assertIsFocused()
        fun press(key: Int) {
            instrumentation.sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("title-more").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithText("Искать в другом источнике").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(hasText("Дюна") and !hasAnyAncestor(hasTestTag("title-card"))).assertIsDisplayed()
        compose.onNodeWithTag("related-RuTracker").assertDoesNotExist()
        compose.onNodeWithTag("related-JacRed").assertIsDisplayed()
        val monitor = instrumentation.addMonitor(RelatedSearchActivity::class.java.name, null, true)
        try {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("related-HDRezka").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitForIdle()
            assertEquals(1, monitor.hits)
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        compose.runOnIdle { assertTrue(selected.isEmpty()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("title-more").assertIsFocused()
        compose.onNodeWithText("Открыть в TorrServe").performClick()
        compose.runOnIdle { assertEquals(listOf(item), selected) }
    }

    private fun show(items: List<TorrentItem>, limit: Int = 3) {
        compose.runOnUiThread {
            results = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(), object : SearchResultsView.Callback {
                override fun onCloseRequested() { results.dismiss() }
                override fun onCancelSearchRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) { item?.let(selected::add) }
                override fun onFavoriteRequested(item: TorrentItem) { favorites.add(item) }
            })
            results.showResults("Offline UX", items, null, maxVisibleResults = limit)
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        // Android window animations can outlive Compose idleness on the emulator.
        SystemClock.sleep(350)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.filesDir, "ux-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun assertIndicatorColor(tag: String, expectedColor: Int) {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            compose.onNodeWithTag("$tag-dot", useUnmergedTree = true).assertIsDisplayed()
            return
        }
        val expected = Color(expectedColor)
        compose.waitUntil(3_000) {
            // A native window can briefly be between surfaces during recreation.
            val pixels = try { compose.onNodeWithTag("$tag-dot", useUnmergedTree = true).captureToImage().toPixelMap() }
                catch (_: IllegalArgumentException) { return@waitUntil false }
            var found = false
            for (x in 0 until pixels.width) for (y in 0 until pixels.height) {
                val pixel = pixels[x, y]
                if (kotlin.math.abs(pixel.red - expected.red) < .02f &&
                    kotlin.math.abs(pixel.green - expected.green) < .02f &&
                    kotlin.math.abs(pixel.blue - expected.blue) < .02f) found = true
            }
            found
        }
    }

    @Test fun homeRecentCardsScrollWithTheRemoteAndOpenTheFocusedItem() {
        val items = listOf("Озеро", "Северный ветер", "После дождя", "Последний рейс", "Линия горизонта",
            "Космос", "Атлантида", "Река", "Новый день", "Тайга")
            .mapIndexed { index, title -> TorrentItem(title = title, url = "https://example.test/$index", releaseYear = 2024) }
        val search = MutableStateFlow(SearchUiState(results = items))
        compose.runOnUiThread {
            val screen = MainScreenView(compose.activity,
                MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)),
                search, MutableStateFlow(TorrServerUiState(available = true)),
                object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = Unit
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) { item?.let(selected::add) }
                })
            compose.activity.setContentView(screen.build())
            screen.onUserInteraction()
        }
        compose.onNodeWithTag("search-input").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        fun press(key: Int) {
            instrumentation.sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        shot("home-recent")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        fun card(item: TorrentItem) = compose.onNode(hasText(item.title) and hasAnyAncestor(hasTestTag("main-recent-list")))
        card(items.first()).assertIsFocused()
        for (item in items.drop(1)) {
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            card(item).assertIsFocused().assertIsDisplayed()
        }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(items.last()), selected)
        card(items.last()).assertIsFocused()

        // Re-entry should not reset a horizontally scrolled row.
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag("search-input").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        card(items.last()).assertIsFocused().assertIsDisplayed()

        val queries = listOf("Один", "Два", "Три")
        search.value = search.value.copy(history = queries)
        compose.onNodeWithText("Все запросы").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        card(items.last()).assertIsFocused().assertIsDisplayed()

        // Returning from playback refreshes history while a keyed card still owns focus.
        val reordered = listOf(items.last()) + items.dropLast(1)
        search.value = search.value.copy(results = reordered)
        compose.waitForIdle()
        card(reordered.first()).assertIsFocused().assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        for (query in queries) {
            compose.onNodeWithText(query).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            card(reordered[1]).assertIsFocused().assertIsDisplayed()
            press(KeyEvent.KEYCODE_DPAD_UP)
            compose.onNodeWithText(query).assertIsFocused()
        }
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_LEFT) }
        compose.onNodeWithText(queries.first()).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithContentDescription("Голосовой поиск").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Искать").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Все запросы").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Искать").assertIsFocused()

        // Enter from the microphone, then horizontally from a query after visiting the input.
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Все запросы").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Искать").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag("search-input").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(queries.last()).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Все запросы").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Искать").assertIsFocused()
    }

    @Test fun homeStopsCollectingWhenBackgroundedAndRestoresLatestState() {
        val auth = MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true))
        val search = MutableStateFlow(SearchUiState())
        val server = MutableStateFlow(TorrServerUiState(available = true))
        compose.runOnUiThread {
            val screen = MainScreenView(compose.activity, auth, search, server, object : MainScreenView.Callback {
                override fun onSettingsRequested() = Unit
                override fun onVoiceSearchRequested() = Unit
                override fun onSearchRequested(query: String?) = Unit
                override fun onHistoryQuerySelected(query: String?) = Unit
                override fun onClearHistoryRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) = Unit
            })
            compose.activity.setContentView(screen.build())
        }
        val counts = listOf(auth.subscriptionCount, search.subscriptionCount, server.subscriptionCount)
        compose.waitUntil(5_000) { counts.all { it.value > 0 } }
        val initial = counts.map { it.value }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        try {
            // The Compose v2 rule schedules collector cancellation on its test clock.
            compose.mainClock.advanceTimeUntil(5_000) { counts.all { it.value == 0 } }
            search.value = SearchUiState(history = listOf("После паузы"))
        } finally {
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        compose.waitUntil(5_000) { counts.map { it.value } == initial }
        compose.onNodeWithText("После паузы").assertIsDisplayed()
    }

    @Test fun sourceFocusAndContinuationFollowTheSearchRowAndLatestPlayableTorrent() {
        val jacred = TorrentItem(title = "После дождя", source = TorrentSource.JACRED,
            magnetUrl = "magnet:?xt=urn:btih:" + "a".repeat(40), releaseYear = 2024)
        val tracker = TorrentItem(title = "Северный ветер", url = "https://example.test/viewtopic.php?t=7")
        val state = MutableStateFlow(SearchUiState(results = listOf(jacred, tracker), history = listOf("Озеро", "Север")))
        compose.runOnUiThread {
            val screen = MainScreenView(compose.activity,
                MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)), state,
                MutableStateFlow(TorrServerUiState(available = true)), object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = error("Unexpected history jump")
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) { item?.let(selected::add) }
                })
            compose.activity.setContentView(screen.build())
            screen.onUserInteraction()
        }
        fun press(key: Int) {
            instrumentation.sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        val play = compose.onNodeWithTag("continue-watching-play")
        val featured = hasAnyAncestor(hasTestTag("continue-watching"))
        compose.waitUntil(5_000) { compose.onNode(hasText(jacred.title) and featured).isDisplayed() }
        compose.onNodeWithText("Через TorrServe").assertIsDisplayed()
        play.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNode(hasText(tracker.title) and featured).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNode(hasText(jacred.title) and featured).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val source = compose.onNodeWithTag("search-source-selector")
        val input = compose.onNodeWithTag("search-input")
        source.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        input.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        source.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("search-source-menu").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        source.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        input.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        source.assertIsFocused()
        val shelf = compose.onNodeWithTag("main-recent-list").fetchSemanticsNode()
        assertTrue("The recent shelf should fit on screen before scrolling", shelf.boundsInRoot.height >= shelf.size.height - 1f)
        shot("continue-torrent")
        press(KeyEvent.KEYCODE_DPAD_UP)
        play.assertIsFocused()
        state.value = state.value.copy(results = listOf(tracker, jacred))
        compose.waitUntil(5_000) { compose.onNode(hasText("‹  2 / 2  ›") and featured).isDisplayed() }
        compose.onNode(hasText(jacred.title) and featured).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.waitUntil(5_000) { compose.onNode(hasText(tracker.title) and featured).isDisplayed() }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(jacred, tracker), selected) }
    }

    @Test fun homeContinuesTheSavedEpisodeAndHidesCompletedViewing() {
        val item = TorrentItem(title = "На полпути", url = "https://example.test/series/continue-fixture.html",
            source = TorrentSource.HD_REZKA)
        val episode = item.copy(episode = LibraryEpisode(2, 4))
        val titleKey = TorrentHistoryStore.itemKey(item)
        val episodeKey = TorrentHistoryStore.itemKey(episode)
        val progress = HdRezkaProgress(compose.activity)
        progress.rememberSelection(titleKey, HdRezkaEpisode(2, 4), HdRezkaTranslation(1, "Оригинал"), "720p")
        progress.save(episodeKey, 18_000L, 70_000L)
        try {
            lateinit var screen: MainScreenView
            compose.runOnUiThread {
                screen = MainScreenView(compose.activity,
                    MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)),
                    MutableStateFlow(SearchUiState(results = listOf(item,
                        TorrentItem(title = "После дождя", url = "https://example.test/after-rain", releaseYear = 2024),
                        TorrentItem(title = "Северный ветер", url = "https://example.test/north-wind", releaseYear = 2023)
                    ))), MutableStateFlow(TorrServerUiState(available = true)),
                    object : MainScreenView.Callback {
                        override fun onSettingsRequested() = Unit
                        override fun onVoiceSearchRequested() = Unit
                        override fun onSearchRequested(query: String?) = Unit
                        override fun onHistoryQuerySelected(query: String?) = Unit
                        override fun onClearHistoryRequested() = Unit
                        override fun onTorrentSelected(item: TorrentItem?) = error("Expected direct continuation")
                        override fun onContinueWatching(item: TorrentItem) { selected.add(item) }
                    })
                compose.activity.setContentView(screen.build())
                screen.onUserInteraction()
            }
            val play = compose.onNodeWithTag("continue-watching-play")
            compose.waitUntil(5_000) { play.isDisplayed() }
            compose.onNodeWithText("HDRezka · Сезон 2 · Серия 4").assertIsDisplayed()
            compose.onNodeWithText("00:18 / 01:10").assertIsDisplayed()
            compose.onNodeWithTag("main-library").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            play.assertIsFocused()
            shot("continue-watching")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.runOnIdle { assertEquals(listOf(episode), selected) }
            progress.rememberNext(episodeKey, HdRezkaEpisode(3, 1))
            progress.save(episodeKey, 70_000L, 70_000L)
            compose.runOnUiThread { screen.refreshPlaybackProgress() }
            compose.waitUntil(5_000) { compose.onNodeWithText("Следующая серия").isDisplayed() }
            play.performClick()
            compose.runOnIdle { assertEquals(LibraryEpisode(3, 1), selected.last().episode) }
            progress.rememberNext(episodeKey, null)
            compose.runOnUiThread { screen.refreshPlaybackProgress() }
            compose.waitUntil(5_000) { !play.isDisplayed() }
            compose.onNodeWithTag("main-recent-list").assertExists()
        } finally {
            progress.save(episodeKey, 0, 70_000L)
        }
    }

    @Test fun homeStatusChangesKeepTheirColorsAndLeaveHeaderFocusInPlace() {
        val auth = MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true))
        val server = MutableStateFlow(TorrServerUiState(available = true))
        compose.runOnUiThread {
            val screen = MainScreenView(compose.activity, auth, MutableStateFlow(SearchUiState()), server,
                object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = Unit
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                })
            compose.activity.setContentView(screen.build())
            screen.onUserInteraction()
        }
        val settings = compose.onNodeWithTag("main-settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        settings.assertIsFocused()
        assertIndicatorColor("site-status", AppColors.SUCCESS)
        assertIndicatorColor("server-availability", AppColors.SUCCESS)
        compose.onNodeWithTag("site-problem").assertDoesNotExist()
        val site = compose.onNodeWithTag("site-status").fetchSemanticsNode().boundsInRoot
        val serverStatus = compose.onNodeWithTag("server-availability").fetchSemanticsNode().boundsInRoot
        assertEquals(site.top, serverStatus.top, 1f)
        assertTrue("The two status labels are adjacent", (serverStatus.left - site.right) / compose.density.density in 1f..40f)
        val panel = compose.onNodeWithTag("search-panel").fetchSemanticsNode().boundsInRoot
        assertTrue("Both connection labels belong to the search panel", panel.contains(site.center) &&
            panel.contains(serverStatus.center))
        compose.onNodeWithText("Поиск раздач").assertDoesNotExist()
        shot("home-ready")

        auth.value = auth.value.copy(ruTrackerSiteChecking = true)
        server.value = server.value.copy(testingConnection = true)
        compose.onNodeWithTag("site-status").assertTextEquals("Проверяем…")
        compose.onNodeWithTag("server-availability").assertTextEquals("Проверка TorrServer…")
        compose.onNodeWithTag("source-check-spinner").assertIsDisplayed()
        compose.onNodeWithText("Проверяем подключение…").assertIsDisplayed()
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        compose.onNodeWithTag("site-status-dot", useUnmergedTree = true).assertDoesNotExist()
        assertIndicatorColor("server-availability", AppColors.TEXT_SECONDARY)
        settings.assertIsFocused()

        auth.value = auth.value.copy(ruTrackerSiteChecking = false)
        compose.onNodeWithTag("site-status").assertTextEquals("Доступен")
        auth.value = auth.value.copy(ruTrackerSiteAvailable = false,
            ruTrackerSiteProblem = "Не пройден Cloudflare")
        server.value = server.value.copy(testingConnection = false, available = false)
        compose.onNodeWithTag("site-status").assertTextEquals("Нужна проверка")
        compose.onNodeWithTag("site-problem").assertTextEquals("Не пройден Cloudflare")
        compose.onNodeWithTag("server-recovery").assertTextEquals("TorrServer недоступен")
        compose.onNodeWithTag("server-recovery").assertIsDisplayed()
        assertIndicatorColor("site-status", AppColors.ERROR)
        assertIndicatorColor("server-availability", AppColors.ERROR)
        val problem = compose.onNodeWithTag("site-problem").fetchSemanticsNode().boundsInRoot
        val recovery = compose.onNodeWithTag("connection-action").fetchSemanticsNode().boundsInRoot
        val status = compose.onNodeWithTag("connection-status").fetchSemanticsNode().boundsInRoot
        assertTrue(status.bottom < recovery.top)
        assertTrue(problem.right < recovery.left)
        settings.assertIsFocused()
        shot("home-offline")

        auth.value = auth.value.copy(authenticated = false, ruTrackerSiteAvailable = true, ruTrackerSiteProblem = null)
        compose.onNodeWithTag("site-status").assertTextEquals("Доступен")
        assertIndicatorColor("site-status", AppColors.SUCCESS)
        compose.onNodeWithText("Войдите, чтобы искать раздачи").assertIsDisplayed()
    }

    @Test fun startupFocusMovesToSearchOnceAndResultsResumeFromTheHeader() {
        val auth = MutableStateFlow(AuthUiState())
        val search = MutableStateFlow(SearchUiState(canResumeResults = true))
        var resumed = 0
        var newSearches = 0
        val server = MutableStateFlow(TorrServerUiState(available = false))
        lateinit var screen: MainScreenView
        compose.runOnUiThread {
            screen = MainScreenView(compose.activity, auth, search, server, object : MainScreenView.Callback {
                override fun onSettingsRequested() = Unit
                override fun onVoiceSearchRequested() = Unit
                override fun onSearchRequested(query: String?) { newSearches++ }
                override fun onHistoryQuerySelected(query: String?) = Unit
                override fun onClearHistoryRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) = Unit
                override fun onResumeResultsRequested() { resumed++ }
            })
            compose.activity.setContentView(screen.build())
            screen.focusInitial()
        }
        compose.onNodeWithTag("connection-action").assertIsFocused()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteChecking = true)
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)
        compose.onNodeWithTag("search-input").assertIsFocused()
        compose.runOnUiThread { screen.onUserInteraction() }
        compose.onNodeWithTag("search-input").performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("search-source-selector").assertIsFocused().assertTextEquals("Источник поиска: RuTracker")
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("search-input").assertIsFocused()
        compose.onNodeWithTag("search-input").performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("main-settings").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithContentDescription("Голосовой поиск").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithTag("search-input").assertIsFocused()
        auth.value = auth.value.copy(ruTrackerSiteChecking = true)
        compose.waitForIdle()
        auth.value = auth.value.copy(ruTrackerSiteChecking = false)
        compose.onNodeWithTag("main-settings").assertIsFocused()
        shot("status-buttons")
        compose.onNodeWithTag("main-settings").performKeyInput {
            pressKey(Key.DirectionDown)
            repeat(2) { pressKey(Key.DirectionRight) }
            pressKey(Key.DirectionUp)
        }
        val recovery = compose.onNodeWithTag("server-recovery")
        val settings = compose.onNodeWithTag("main-settings")
        fun checkRecoveryReturn() {
            recovery.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
            settings.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            recovery.assertIsFocused().assertIsDisplayed()
        }
        checkRecoveryReturn()
        recovery.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithTag("search-source-selector").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        checkRecoveryReturn()
        recovery.performKeyInput { pressKey(Key.DirectionUp) }
        server.value = TorrServerUiState(available = true)
        recovery.assertDoesNotExist()
        settings.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("search-input").assertIsFocused()
        compose.onNodeWithTag("resume-search-results").performClick()
        compose.runOnIdle { assertEquals(1, resumed); assertEquals(0, newSearches) }
        auth.value = AuthUiState()
        compose.onNodeWithTag("connection-action").performClick()
        search.value = search.value.copy(mainContentFocusBlocked = true)
        compose.waitForIdle()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)
        search.value = search.value.copy(mainContentFocusBlocked = false)
        compose.runOnUiThread { screen.restoreFocusAfterSettings() }
        compose.onNodeWithTag("connection-action").assertDoesNotExist()
        compose.onNodeWithTag("search-input").assertIsFocused()
    }

    @Test fun showMoreAndReopeningKeepTheFocusedResult() {
        show(List(8) { TorrentItem(title = "Movie $it [DUB]", url = "local:$it", seeds = "${20-it}") })
        fun expandWithRemote() {
            val more = compose.onNodeWithText("Показать ещё", substring = true)
            more.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            more.performKeyInput { pressKey(Key.DirectionCenter) }
        }
        compose.onNodeWithText("Показано: 3 из 8").assertIsDisplayed()
        expandWithRemote()
        compose.onNodeWithText("Показано: 6 из 8").assertIsDisplayed()
        compose.onNodeWithText("Movie 3 [DUB]").assertIsFocused()
        expandWithRemote()
        compose.onNodeWithText("Найдено: 8").assertIsDisplayed()
        compose.onNodeWithText("Movie 6 [DUB]").assertIsFocused()
        compose.runOnUiThread { results.dismiss() }
        compose.waitForIdle()
        compose.runOnUiThread { assertTrue(results.reopenResults()) }
        compose.onNodeWithText("Movie 6 [DUB]").assertIsDisplayed().assertIsFocused()
        shot("resumed-results")
    }

    @Test fun longHistoryKeepsSearchVisibleAndAllQueriesRemainAccessible() {
        val queries = List(10) { if (it == 0) "Дюна" else "Query $it with a very long release name ".repeat(4) + "1080p" }
        val items = List(10) { TorrentItem(title = "Recent torrent $it with a long release title [WEBRip 1080p]",
            url = if (it % 2 == 0) "" else "local:$it", downloadUrl = "local:download:$it") }
        val state = MutableStateFlow(SearchUiState(history = queries, results = items))
        val opened = mutableListOf<TorrentItem>()
        val searched = mutableListOf<String?>()
        compose.runOnUiThread {
            val screen = MainScreenView(compose.activity,
                MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)), state,
                MutableStateFlow(TorrServerUiState(available = true)), object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) { searched.add(query) }
                    override fun onRemoveHistoryQuery(query: String) {
                        state.value = state.value.copy(history = state.value.history - query)
                    }
                    override fun onClearHistoryRequested() { state.value = state.value.copy(history = emptyList()) }
                    override fun onTorrentSelected(item: TorrentItem?) { item?.let(opened::add) }
                })
            screen.onUserInteraction()
            compose.activity.setContentView(screen.build())
        }
        compose.onNodeWithTag("site-status").assertIsDisplayed()
        compose.onNodeWithText(queries[3]).assertDoesNotExist()
        val shortPreview = compose.onNodeWithText(queries[0]).fetchSemanticsNode().boundsInRoot
        val longPreview = compose.onNodeWithText(queries[1]).fetchSemanticsNode().boundsInRoot
        val moreButton = compose.onNodeWithText("Все запросы").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Short queries should fit their text instead of stretching", shortPreview.width < longPreview.width / 2)
        assertTrue("Long queries should leave room for All queries", longPreview.right < moreButton.left)
        compose.onNodeWithText(items[9].title).assertDoesNotExist()
        compose.onNode(hasText(items[0].title) and hasAnyAncestor(hasTestTag("main-recent-list")))
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        repeat(9) { compose.onNodeWithTag("main-recent-list").performKeyInput { pressKey(Key.DirectionRight) } }
        compose.onNodeWithText(items[9].title).assertIsDisplayed().assertIsFocused()
        compose.waitUntil(5_000) {
            val item = compose.onNodeWithText(items[9].title).fetchSemanticsNode()
            val viewport = compose.onNodeWithTag("main-recent-list").fetchSemanticsNode().boundsInRoot
            item.positionInRoot.y >= viewport.top - 1f &&
                item.positionInRoot.y + item.size.height <= viewport.bottom + 1f
        }
        compose.onNodeWithTag("search-input").assertIsDisplayed()
        compose.onNodeWithTag("main-library").assertIsDisplayed()
        shot("main-simplified-long-history")
        compose.onNodeWithText(items[9].title).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(listOf(items[9]), opened) }
        compose.onNodeWithText("Все запросы").performClick()
        val inHistory = hasAnyAncestor(hasTestTag("query-history-list"))
        val shortRow = compose.onNode(hasText(queries[0]) and inHistory).fetchSemanticsNode().boundsInRoot
        val longRow = compose.onNode(hasText(queries[1]) and inHistory).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val historyBounds = compose.onNodeWithTag("query-history-list").fetchSemanticsNode().boundsInRoot
        assertTrue("Short queries should stay compact in the full history", shortRow.width < longRow.width / 2)
        assertTrue("Long queries should fit the history window", longRow.left >= historyBounds.left && longRow.right <= historyBounds.right)
        shot("all-queries-compact")
        compose.onNodeWithTag("query-history-list").performScrollToIndex(9)
        compose.onNodeWithText(queries[9]).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(queries[9]), searched) }
        compose.onNodeWithText("Все запросы").performClick()
        compose.onAllNodesWithText("Удалить").onFirst().performClick()
        compose.onNode(hasText(queries[0]) and inHistory).assertDoesNotExist()
        compose.onNode(hasText(queries[1]) and inHistory).assertIsDisplayed()
        compose.onNodeWithText("Очистить историю").performClick()
        compose.onNodeWithText("Удалить все запросы").performClick()
        compose.onNodeWithText("Запросов пока нет").assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithTag("search-input").assertIsFocused().assertIsDisplayed()
    }

    @Test fun filtersCanBeCombinedResetAndRestoredAfterClosingTheList() {
        show(listOf(
            TorrentItem(title = "Movie A 720p [DUB]", url = "local:a", size = "1 GB", seeds = "30"),
            TorrentItem(title = "Movie B 1080p [DUB]", url = "local:b", size = "19 GB", seeds = "20"),
            TorrentItem(title = "Movie C 1080p [DUB]", url = "local:c", size = "21 GB", seeds = "10"),
            TorrentItem(title = "Movie D 1080p [DUB]", url = "local:d", size = "1 GB", seeds = "0")))
        compose.onNodeWithText("Фильтры").performClick()
        compose.onNodeWithText("1080p").performClick()
        compose.onNodeWithText("До 20 ГБ").performClick()
        compose.onNodeWithText("Скрывать без раздающих", substring = true).performClick()
        compose.onNodeWithText("Подходит раздач: 1").assertIsDisplayed()
        shot("filters")
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Фильтры: 3").assertIsFocused()
        compose.onNodeWithText("Найдено: 1").assertIsDisplayed()
        compose.runOnUiThread { results.dismiss() }
        compose.waitForIdle()
        compose.runOnUiThread { results.reopenResults() }
        compose.onNodeWithText("Фильтры: 3").assertIsDisplayed()
        compose.onNodeWithText("Movie B 1080p [DUB]").assertIsFocused()
        compose.onNodeWithText("Фильтры: 3").performClick()
        compose.onNodeWithText("Сбросить фильтры").performClick()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Показано: 3 из 4").assertIsDisplayed()
    }

    @Test fun heldConfirmAndMenuChangeFavoritesWithoutOpeningTheTorrent() {
        val item = TorrentItem(title = "Favorite test", url = "local:favorite")
        val result = item.copy(searchQuery = "Offline UX")
        show(listOf(item))
        compose.onNodeWithText(item.title).assertIsFocused()
        val start = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(start, start, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        instrumentation.sendKeySync(KeyEvent(start, start + 600, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
        instrumentation.sendKeySync(KeyEvent(start, start + 700, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 2))
        instrumentation.sendKeySync(KeyEvent(start, start + 750, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        compose.runOnIdle { assertEquals(listOf(result), favorites); assertTrue(selected.isEmpty()) }
        compose.onNodeWithText(item.title).performKeyInput { pressKey(Key.Menu) }
        compose.runOnIdle { assertEquals(listOf(result, result), favorites); assertTrue(selected.isEmpty()) }
        compose.onNodeWithText(item.title).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(listOf(result), selected) }
    }

    @Test fun libraryShowsOlderEntriesAndSupportsPinningAndConfirmedRemovalOffline() {
        val folder = LibraryFolder("fixture", "Семейное кино")
        val entries = List(12) { index ->
            val item = TorrentItem(title = "History $index", url = "local:$index",
                source = if (index == 1) TorrentSource.JACRED else TorrentSource.RU_TRACKER,
                genres = if (index in 1..2) "Комедия" else "", releaseYear = 2000 + index)
            TorrentLibraryEntry("$index", item, false, TorrentStorageKind.FILE,
                watchStatus = WatchStatus.WATCHING.takeIf { index in 1..2 },
                folderIds = if (index == 2) setOf(folder.id) else emptySet())
        }
        val search = MutableStateFlow(SearchUiState(results = entries.take(2).map { it.item }, library = entries,
            libraryFolders = listOf(folder)))
        var removed: TorrentItem? = null
        lateinit var screen: MainScreenView
        compose.runOnUiThread {
            screen = MainScreenView(compose.activity, MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = false)), search,
                MutableStateFlow(TorrServerUiState(available = false)), object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = Unit
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                    override fun onTorrentFavoriteRequested(item: TorrentItem) {
                        search.value = search.value.copy(library = search.value.library.map { if (it.item == item) it.copy(favorite = !it.favorite) else it })
                    }
                    override fun onTorrentRemovalRequested(item: TorrentItem) {
                        removed = item; search.value = search.value.copy(library = search.value.library.filterNot { it.item == item })
                    }
                })
            compose.activity.setContentView(screen.build())
        }
        compose.onNodeWithTag("server-recovery").assertTextEquals("TorrServer недоступен")
        compose.onNodeWithTag("main-library").assertIsEnabled().performClick()
        val libraryList = hasAnyAncestor(hasTestTag("torrent-library-list"))
        compose.onNode(hasText("JacRed · 2001 · Смотрю") and libraryList).assertExists()
        val open = compose.onNode(hasText("Открыть") and isFocused())
        val firstEntry = compose.onNode(hasText("History 0") and libraryList)
        shot("library-main")
        firstEntry.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Папки").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Все (12)").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        firstEntry.assertDoesNotExist()
        compose.onNodeWithText("Избранное (0)").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Смотрю (2)").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Избранное (0)").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        firstEntry.assertIsDisplayed()
        compose.onNodeWithText("Все (12)").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Папки").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Жанры").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        firstEntry.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        open.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(hasText("В избранное") and isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Избранное (1)").performClick()
        compose.onNode(hasText("History 0") and libraryList).assertIsDisplayed()
        compose.onNodeWithText("RuTracker · Файл сохранён · ★ Избранное").assertIsDisplayed()
        shot("favorites")
        compose.onNodeWithText("Открыть").performClick()
        compose.runOnUiThread { assertTrue(screen.restoreLibraryIfNeeded()) }
        compose.onNodeWithText("Избранное (1)", substring = true).assertIsSelected()
        compose.onNode(hasText("History 0") and libraryList).assertIsDisplayed()
        compose.onNodeWithText("Удалить").performClick()
        compose.onNodeWithText("Оставить").assertIsFocused().performKeyInput { pressKey(Key.Back) }
        compose.onNodeWithText("Закрыть").assertIsDisplayed()
        compose.runOnIdle { assertNull(removed) }
        compose.onNodeWithText("Удалить").performClick()
        compose.onNodeWithText("Оставить").assertIsFocused().performClick()
        compose.runOnIdle { assertNull(removed) }
        compose.onNodeWithText("Все (12)").performClick()
        compose.onNodeWithTag("torrent-library-list").performScrollToIndex(11)
        compose.onNode(hasText("History 11") and libraryList)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Удалить").performClick()
        compose.onNodeWithText("Удалить торрент").performClick()
        compose.runOnIdle { assertEquals(entries[11].item, removed) }
        compose.onNodeWithText("Все (11)", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Смотрю (2)").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Смотрю (2)").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Сортировка").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Смотрю (2)").assertIsFocused().performClick()
        firstEntry.assertDoesNotExist()
        compose.onNodeWithText("Жанры").performClick()
        compose.onNodeWithText("Комедия").performClick()
        compose.onNodeWithText("Сортировка").performClick()
        compose.onNodeWithText("По году, сначала новые").performClick()
        val newer = compose.onNode(hasText("History 2") and libraryList)
        val older = compose.onNode(hasText("History 1") and libraryList)
        assertTrue(newer.getUnclippedBoundsInRoot().top < older.getUnclippedBoundsInRoot().top)
        compose.onNodeWithText("Папки").performClick()
        compose.onNodeWithText(folder.name).performClick()
        newer.assertIsDisplayed()
        older.assertDoesNotExist()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithTag("main-library").assertIsFocused()
        compose.onNodeWithTag("search-input").assertDoesNotExist()
    }
}
