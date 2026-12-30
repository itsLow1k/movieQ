package ru.movieq.tv

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.search.SearchController
import ru.movieq.tv.ui.settings.SettingsController
import ru.movieq.tv.ui.state.MovieQViewModel

class RutorMirrorOperationsTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun changingMirrorCancelsSearchAndAvailabilityCheckForThePreviousAddress() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("routesFixture") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sources = SearchSourcePreferences(context)
        val preferences = AppPreferences(context)
        val initialSource = preferences.selectedSource
        val initialMirror = sources.rutorOrigin
        val clientField = ExternalNetwork::class.java.getDeclaredField("overrideClient").apply { isAccessible = true }
        val previousClient = clientField.get(ExternalNetwork)
        val blockOld = AtomicBoolean()
        val rejectSearch = AtomicBoolean()
        val oldCalls = CountDownLatch(2)
        val cancelled = CountDownLatch(2)
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.host == "rutor.info") cancelled.countDown()
            }
        }).addInterceptor { chain ->
            val request = chain.request()
            val old = request.url.host == "rutor.info" && blockOld.get()
            if (old) {
                oldCalls.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            val body = if (old) "<html>Late response</html>" else
                """<div id="index">Результатов поиска 0<table><tr class="backgr"><td>Название</td></tr></table></div>"""
            val status = if (rejectSearch.get() && request.url.host == "rutor.is" &&
                !request.url.encodedPath.contains("zzmovieqprobe")) 503 else 200
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body(body.toResponseBody()).build()
        }.build()
        try {
            sources.selectRutorOrigin("rutor.info")
            preferences.saveSelectedSource(SourceSearchMode.RUTOR)
            clientField.set(ExternalNetwork, client)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: MovieQViewModel
                lateinit var search: SearchController
                lateinit var settings: SettingsController
                scenario.onActivity {
                    model = field(it, "viewModel") as MovieQViewModel
                    search = field(it, "searchController") as SearchController
                    settings = field(it, "settingsController") as SettingsController
                }
                compose.waitUntil(10_000) { model.authState.value.ruTrackerSiteAvailable == true }
                blockOld.set(true)
                scenario.onActivity { it.onSearchRequested("Задержанный ответ") }
                // Start a second request to the old mirror after the search has acquired its address.
                compose.waitUntil(5_000) { oldCalls.count == 1L }
                scenario.onActivity { settings.checkRuTrackerAvailability(showToast = false, restart = true) }
                assertTrue(oldCalls.await(5, TimeUnit.SECONDS))
                scenario.onActivity { sources.selectRutorOrigin("rutor.is") }
                assertTrue(cancelled.await(5, TimeUnit.SECONDS))
                release.countDown()
                compose.waitUntil(10_000) { model.authState.value.ruTrackerSiteAvailable == true }
                scenario.onActivity {
                    assertFalse(search.isResultsShowing())
                    assertFalse(model.searchState.value.inProgress)
                    assertNull(model.authState.value.ruTrackerSiteProblem)
                }
                scenario.recreate()
                scenario.onActivity {
                    model = field(it, "viewModel") as MovieQViewModel
                    search = field(it, "searchController") as SearchController
                    assertEquals(SourceSearchMode.RUTOR, model.selectedSource)
                    assertEquals("https://rutor.is", SearchSourcePreferences(it).rutorOrigin)
                }
                compose.waitUntil(10_000) { model.authState.value.ruTrackerSearchAvailable }
                // A failed search on the newly selected host should switch back without dismissing its own results.
                blockOld.set(false)
                rejectSearch.set(true)
                scenario.onActivity { it.onSearchRequested("Резерв") }
                compose.waitUntil(10_000) {
                    sources.rutorOrigin == "https://rutor.info" && !model.searchState.value.inProgress
                }
                scenario.onActivity { assertTrue(search.isResultsShowing()) }
                scenario.recreate()
                scenario.onActivity {
                    assertEquals(SourceSearchMode.RUTOR, (field(it, "viewModel") as MovieQViewModel).selectedSource)
                    assertEquals("https://rutor.info", SearchSourcePreferences(it).rutorOrigin)
                }
            }
        } finally {
            release.countDown()
            ru.movieq.tv.data.network.ServerHealth.rutor.record("https://rutor.is", true)
            clientField.set(ExternalNetwork, previousClient)
            sources.selectRutorOrigin(initialMirror)
            preferences.saveSelectedSource(initialSource)
        }
    }

    private fun field(activity: MainActivity, name: String) =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
}
