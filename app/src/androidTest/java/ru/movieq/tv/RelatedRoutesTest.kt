package ru.movieq.tv

import android.content.Intent
import android.content.IntentFilter
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.ui.search.SearchController
import ru.movieq.tv.ui.state.MovieQViewModel

/** Navigation fixture. Torrent rows are injected after parsing. HDRezka uses local HTTP responses. */
class RelatedRoutesTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val remote = InstrumentationRegistry.getInstrumentation()
    private val context = remote.targetContext
    private val prefs = AppPreferences(context)
    private val modes = listOf(TorrentSource.RU_TRACKER, TorrentSource.JACRED, TorrentSource.HD_REZKA, TorrentSource.RUTOR)
    private fun field(activity: MainActivity, name: String) =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)

    private fun row(source: TorrentSource) = TorrentItem(title = "Route fixture", source = source,
        url = when (source) {
            TorrentSource.HD_REZKA -> "${prefs.hdRezkaOrigin.trimEnd('/')}/films/12-route.html"
            TorrentSource.RUTOR -> "${prefs.rutorOrigin}/torrent/898131/route"
            else -> "https://rutracker.org/forum/viewtopic.php?t=898131"
        },
        magnetUrl = if (source == TorrentSource.HD_REZKA) "" else "magnet:?xt=urn:btih:" + "6".repeat(40))

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun back() {
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("reviewShots") != "1") return
        compose.waitForIdle()
        android.os.SystemClock.sleep(650)
        val image = requireNotNull(remote.uiAutomation.takeScreenshot()) { "No screenshot for $name" }
        try {
            java.io.File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun allSixDirectionsKeepTheOriginalMode() = exerciseRoutes(viaRutor = false)

    @Test fun rutorDirectionsKeepTheOriginalMode() = exerciseRoutes(viaRutor = true)

    private fun exerciseRoutes(viaRutor: Boolean) {
        // This scenario writes recent items. Run on a disposable TV emulator only.
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("routesFixture") == "1")
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val initial = prefs.selectedSource
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previous = clientField.get(ExternalNetwork)
        val failDetails = java.util.concurrent.atomic.AtomicBoolean()
        val releaseDetails = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.encodedPath.contains("/films/") && failDetails.get()) {
                releaseDetails.await(10, java.util.concurrent.TimeUnit.SECONDS)
                throw java.net.SocketTimeoutException("Истекло время ожидания карточки")
            }
            val body = when {
                request.url.encodedPath.startsWith("/search/0/0/000/0/") -> {
                    if (request.url.pathSegments.last() == "Route fixture") """
                        <div id="index">Результатов поиска 1<table><tr class="gai">
                        <td>23 Июл 26</td><td><a href="/torrent/898131/route">Selected 1080p</a>
                        <a href="magnet:?xt=urn:btih:${"6".repeat(40)}">magnet</a></td><td>1 GB</td><td></td>
                        </tr></table></div>
                    """ else """<div id="index">Результатов поиска 0<table><tr class="backgr"><td>Название</td></tr></table></div>"""
                }
                request.url.encodedPath.contains("/films/") -> "<script>sof.tv.initCDNMoviesEvents(12, 4, {});</script>"
                request.url.encodedPath.contains("/ajax/") -> """{"url":"[720p]https://fixture.invalid/video.m3u8"}"""
                else -> """<div class="b-content__inline_item"><div class="b-content__inline_item-link">
                    <a href="/films/12-route.html">Route fixture</a></div></div>"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val targetItem = row(TorrentSource.HD_REZKA)
        val key = TorrentHistoryStore.itemKey(targetItem)
        val progress = HdRezkaProgress(context)
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is RelatedSearchActivity && stage == Stage.CREATED) {
                val model = field(activity, "viewModel") as MovieQViewModel
                val mode = model.selectedSource
                assertEquals(mode.name, activity.intent.getStringExtra("target"))
                assertEquals("Route fixture", activity.intent.getStringExtra("query"))
                model.setRuTrackerSiteCheckState(false, mode == SourceSearchMode.HD_REZKA, source = mode)
                if (mode != SourceSearchMode.HD_REZKA && mode != SourceSearchMode.RUTOR) {
                    val source = modes.single { it.label == mode.label }
                    val results = (field(activity, "searchController") as SearchController).searchResultsView
                    model.setMainContentFocusBlocked(true)
                    results.showResults("Route fixture", listOf(row(source).copy(title = "Selected 1080p")), null)
                }
            }
        }
        val external = remote.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply {
            addDataScheme("magnet")
            addCategory(Intent.CATEGORY_BROWSABLE)
        }, null, true)
        try {
            clientField.set(ExternalNetwork, client)
            progress.save(key, 18000, 100000)
            monitor.addLifecycleCallback(callback)
            for (from in modes) for (to in modes.filterNot { it == from }) {
                if ((from == TorrentSource.RUTOR || to == TorrentSource.RUTOR) != viaRutor) continue
                android.util.Log.i("RelatedRoutes", "$from -> $to")
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    val checkMainSearch = from == TorrentSource.RU_TRACKER && to == TorrentSource.RUTOR
                    val review = from == TorrentSource.JACRED && to == TorrentSource.RU_TRACKER
                    if (review) capture("feed")
                    val retry = from == TorrentSource.HD_REZKA && to == TorrentSource.JACRED
                    failDetails.set(retry)
                    val original = when (from) {
                        // Older entries have no recorded query. Only the cleaned title should be sent.
                        TorrentSource.RU_TRACKER -> row(from).copy(title = "Route fixture (2024) WEB-DL 1080p")
                        else -> row(from).copy(title = "Saved selection", searchQuery = "Route fixture")
                    }
                    scenario.onActivity {
                        if (checkMainSearch) {
                            it.onSearchQueryChanged("Main draft")
                            val model = field(it, "viewModel") as MovieQViewModel
                            model.setMainContentFocusBlocked(true)
                            val results = (field(it, "searchController") as SearchController).searchResultsView
                            results.showResults("Earlier main results", listOf(row(from).copy(title = "Earlier main row")), null)
                        }
                        it.onTorrentSelected(original)
                    }
                    val other = hasText("Искать в другом источнике")
                    waitFor(hasTestTag("title-more"))
                    if (retry) {
                        try {
                            compose.onNodeWithText("Загрузка…").assertIsDisplayed()
                            capture("loading")
                        } finally {
                            releaseDetails.countDown()
                        }
                        waitFor(hasText("Повторить"))
                        capture("error")
                        failDetails.set(false)
                        compose.onNodeWithText("Повторить").assertHeightIsAtLeast(44.dp).performClick()
                    }
                    if (from == TorrentSource.HD_REZKA) waitFor(hasTestTag("hdrezka-play"))
                    if (review) capture("card")
                    if (from == TorrentSource.HD_REZKA && to == TorrentSource.RU_TRACKER) capture("setup")
                    compose.onNodeWithTag("title-more").performSemanticsAction(SemanticsActions.RequestFocus)
                    remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                    waitFor(other)
                    compose.onNode(other).performClick()
                    if (review) capture("sources")
                    if (viaRutor) {
                        val options = modes.filterNot { it == from }
                        waitFor(hasTestTag("related-${options.first().label}") and isFocused())
                        repeat(options.indexOf(to)) { index ->
                            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                            waitFor(hasTestTag("related-${options[index + 1].label}") and isFocused())
                        }
                        compose.onNodeWithTag("related-${to.label}").assertIsFocused()
                        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                    } else compose.onNodeWithTag("related-${to.label}").performClick()
                    if (to == TorrentSource.HD_REZKA) {
                        waitFor(hasTestTag("hdrezka-poster-tile"))
                        compose.onNodeWithTag("hdrezka-poster-tile").performClick()
                        waitFor(hasTestTag("hdrezka-play") and isEnabled())
                        compose.onNodeWithTag("hdrezka-play").performClick()
                        waitFor(hasTestTag("hdrezka-resume-dialog"))
                        back()
                        waitFor(hasTestTag("hdrezka-play"))
                    } else {
                        val result = hasText("Selected 1080p", substring = true)
                        waitFor(result)
                        compose.onNode(result).performClick()
                        waitFor(hasTestTag("title-card"))
                        val hits = external.hits
                        lateinit var child: RelatedSearchActivity
                        remote.runOnMainSync {
                            child = monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<RelatedSearchActivity>().single()
                            val model = field(child, "viewModel") as MovieQViewModel
                            model.updateTorrServerSettings(model.settingsState.value.torrServer.copy(
                                addMode = ru.movieq.tv.data.settings.TorrServerAddMode.MAGNET_ONLY))
                        }
                        compose.onNodeWithText("Открыть в TorrServe").assertIsFocused()
                        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                        compose.waitUntil(10_000) { external.hits == hits + 1 }
                        // A blocking ActivityMonitor delivers no window transition. Simulate focus on return.
                        remote.runOnMainSync { child.onWindowFocusChanged(true) }
                        waitFor(hasText("Открыть в TorrServe") and isFocused())
                        back()
                        waitFor(result)
                        compose.waitUntil(10_000) {
                            compose.runOnUiThread { child.hasWindowFocus() }
                        }
                    }
                    if (to == TorrentSource.HD_REZKA) back()
                    back()
                    waitFor(other)
                    assertEquals(initial, prefs.selectedSource)
                    if (checkMainSearch) scenario.onActivity {
                        assertEquals("Main draft", (field(it, "viewModel") as MovieQViewModel).searchState.value.query)
                        assertTrue((field(it, "searchController") as SearchController).isResultsShowing())
                    }
                    back()
                    back()
                    if (checkMainSearch) waitFor(hasText("Earlier main row"))
                }
            }
        } finally {
            releaseDetails.countDown()
            monitor.removeLifecycleCallback(callback)
            remote.removeMonitor(external)
            progress.save(key, 0, 100000)
            runBlocking { modes.filterNot { it == TorrentSource.HD_REZKA }.forEach { prefs.removeTorrentAsync(row(it)) } }
            clientField.set(ExternalNetwork, previous)
        }
    }
}
