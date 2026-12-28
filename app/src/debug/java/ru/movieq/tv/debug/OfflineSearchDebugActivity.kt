package ru.movieq.tv.debug

import android.os.Bundle
import android.view.KeyEvent
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.view.Gravity
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import ru.movieq.tv.di.AppContainer
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.web.WebCursorController
import ru.movieq.tv.ui.search.RuTrackerWebSearch
import ru.movieq.tv.ui.search.SearchChallengeWebViewController
import ru.movieq.tv.ui.search.SearchController
import ru.movieq.tv.ui.state.MovieQViewModel
import java.util.concurrent.CountDownLatch

/** Debug-only, no-network host for exercising the real search panels/controllers on Android. */
class OfflineSearchDebugActivity : ComponentActivity() {
    lateinit var root: FrameLayout
    lateinit var search: SearchController
    lateinit var cursor: WebCursorController
    lateinit var model: MovieQViewModel
    lateinit var localView: WebView
    lateinit var localSearchUrl: String
    val documentLoaded = CountDownLatch(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        root.addView(TextView(this).apply {
            text = "Локальный экран проверки"
            gravity = Gravity.CENTER
        })
        setContentView(root)
        val deps = AppContainer(this)
        localSearchUrl = deps.urlBuilder.buildSearchUrl("offline")
        model = MovieQViewModel(deps.authRepository, deps.searchRepository, deps.torrServerSettingsRepository)
        cursor = WebCursorController(this)
        search = SearchController(this, root, scope, deps.searchRepository, deps.authRepository,
            deps.parser, deps.searchService, deps.sessionManager, deps.urlBuilder, deps.torrentSorter,
            cursor, model, object : SearchController.Callback {
                override fun onTorrentSelected(item: TorrentItem?) = Unit
                override fun onSearchSessionUpdated(cookies: String?, userAgent: String?) = Unit
            })
        cursor.setPanelFocusProvider(object : WebCursorController.PanelFocusProvider {
            override fun focusControlPanel() = search.getChallengeDoneButton()?.requestFocus() == true
            override fun focusWebContent() = search.getChallengeWebView()?.requestFocus() == true
            override fun focusSiblingPanelButton(forward: Boolean) = Unit
        })
        onBackPressedDispatcher.addCallback(this) { handleBack() }
        localView = WebView(this).apply {
            settings.blockNetworkLoads = true
            settings.blockNetworkImage = true
            isFocusableInTouchMode = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { documentLoaded.countDown() }
            }
            loadDataWithBaseURL(null, "<html><body><h1>Local offline document</h1><input value='Preserved input'><button>Local link</button></body></html>", "text/html", "utf-8", null)
        }
    }

    fun openLocalChallenge() {
        search.searchResultsView.showLoading("Spider-Man — offline UI test")
        SearchController::class.java.getDeclaredField("searchInProgress").apply { isAccessible = true }.setBoolean(search, true)
        model.updateSearchProgress(true, "Локальная проверка")
        val challenge = challengeController()
        val webSearch = requireNotNull(field(search, "webSearch"))
        (field(webSearch, "pageFetcher") as ru.movieq.tv.ui.search.RuTrackerFetchPageFetcher).attachTo(localView)
        SearchChallengeWebViewController::class.java.getDeclaredField("webView").apply { isAccessible = true }.set(challenge, localView)
        challenge.showChallenge("Spider-Man — offline UI test", null, "Локальная проверка кнопок без сети")
    }

    private fun challengeController() = field(requireNotNull(field(search, "webSearch")),
        "challengeController") as SearchChallengeWebViewController

    fun startWithKnownChallenge() {
        check(localView.settings.blockNetworkLoads)
        challengeController().hideChallengeAndKeepWebView()
        val webSearch = field(search, "webSearch") as RuTrackerWebSearch
        webSearch.start("offline", null, ru.movieq.tv.domain.search.TorrentSortMode.DATE, challengeRequired = true)
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    fun loadLocalPage(html: String, hidden: Boolean) {
        check(localView.settings.blockNetworkLoads)
        if (hidden) challengeController().hideChallengeAndKeepWebView()
        localView.settings.javaScriptEnabled = true
        localView.loadDataWithBaseURL(localSearchUrl, html, "text/html", "utf-8", localSearchUrl)
    }

    fun nativeNavigation(): Boolean = field(cursor, "nativeNavigationMode") as Boolean

    private fun handleBack() {
        when {
            search.isChallengeShowing() -> if (!cursor.returnToPanelOnBack()) search.closeChallenge(true)
            search.isResultsShowing() -> if (!search.handleResultsBackPressed()) search.closeResults()
            else -> finish()
        }
    }

    // Like MainActivity, this test host must forward the public Activity key hook.
    @Suppress("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::cursor.isInitialized && cursor.handleGlobalKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        if (::search.isInitialized) search.destroy()
        scope.cancel()
        super.onDestroy()
    }

    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
}
