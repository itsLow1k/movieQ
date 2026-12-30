package ru.movieq.tv.ui.search

import ru.movieq.tv.Metrics
import ru.movieq.tv.FailureAt
import ru.movieq.tv.FailureKind
import android.app.Activity
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AuthRepository
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerParser
import ru.movieq.tv.data.source.rutracker.RuTrackerSearchService
import ru.movieq.tv.data.source.rutracker.RuTrackerSessionManager
import ru.movieq.tv.data.source.rutracker.RuTrackerUrlBuilder
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.common.WebDocumentProbeGuard
import ru.movieq.tv.ui.web.WebCursorController

internal class RuTrackerWebSearch(
    private val activity: Activity,
    root: FrameLayout,
    private val scope: CoroutineScope,
    private val authRepository: AuthRepository,
    private val parser: RuTrackerParser,
    private val searchService: RuTrackerSearchService,
    private val sessionManager: RuTrackerSessionManager,
    urlBuilder: RuTrackerUrlBuilder,
    webCursorController: WebCursorController,
    private val isSearchInProgress: () -> Boolean,
    private val maxSearchPages: () -> Int,
    private val callback: Callback
) {
    interface Callback {
        fun onStatus(inProgress: Boolean, status: String)
        fun onLoadingProgress(pagesDone: Int, pagesTotal: Int, itemsFound: Int)
        fun onNetworkError(query: String, error: String)
        fun onResults(query: String?, items: List<TorrentItem>, error: String? = null, warning: String? = null)
        fun onChallengeVisibilityChanged(showing: Boolean)
        fun onLoginRequired()
        fun onSessionUpdated(cookies: String, userAgent: String?)
        fun onClosed()
        fun onCancelled()
    }

    private var userAgent: String? = null
    private var currentSearchQuery: String? = null
    private var searchTimeoutJob: Job? = null
    private var currentWebViewPageUrl: String? = null
    private var collectedSearchItems = ArrayList<TorrentItem>()
    private var collectedSearchKeys = HashSet<String>()
    private var pendingPagination: PendingPagination? = null
    private var initialProbeJob: Job? = null
    private val initialProbeGuard = WebDocumentProbeGuard()
    private var initialExtractionAccepted = false
    private var initialSearchGeneration = 0L
    private val visibleProbeGuard = WebDocumentProbeGuard()

    private data class PendingPagination(
        val pageUrls: List<String>,
        val pagesDone: Int,
        val totalPages: Int,
        val query: String?,
        val closeChallengeAfterCompletion: Boolean
    )

    private val pageFetcher = RuTrackerFetchPageFetcher(
        activity = activity,
        parser = parser
    )
    private val challengeController = SearchChallengeWebViewController(activity, root, webCursorController, sessionManager, urlBuilder, pageFetcher::attachTo, object : SearchChallengeWebViewController.Callback {
        override fun onVisibilityChanged(showing: Boolean) = callback.onChallengeVisibilityChanged(showing)
        override fun onChallengeRequired() {
            if (isSearchInProgress() && !initialExtractionAccepted) showSearchChallengeWebView(RuTrackerPagePolicy.CLOUDFLARE)
        }
        override fun onPageLoaded(view: WebView?, query: String?) {
            if (isChallengeShowing()) inspectVisibleLogin(view)
            else extractSearchResultsFromWebView(view, query)
        }
        override fun onParseVisibleRequested(view: WebView?, query: String?) = parseVisibleSearchWebView(view, query)
        override fun onClosed(cancelled: Boolean) = onChallengeClosed(cancelled)
        override fun onNetworkError(query: String?, error: String) {
            if (query != null && collectedSearchItems.isEmpty() && !initialExtractionAccepted) {
                callback.onNetworkError(query, error)
            } else onError(query, error)
        }
        override fun onError(query: String?, error: String?) {
            finishWithError(query, error ?: "Ошибка загрузки RuTracker")
        }
    })

    fun isChallengeShowing(): Boolean = challengeController.isShowing()
    fun getChallengeWebView(): WebView? = challengeController.getWebView()
    fun getChallengeDoneButton(): Button? = challengeController.getDoneButton()
    fun getChallengeCloseButton(): Button? = challengeController.getCloseButton()
    fun closeChallenge(cancelled: Boolean) = challengeController.close(cancelled)

    fun start(query: String, userAgent: String?, sortMode: Int, challengeRequired: Boolean) {
        this.userAgent = userAgent
        currentSearchQuery = query
        currentWebViewPageUrl = null
        collectedSearchItems = ArrayList()
        collectedSearchKeys = HashSet()
        pendingPagination = null
        if (challengeRequired) {
            callback.onStatus(false, RuTrackerPagePolicy.CLOUDFLARE)
            challengeController.showChallenge(query, userAgent, RuTrackerPagePolicy.CLOUDFLARE, sortMode = sortMode)
            return
        }
        scheduleInitialSearchTimeout()
        challengeController.startHiddenSearch(query, userAgent, sortMode)
        if (challengeController.getWebView() != null) startInitialPageProbes(query)
        else searchTimeoutJob?.cancel()
    }

    // Ignore calls to a WebView that has already been replaced or closed.
    private fun safeEvaluateJavascript(view: WebView, script: String, onResult: (String?) -> Unit) {
        if ((!isSearchInProgress() && !challengeController.isShowing()) || view !== challengeController.getWebView()) return
        try {
            val started = SystemClock.elapsedRealtimeNanos()
            view.evaluateJavascript(script) { result ->
                Log.d("SearchPerf", "js_roundtrip_ms=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0}")
                onResult(result)
            }
        } catch (e: Exception) {
            initialProbeGuard.invalidate()
            visibleProbeGuard.invalidate()
            Metrics.failure(FailureAt.WEB, e)
            AppErrorLogger.log("RuTrackerWebSearch", "evaluateJavascript failed", e)
        }
    }

    private fun startInitialPageProbes(query: String) {
        val generation = initialSearchGeneration
        initialProbeJob = scope.launch {
            while (isSearchInProgress() && generation == initialSearchGeneration && !initialExtractionAccepted) {
                challengeController.getWebView()?.let { extractSearchResultsFromWebView(it, query) }
                delay(INITIAL_PROBE_INTERVAL_MS)
            }
        }
    }

    private fun extractSearchResultsFromWebView(view: WebView?, query: String?) {
        if (!isSearchInProgress() || view == null || view !== challengeController.getWebView() ||
            challengeController.isShowing() || initialExtractionAccepted ||
            !RuTrackerPagePlanner.isTrustedForumUrl(view.url, parser.site)) return
        val generation = initialSearchGeneration
        val requestedUrl = view.url
        val document = challengeController.documentGeneration
        val request = initialProbeGuard.begin(document, requestedUrl.orEmpty(), SystemClock.elapsedRealtime()) ?: return
        fun active(): Boolean = isSearchInProgress() && generation == initialSearchGeneration &&
            view === challengeController.getWebView() && !challengeController.isShowing() && !initialExtractionAccepted &&
            initialProbeGuard.accepts(request, challengeController.documentGeneration, view.url)
        readSearchPage(view, ::active) { combined ->
            if (combined.pageUrl != requestedUrl) {
                initialProbeGuard.invalidate()
                return@readSearchPage
            }
            if (combined.sessionProblem.isNotEmpty()) {
                initialProbeGuard.invalidate()
                showSearchChallengeWebView(combined.sessionProblem)
                return@readSearchPage
            }
            if (!combined.ready) {
                initialProbeGuard.invalidate()
                return@readSearchPage
            }
            if (!RuTrackerPagePlanner.isTrustedSearchUrl(view.url, parser.site)) {
                initialProbeGuard.invalidate()
                return@readSearchPage
            }
            if (combined.canReadResults) {
                initialExtractionAccepted = true
                initialProbeGuard.invalidate()
                initialProbeJob?.cancel()
                currentWebViewPageUrl = view.url
                addUniqueSearchItems(combined.items)
                startRemainingPagesFetch(view, view.url.orEmpty(), combined.pagination.nextUrl.trim(), combined.pagination.maxStart, query, closeChallenge = false)
                return@readSearchPage
            }
            parseHtmlFallback(view, query, request, visible = false, ::active)
        }
    }

    // A known challenge can redirect to login before the user presses Done or Back.
    private fun inspectVisibleLogin(view: WebView?) {
        if (view == null || !RuTrackerPagePlanner.isTrustedForumUrl(view.url, parser.site)) return
        val document = challengeController.documentGeneration
        val url = view.url
        safeEvaluateJavascript(view, RuTrackerPagePolicy.inspectionScript(parser.site)) { json ->
            if (view !== challengeController.getWebView() || !isChallengeShowing() ||
                document != challengeController.documentGeneration || url != view.url) return@safeEvaluateJavascript
            val state = runCatching { org.json.JSONObject(parser.decodeJavascriptString(json)) }.getOrNull()
            if (state != null && state.optString("url") == url &&
                RuTrackerPagePolicy.requiresLogin(state.optString("searchProblem"))) callback.onLoginRequired()
        }
    }

    private fun parseVisibleSearchWebView(visibleWebView: WebView?, query: String?) {
        if (visibleWebView == null || visibleWebView !== challengeController.getWebView()) return
        if (!RuTrackerPagePlanner.isTrustedForumUrl(visibleWebView.url, parser.site)) {
            Toast.makeText(activity, "Завершите проверку и дождитесь возврата на RuTracker", Toast.LENGTH_LONG).show()
            return
        }
        val generation = initialSearchGeneration
        val requestedUrl = visibleWebView.url
        val document = challengeController.documentGeneration
        val request = visibleProbeGuard.begin(document, requestedUrl.orEmpty(), SystemClock.elapsedRealtime()) ?: return
        fun active() = generation == initialSearchGeneration && visibleWebView === challengeController.getWebView() &&
            visibleProbeGuard.accepts(request, challengeController.documentGeneration, visibleWebView.url)
        readSearchPage(visibleWebView, ::active) { combined ->
            if (!combined.ready || combined.pageUrl != requestedUrl) {
                visibleProbeGuard.invalidate()
                callback.onStatus(false, "Дождитесь загрузки страницы")
                return@readSearchPage
            }
            if (combined.sessionProblem.isNotEmpty()) {
                if (RuTrackerPagePolicy.requiresLogin(combined.sessionProblem)) callback.onLoginRequired()
                challengeController.stopResultProbes()
                visibleProbeGuard.invalidate()
                callback.onStatus(false, combined.sessionProblem)
                Toast.makeText(activity, combined.sessionProblem, Toast.LENGTH_LONG).show()
                return@readSearchPage
            }
            if (!RuTrackerPagePlanner.isTrustedSearchUrl(requestedUrl, parser.site)) {
                visibleProbeGuard.invalidate()
                if (combined.loggedIn) challengeController.loadSearchResults(query)
                else Toast.makeText(activity, "Сначала завершите вход на сайте", Toast.LENGTH_LONG).show()
                return@readSearchPage
            }
            if (combined.canReadResults) {
                challengeController.stopResultProbes()
                visibleProbeGuard.invalidate()
                persistSearchSessionIfAvailable()
                if (resumePendingPagination(visibleWebView, combined.items)) return@readSearchPage
                addUniqueSearchItems(combined.items)
                startRemainingPagesFetch(visibleWebView, visibleWebView.url.orEmpty(), combined.pagination.nextUrl.trim(), combined.pagination.maxStart, query, closeChallenge = true)
                return@readSearchPage
            }
            parseHtmlFallback(visibleWebView, query, request, visible = true, ::active)
        }
    }

    private fun startRemainingPagesFetch(webView: WebView?, currentPageUrl: String, nextUrl: String, knownMaxStart: Int, query: String?, closeChallenge: Boolean) {
        val firstPageUrl = currentPageUrl.ifBlank { currentWebViewPageUrl.orEmpty() }
        if (firstPageUrl.isBlank() || webView == null) {
            if (closeChallenge) challengeController.close(false)
            callback.onResults(query, collectedSearchItems, null)
            return
        }
        if (closeChallenge) {
            initialExtractionAccepted = true
            challengeController.hideChallengeAndKeepWebView()
        }
        schedulePaginationTimeout(query)
        callback.onStatus(true, "Найдено: ${collectedSearchItems.size}. Загружаю остальные страницы...")
        pageFetcher.start(
            webView = webView,
            firstPageUrl = firstPageUrl,
            knownNextUrl = nextUrl,
            maxPages = maxSearchPages(),
            knownMaxStart = knownMaxStart,
            callback = paginationCallback(query, closeChallenge)
        )
    }

    private fun addUniqueSearchItems(items: List<TorrentItem>) {
        items.forEach { item ->
            if (collectedSearchKeys.add(searchItemKey(item))) collectedSearchItems.add(item)
        }
    }

    private fun scheduleInitialSearchTimeout() {
        searchTimeoutJob?.cancel()
        searchTimeoutJob = scope.launch {
            delay(INITIAL_SEARCH_TIMEOUT_MS)
            if (!isSearchInProgress()) return@launch
            Metrics.failure(FailureAt.WEB, reason = FailureKind.TIMEOUT)
            showSearchChallengeWebView("За 30 секунд не удалось получить результаты. Проверьте страницу сайта.")
        }
    }

    private fun schedulePaginationTimeout(query: String?) {
        searchTimeoutJob?.cancel()
        searchTimeoutJob = scope.launch {
            delay(PAGINATION_PAGE_TIMEOUT_MS)
            if (!isSearchInProgress()) return@launch
            Metrics.failure(FailureAt.PAGES, reason = FailureKind.TIMEOUT)
            finishWithError(query, "Время ожидания истекло.")
        }
    }

    private fun finishWithError(query: String?, error: String) {
        if (collectedSearchItems.isEmpty()) callback.onResults(query, emptyList(), error)
        else callback.onResults(query, collectedSearchItems, warning = "Показаны частичные результаты. $error")
    }

    private fun searchItemKey(item: TorrentItem): String = when {
        item.url.isNotBlank() -> "url:${item.url.lowercase()}"
        item.downloadUrl.isNotBlank() -> "download:${item.downloadUrl.lowercase()}"
        else -> "title:${item.title.lowercase()}"
    }

    private fun parseHtmlFallback(
        view: WebView, query: String?, request: WebDocumentProbeGuard.Request,
        visible: Boolean, active: () -> Boolean
    ) {
        val script = "(function(){return document.documentElement ? document.documentElement.outerHTML : '';})()"
        safeEvaluateJavascript(view, script) { html ->
            if (!active()) return@safeEvaluateJavascript
            scope.launch {
                // Commit results and pagination together, only for the original document.
                val (result, pagination) = withContext(Dispatchers.Default) {
                    val decoded = parser.decodeJavascriptString(html)
                    val page = searchService.parseHtml(decoded)
                    val links = if (page.sessionProblem.isEmpty() && (page.items.isNotEmpty() || page.normalTrackerPage))
                        parser.parseSearchPaginationFromHtml(decoded, request.url) else null
                    page to links
                }
                if (!active()) return@launch
                if (visible) {
                    visibleProbeGuard.complete(request)
                    challengeController.stopResultProbes()
                } else {
                    initialProbeGuard.complete(request)
                }
                if (pagination == null) {
                    if (visible) {
                        if (RuTrackerPagePolicy.requiresLogin(result.sessionProblem)) callback.onLoginRequired()
                        val message = result.sessionProblem.ifEmpty { "Страница результатов ещё не готова. Дождитесь загрузки и нажмите «Готово» ещё раз." }
                        callback.onStatus(false, message)
                        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                    } else if (result.sessionProblem.isNotEmpty()) showSearchChallengeWebView(result.sessionProblem)
                    return@launch
                }
                if (visible) persistSearchSessionIfAvailable() else {
                    initialExtractionAccepted = true
                    initialProbeJob?.cancel()
                    currentWebViewPageUrl = request.url
                }
                if (visible && resumePendingPagination(view, result.items)) return@launch
                addUniqueSearchItems(result.items)
                startRemainingPagesFetch(view, request.url, pagination.nextUrl.trim(), pagination.maxStart, query, closeChallenge = visible)
            }
        }
    }

    private fun persistSearchSessionIfAvailable() {
        val cookies = authRepository.getCurrentCookies()
        if (!sessionManager.hasAuthorizedSession(cookies)) return
        callback.onSessionUpdated(cookies, userAgent)
    }

    private fun resumePendingPagination(webView: WebView, visibleItems: List<TorrentItem>): Boolean {
        val pending = pendingPagination ?: return false
        pendingPagination = null
        challengeController.hideChallengeAndKeepWebView()
        callback.onStatus(true, "Проверка пройдена. Продолжаю загрузку страниц...")
        schedulePaginationTimeout(pending.query)
        val remaining = RuTrackerPagePlanner.afterVisiblePage(pending.pageUrls, webView.url)
        val completed = pending.pagesDone + (pending.pageUrls.size - remaining.size)
        // Login may land on the first page or an unrelated query. Only accept a pending page.
        if (completed > pending.pagesDone) {
            addUniqueSearchItems(visibleItems)
            callback.onLoadingProgress(completed, pending.totalPages, collectedSearchItems.size)
        }
        pageFetcher.resume(
            webView = webView,
            pendingPageUrls = remaining,
            pagesDone = completed,
            totalPages = pending.totalPages,
            callback = paginationCallback(pending.query, pending.closeChallengeAfterCompletion)
        )
        return true
    }

    private fun paginationCallback(query: String?, closeChallenge: Boolean): RuTrackerFetchPageFetcher.Callback =
        object : RuTrackerFetchPageFetcher.Callback {
            override fun onPageItems(items: List<TorrentItem>, pagesDone: Int, totalPages: Int) {
                if (!isSearchInProgress()) return
                addUniqueSearchItems(items)
                callback.onStatus(true, "Найдено: ${collectedSearchItems.size}. Страниц обработано: $pagesDone из $totalPages")
                callback.onLoadingProgress(pagesDone, totalPages, collectedSearchItems.size)
            }

            override fun onChallengeDetected(message: String, pendingPageUrls: List<String>, pagesDone: Int, totalPages: Int) {
                if (!isSearchInProgress()) return
                pendingPagination = PendingPagination(pendingPageUrls, pagesDone, totalPages, query, closeChallenge)
                showSearchChallengeWebView(message)
            }

            override fun onPageFailure() {
                if (isSearchInProgress()) {
                    Metrics.failure(FailureAt.PAGES, reason = FailureKind.IO)
                    finishWithError(query, "Не удалось загрузить страницу выдачи.")
                }
            }

            override fun onComplete() {
                if (!isSearchInProgress()) return
                searchTimeoutJob?.cancel()
                if (closeChallenge) challengeController.close(false)
                callback.onResults(query, collectedSearchItems, null)
            }
        }

    private fun readSearchPage(
        view: WebView, active: () -> Boolean, accept: (RuTrackerParser.CombinedSearchPageResult) -> Unit
    ) {
        safeEvaluateJavascript(view, parser.buildCombinedExtractionScript()) { json ->
            if (!active()) return@safeEvaluateJavascript
            scope.launch(Dispatchers.Main.immediate) {
                val combined = withContext(Dispatchers.Default) { parseCombinedWithTiming(json) }
                // The user may have navigated, closed the challenge or started another search.
                if (active()) accept(combined)
            }
        }
    }

    private fun parseCombinedWithTiming(json: String?): RuTrackerParser.CombinedSearchPageResult {
        val started = SystemClock.elapsedRealtimeNanos()
        return parser.parseCombinedSearchPageResult(json).also {
            Log.d("SearchPerf", "firstpage_json_processing_ms=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0}")
        }
    }

    private fun showSearchChallengeWebView(message: String) {
        if (RuTrackerPagePolicy.requiresLogin(message)) callback.onLoginRequired()
        callback.onStatus(false, "Поиск приостановлен: $message")
        pageFetcher.cancel()
        initialSearchGeneration++
        initialProbeJob?.cancel()
        initialProbeJob = null
        initialProbeGuard.invalidate()
        searchTimeoutJob?.cancel()
        searchTimeoutJob = null
        visibleProbeGuard.invalidate()
        challengeController.showChallenge(currentSearchQuery, userAgent, "$message После проверки нажмите «Готово».",
            reloadSearch = pendingPagination != null, pageUrl = pendingPagination?.pageUrls?.firstOrNull())
    }
    fun cancel() {
        visibleProbeGuard.invalidate()
        initialSearchGeneration++
        initialProbeJob?.cancel()
        initialProbeJob = null
        initialProbeGuard.invalidate()
        initialExtractionAccepted = false
        searchTimeoutJob?.cancel()
        searchTimeoutJob = null
        pendingPagination = null
        pageFetcher.cancel()
        challengeController.destroyWebView()
    }

    private fun onChallengeClosed(cancelled: Boolean) {
        if (cancelled) {
            if (!sessionManager.hasAuthorizedSession(authRepository.getCurrentCookies())) callback.onLoginRequired()
            callback.onCancelled()
            return
        }
        initialSearchGeneration++
        visibleProbeGuard.invalidate()
        initialProbeJob?.cancel()
        searchTimeoutJob?.cancel()
        pageFetcher.cancel()
        pendingPagination = null
        callback.onStatus(false, "Поиск завершён")
        callback.onClosed()
    }

    private companion object {
        private const val INITIAL_PROBE_INTERVAL_MS = 1_000L
        private const val INITIAL_SEARCH_TIMEOUT_MS = 30_000L
        // До девяти последовательных страниц с лимитом 30 секунд на каждую.
        private const val PAGINATION_PAGE_TIMEOUT_MS = 300_000L
    }
}
