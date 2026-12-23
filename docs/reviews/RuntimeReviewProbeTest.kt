package ru.torrent.tv

import android.util.Log
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import ru.torrent.tv.data.AppPreferences
import ru.torrent.tv.data.SavedTorrent
import ru.torrent.tv.data.settings.TorrServerAddMode
import ru.torrent.tv.model.TorrentItem
import ru.torrent.tv.ui.main.MainScreenView
import ru.torrent.tv.ui.search.SearchController
import ru.torrent.tv.ui.state.RuTorrentViewModel
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Archived exploratory review for commit 89f4d8f, Android TV API 30, 1920x1080.
 * Not part of the normal test source set. To reproduce, copy into androidTest,
 * assemble its APK, then select individual methods with AndroidJUnitRunner.
 * Assertions describe expected product behavior: six original probes failed.
 * Screenshots and runner output from the review are in app/build/full-review-2026-11-20.
 * History settings are restored by the exit probe; run cleanupSyntheticQueries last.
 * The cache-mode probe prepares an existing entry without starting TorrServe.
 */
class RuntimeReviewProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun field(owner: Any, name: String): Any =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!
    private fun model(activity: MainActivity) = field(activity, "viewModel") as RuTorrentViewModel
    private fun settle() { instrumentation.waitForIdleSync(); Thread.sleep(400); instrumentation.waitForIdleSync() }
    private fun screenshot(name: String) {
        val file = java.io.File(instrumentation.targetContext.filesDir, "review-$name.png")
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    private fun startSearch(activity: MainActivity) {
        // Freeze the real WebView transport so Back/recreation are deterministic.
        val settings = field(activity, "settingsController") as ru.torrent.tv.ui.settings.SettingsController
        settings.destroyRuTrackerAvailabilityCheck()
        model(activity).setRuTrackerSiteCheckState(false, true)
        activity.onSearchRequested("Runtime review lifecycle")
    }

    @Test fun cleanupSyntheticQueries() {
        val prefs = AppPreferences(instrumentation.targetContext)
        runBlocking {
            val settings = prefs.getSearchSettingsAsync()
            val retained = prefs.getSearchHistoryAsync().filterNot {
                it == "Runtime review lifecycle" || it == "Runtime review exit marker"
            }
            prefs.clearSearchHistoryAsync()
            retained.asReversed().forEach { prefs.saveSearchQueryAsync(it) }
            assertEquals(settings, prefs.getSearchSettingsAsync())
        }
    }

    @Test fun helpOpensAndClosesWithRemote() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            for (key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_CENTER)) {
                instrumentation.sendKeyDownUpSync(key); settle()
            }
            Thread.sleep(1000)
            scenario.onActivity { activity ->
                val screen = field(activity, "mainScreenView") as MainScreenView
                val visible = screen.javaClass.getDeclaredMethod("getHelpVisible").apply { isAccessible = true }.invoke(screen)
                assertEquals("Help did not open from its remote button", true, visible)
            }
            screenshot("help-remote")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT); settle()
            repeat(4) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN) }
            settle()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); settle()
            scenario.onActivity { activity ->
                assertFalse((field(activity, "mainScreenView") as MainScreenView).closeHelpIfShowing())
            }
        }
    }

    @Test fun backDuringLoadingCancelsSearch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            scenario.onActivity(::startSearch)
            scenario.onActivity { activity ->
                val search = field(activity, "searchController") as SearchController
                search.getChallengeWebView()?.apply { stopLoading(); settings.blockNetworkLoads = true }
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            settle()
            screenshot("back-loading")
            scenario.onActivity { activity ->
                val search = field(activity, "searchController") as SearchController
                val state = model(activity).searchState.value
                Log.i("RuntimeReview", "BACK_LOADING inProgress=${state.inProgress} results=${search.isResultsShowing()} blocked=${state.mainContentFocusBlocked}")
                assertFalse("Back hid loading but did not cancel the search", state.inProgress)
            }
        }
    }

    @Test fun recreationFromSettingsRestoresUsableMainScreen() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            settle()
            scenario.onActivity { it.onSettingsRequested(); assertTrue(model(it).searchState.value.mainContentFocusBlocked) }
            scenario.recreate()
            settle()
            screenshot("recreate-settings")
            scenario.onActivity { activity ->
                val settings = field(activity, "settingsController") as ru.torrent.tv.ui.settings.SettingsController
                val state = model(activity).searchState.value
                Log.i("RuntimeReview", "RECREATE_SETTINGS blocked=${state.mainContentFocusBlocked} settings=${settings.isShowing()}")
                assertTrue("Main content remained hidden with no settings overlay", settings.isShowing() || !state.mainContentFocusBlocked)
            }
        }
    }

    @Test fun recreationDuringSearchDoesNotLeavePhantomOperation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            scenario.onActivity(::startSearch)
            scenario.recreate()
            settle()
            screenshot("recreate-search")
            scenario.onActivity { activity ->
                val search = field(activity, "searchController") as SearchController
                val state = model(activity).searchState.value
                Log.i("RuntimeReview", "RECREATE_SEARCH inProgress=${state.inProgress} results=${search.isResultsShowing()} blocked=${state.mainContentFocusBlocked}")
                assertTrue("Retained inProgress without any search controller operation or overlay", !state.inProgress || search.isResultsShowing())
            }
        }
    }

    @Test fun typedQuerySurvivesActivityRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            settle()
            scenario.onActivity { (field(it, "mainScreenView") as MainScreenView).setSearchQuery("Runtime review draft") }
            scenario.recreate()
            settle()
            scenario.onActivity { activity ->
                val screen = field(activity, "mainScreenView") as MainScreenView
                val query = screen.javaClass.getDeclaredMethod("getQuery").apply { isAccessible = true }.invoke(screen)
                Log.i("RuntimeReview", "RECREATE_QUERY preserved=${query == "Runtime review draft"}")
                assertEquals("Draft search query was lost", "Runtime review draft", query)
            }
        }
    }

    @Test fun clearHistoryOnExitActuallyClearsQueries() {
        val prefs = AppPreferences(instrumentation.targetContext)
        val originalSettings = runBlocking { prefs.getSearchSettingsAsync() }
        val originalHistory = runBlocking { prefs.getSearchHistoryAsync() }
        val marker = "Runtime review exit marker"
        try {
            runBlocking {
                prefs.saveSearchSettingsAsync(originalSettings.copy(historyEnabled = true, clearHistoryOnExit = true))
                prefs.saveSearchQueryAsync(marker)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                Thread.sleep(2000)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                Thread.sleep(150)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                settle()
            }
            val retained = runBlocking { prefs.getSearchHistoryAsync() }.contains(marker)
            Log.i("RuntimeReview", "EXIT_HISTORY markerRetained=$retained")
            assertFalse("clearHistoryOnExit enabled, but queries survived a normal Back exit", retained)
        } finally {
            runBlocking {
                prefs.clearSearchHistoryAsync()
                originalHistory.asReversed().forEach { prefs.saveSearchQueryAsync(it) }
                prefs.saveSearchSettingsAsync(originalSettings)
            }
        }
    }

    @Test fun magnetOnlyAppliesToAnAlreadyCachedTorrent() {
        val prefs = AppPreferences(instrumentation.targetContext)
        val cached = runBlocking {
            prefs.getLaunchedTorrentsAsync().firstOrNull { prefs.getSavedTorrentAsync(it) is SavedTorrent.Torrent }
        }
        assumeNotNull(cached)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            lateinit var controller: Any
            scenario.onActivity { activity ->
                val vm = model(activity)
                vm.updateTorrServerSettings(vm.settingsState.value.torrServer.copy(addMode = TorrServerAddMode.MAGNET_ONLY))
                controller = field(activity, "torrServerController")
            }
            // Invoke only preparation. Never launches TorrServe or changes cached files.
            val prepared = runBlocking {
                suspendCoroutineUninterceptedOrReturn<Pair<Any, SavedTorrent>> { continuation ->
                    controller.javaClass.getDeclaredMethod("prepareOpenRequest", TorrentItem::class.java, kotlin.coroutines.Continuation::class.java)
                        .apply { isAccessible = true }.invoke(controller, cached!!, continuation)
                }
            }
            Log.i("RuntimeReview", "CACHE_MODE requested=magnet_only actual=${prepared.second.javaClass.simpleName}")
            assertTrue("Cached file bypassed the user's magnet-only mode", prepared.second is SavedTorrent.Magnet)
        }
    }

    @Test fun cloudflareActionIsReachableWithDpad() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            scenario.onActivity { activity ->
                (field(activity, "settingsController") as ru.torrent.tv.ui.settings.SettingsController).destroyRuTrackerAvailabilityCheck()
                model(activity).setRuTrackerSiteCheckState(false, false, "Не пройден Cloudflare")
                activity.onSettingsRequested()
            }
            settle()
            for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)) {
                instrumentation.sendKeyDownUpSync(key); settle()
            }
            fun text(node: android.view.accessibility.AccessibilityNodeInfo?): String =
                if (node == null) "" else node.text?.toString().orEmpty() + (0 until node.childCount).joinToString { text(node.getChild(it)) }
            val focus = text(instrumentation.uiAutomation.rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT))
            Log.i("RuntimeReview", "CLOUDFLARE_ACTION reached=${focus.contains("Пройти проверку Cloudflare")}")
            assertTrue("D-pad skipped the separate Cloudflare action", focus.contains("Пройти проверку Cloudflare"))
        }
    }

    @Test fun visualSmokeMainSettingsHelpAndResults() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            screenshot("main")
            scenario.onActivity { it.onSettingsRequested() }
            settle()
            for (section in 0..4) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT); settle()
                screenshot("settings-$section")
                repeat(8) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN) }
                settle(); screenshot("settings-$section-bottom")
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT); settle()
                if (section < 4) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN); settle() }
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); settle()
            scenario.onActivity { activity ->
                val screen = field(activity, "mainScreenView") as MainScreenView
                screen.javaClass.getDeclaredMethod("setHelpVisible", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(screen, true)
            }
            settle(); screenshot("help")
            scenario.onActivity { (field(it, "mainScreenView") as MainScreenView).closeHelpIfShowing() }
            lateinit var results: ru.torrent.tv.ui.search.SearchResultsView
            scenario.onActivity { activity ->
                results = field(field(activity, "searchController"), "searchResultsView") as ru.torrent.tv.ui.search.SearchResultsView
                model(activity).setMainContentFocusBlocked(true)
                results.showResults("Локальная проверка интерфейса", List(30) { index ->
                    TorrentItem(title = "Тестовая раздача $index — длинное название для проверки переноса текста [WEB-DL 1080p, DUB]", url = "local:$index", seeds = "${30-index}", size = "12.5 GB")
                }, null)
            }
            settle(); screenshot("results")
            scenario.onActivity { results.showResults("Пустая выдача", emptyList(), null) }
            settle(); screenshot("empty-results")
            scenario.onActivity { results.showResults("Сетевая ошибка", emptyList(), "Не удалось загрузить страницу поиска: тестовое сообщение") }
            settle(); screenshot("error-results")
        }
    }
}
