package ru.movieq.tv

import android.view.KeyEvent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import ru.movieq.tv.ui.auth.AuthWebViewController
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Before
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.search.SearchController
import ru.movieq.tv.ui.settings.SettingsController
import ru.movieq.tv.ui.state.MovieQViewModel

class ActivityRecoveryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun field(owner: Any, name: String): Any = owner.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(owner)!!
    private fun model(activity: MainActivity) = field(activity, "viewModel") as MovieQViewModel
    private fun search(activity: MainActivity) = field(activity, "searchController") as SearchController
    @Test fun sessionProbeChallengeOpensInTheLoginWebViewOnce() {
        val prefs = instrumentation.targetContext.getSharedPreferences("rutracker_site", android.content.Context.MODE_PRIVATE)
        val oldHost = prefs.getString("host", null)
        val host = "session-probe.invalid"
        val origin = "https://$host"
        val cookies = CookieManager.getInstance()
        val prompts = java.util.concurrent.atomic.AtomicInteger()
        try {
            check(prefs.edit().putString("host", host).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var state: MovieQViewModel
                scenario.onActivity {
                    state = model(it)
                    (field(it, "settingsController") as SettingsController).destroyRuTrackerAvailabilityCheck()
                }
                runBlocking { state.awaitAuthRestore() }
                cookies.setCookie(origin, "bb_session=fixture; Path=/; Secure")
                lateinit var view: WebView
                scenario.onActivity {
                    it.onRuTrackerChallengeRequested()
                    view = checkNotNull((field(it, "authController") as AuthWebViewController).getWebView())
                    view.webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                            val body = when {
                                request.url.toString() == "$origin/forum/login.php" ->
                                    "<title>Signed in</title><a href='login.php?logout'>Logout</a>"
                                request.url.toString() == origin + RuTrackerPagePolicy.SESSION_PROBE_PATH -> {
                                    if (request.isForMainFrame) prompts.incrementAndGet()
                                    "<title>Verification</title><div id='challenge-stage'></div>"
                                }
                                else -> ""
                            }
                            return WebResourceResponse("text/html", "UTF-8", body.byteInputStream())
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.runOnUiThread { view.title == "Verification" && view.isShown } }
                Thread.sleep(1_200)
                assertEquals(1, prompts.get())
            }
        } finally {
            cookies.setCookie(origin, "bb_session=; Path=/; Secure; Max-Age=0")
            check(prefs.edit().putString("host", oldHost).commit())
        }
    }

    private fun settle() { instrumentation.waitForIdleSync(); Thread.sleep(300); instrumentation.waitForIdleSync() }
    private val proxy = ExternalNetwork::class.java.getDeclaredField("webViewReady").apply { isAccessible = true }
    private val pendingProxy = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var previousProxy: Any? = null
    private val sourcePrefs get() = instrumentation.targetContext
        .getSharedPreferences("rutracker_site", android.content.Context.MODE_PRIVATE)
    private var previousMode: String? = null

    @Before fun selectRuTracker() {
        // These scenarios suspend a RuTracker WebView navigation, regardless of the previous test's source.
        previousMode = sourcePrefs.getString("interaction_mode", null)
        check(sourcePrefs.edit().putString("interaction_mode", SourceSearchMode.HTML.name).commit())
    }

    @org.junit.After fun restoreProxyAndSource() {
        previousProxy?.let { proxy.set(ExternalNetwork, it) }
        pendingProxy.cancel()
        check(sourcePrefs.edit().putString("interaction_mode", previousMode).commit())
    }

    private fun startSearch(activity: MainActivity) {
        (field(activity, "settingsController") as SettingsController).destroyRuTrackerAvailabilityCheck()
        // Stop at the real pre-navigation await. No cookies are written and no search reaches a server.
        if (previousProxy == null) previousProxy = proxy.get(ExternalNetwork)
        proxy.set(ExternalNetwork, pendingProxy)
        model(activity).updateAuth(SessionRepository.SessionData(cookies = "bb_session=test"))
        model(activity).setRuTrackerSiteCheckState(false, true)
        activity.onSearchRequested(TEST_QUERY)
        assertTrue(model(activity).searchState.value.inProgress)
    }

    @Test fun backCancelsLoadingAndAllowsAnotherSearch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            scenario.onActivity(::startSearch)
            settle()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            settle()
            scenario.onActivity {
                assertFalse(model(it).searchState.value.inProgress)
                assertFalse(search(it).isResultsShowing())
                assertNull(search(it).getChallengeWebView())
                startSearch(it)
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
    }

    @Test fun settingsRecreationDoesNotLeaveAnInvisibleOverlay() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            settle()
            scenario.onActivity { it.onSettingsRequested(); assertTrue(model(it).searchState.value.mainContentFocusBlocked) }
            scenario.recreate()
            settle()
            scenario.onActivity { assertFalse(model(it).searchState.value.mainContentFocusBlocked) }
        }
    }

    @Test fun searchRecreationCancelsOldWorkAndRestoresTheQuery() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(2000)
            scenario.onActivity(::startSearch)
            scenario.recreate()
            settle()
            scenario.onActivity {
                val state = model(it).searchState.value
                assertFalse(state.inProgress)
                assertFalse(state.mainContentFocusBlocked)
                assertFalse(search(it).isResultsShowing())
                assertNull(search(it).getChallengeWebView())
                assertEquals(TEST_QUERY, state.query)
            }
        }
    }

    @Test fun draftIsSavedAndRestoredWithoutAddingItToHistory() {
        val prefs = AppPreferences(instrumentation.targetContext)
        val history = runBlocking { prefs.getSearchHistoryAsync() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            settle()
            scenario.onActivity {
                (field(it, "mainScreenView") as MainScreenView).setSearchQuery("Черновик без поиска")
                val state = android.os.Bundle()
                instrumentation.callActivityOnSaveInstanceState(it, state)
                assertEquals("Черновик без поиска", state.getString("search_query"))
            }
            scenario.recreate()
            settle()
            scenario.onActivity {
                (field(it, "settingsController") as SettingsController).destroyRuTrackerAvailabilityCheck()
                model(it).updateAuth(SessionRepository.SessionData(cookies = "bb_session=test"))
                model(it).setRuTrackerSiteCheckState(false, true)
            }
            compose.onNodeWithTag("search-input").assertTextContains("Черновик без поиска")
        }
        assertEquals(history, runBlocking { prefs.getSearchHistoryAsync() })
    }

    @Test fun normalBackExitAwaitsHistoryCleanup() {
        val prefs = AppPreferences(instrumentation.targetContext)
        val settings = runBlocking { prefs.getSearchSettingsAsync() }
        val history = runBlocking { prefs.getSearchHistoryAsync() }
        try {
            runBlocking {
                prefs.saveSearchSettingsAsync(settings.copy(historyEnabled = true, clearHistoryOnExit = true))
                prefs.saveSearchQueryAsync(TEST_QUERY)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                Thread.sleep(2000)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                val deadline = android.os.SystemClock.uptimeMillis() + 5000
                while (scenario.state != androidx.lifecycle.Lifecycle.State.DESTROYED && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(50)
                assertEquals(androidx.lifecycle.Lifecycle.State.DESTROYED, scenario.state)
                assertTrue(runBlocking { prefs.getSearchHistoryAsync().isEmpty() })
            }
        } finally {
            runBlocking {
                prefs.clearSearchHistoryAsync()
                history.asReversed().forEach { prefs.saveSearchQueryAsync(it) }
                prefs.saveSearchSettingsAsync(settings)
            }
        }
    }

    companion object {
        private const val TEST_QUERY = "Activity recovery regression"
        @JvmStatic @AfterClass fun removeSyntheticQuery() = runBlocking {
            val prefs = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
            val history = prefs.getSearchHistoryAsync()
            if (TEST_QUERY in history) {
                prefs.clearSearchHistoryAsync()
                history.filterNot { it == TEST_QUERY }.asReversed().forEach { prefs.saveSearchQueryAsync(it) }
            }
        }
    }
}
