package ru.movieq.tv.ui.search

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import android.app.Activity
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AuthRepository
import ru.movieq.tv.data.SearchRepository
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerParser
import ru.movieq.tv.data.source.rutracker.RuTrackerSearchService
import ru.movieq.tv.data.source.rutracker.RuTrackerSessionManager
import ru.movieq.tv.data.source.rutracker.RuTrackerUrlBuilder
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.ui.web.WebCursorController

class SearchController(
    private val activity: Activity,
    private val root: FrameLayout,
    private val scope: CoroutineScope,
    private val searchRepository: SearchRepository,
    private val authRepository: AuthRepository,
    parser: RuTrackerParser,
    searchService: RuTrackerSearchService,
    private val sessionManager: RuTrackerSessionManager,
    urlBuilder: RuTrackerUrlBuilder,
    private val torrentSorter: TorrentSorter,
    webCursorController: WebCursorController,
    private val viewModel: MovieQViewModel,
    private val callback: Callback
) {
    interface Callback {
        fun onTorrentSelected(item: TorrentItem?)
        suspend fun retryTrackerSearch(query: String, excluded: Set<String>): Boolean = false
        fun onSearchSessionUpdated(cookies: String?, userAgent: String?)
    }

    private val resultsBySource = mutableMapOf<SourceSearchMode, SearchResultsView>()
    internal val searchResultsView: SearchResultsView
        get() = resultsBySource.getOrPut(viewModel.selectedSource, ::createResultsView)

    private fun createResultsView() = SearchResultsView(activity, root, torrentSorter, object : SearchResultsView.Callback {
        override fun onCloseRequested() = closeResults()
        override fun onCancelSearchRequested() = cancelSearch()
        override fun onRetrySearchRequested(query: String?) {
            searchResultsView.dismiss()
            viewModel.setMainContentFocusBlocked(false)
            search(query)
        }
        override fun onTorrentSelected(item: TorrentItem?) = callback.onTorrentSelected(item)
        override fun onFavoriteRequested(item: TorrentItem) {
            viewModel.toggleTorrentFavorite(item) { favorite ->
                if (!activity.isDestroyed) Toast.makeText(activity, if (favorite) "Добавлено в избранное" else "Удалено из избранного", Toast.LENGTH_SHORT).show()
            }
        }
    })
    private val webSearch = RuTrackerWebSearch(
        activity, root, scope, authRepository, parser, searchService, sessionManager, urlBuilder, webCursorController,
        isSearchInProgress = { searchInProgress },
        maxSearchPages = { viewModel.settingsState.value.search.maxSearchPages },
        callback = object : RuTrackerWebSearch.Callback {
            override fun onStatus(inProgress: Boolean, status: String) =
                setSearchInProgress(inProgress, status)

            override fun onLoadingProgress(pagesDone: Int, pagesTotal: Int, itemsFound: Int) =
                searchResultsView.updateLoadingProgress(pagesDone, pagesTotal, itemsFound)

            override fun onNetworkError(query: String, error: String) = retryWebSearch(query, error)

            override fun onResults(query: String?, items: List<TorrentItem>, error: String?, warning: String?) =
                showSearchResults(query, items, error, warning)

            override fun onChallengeVisibilityChanged(showing: Boolean) {
                searchResultsView.updateChallengeCoverage(showing)
            }

            override fun onLoginRequired() = requireRuTrackerLogin()

            override fun onSessionUpdated(cookies: String, userAgent: String?) =
                callback.onSearchSessionUpdated(cookies, userAgent)

            override fun onClosed() {
                viewModel.setMainContentFocusBlocked(false)
                mainScreenView?.focusSearchInput()
            }

            override fun onCancelled() = cancelSearch()
        }
    )

    private var pendingChallengeQuery: String? = null
    private var searchLaunchJob: Job? = null
    private var searchGeneration = 0L
    private var mainScreenView: MainScreenView? = null
    private var userAgent: String? = null
    private var searchInProgress = false
    fun bind(mainScreenView: MainScreenView, userAgent: String?) { this.mainScreenView = mainScreenView; this.userAgent = userAgent; refreshHistory() }
    fun isResultsShowing(): Boolean = resultsBySource[viewModel.selectedSource]?.isShowing() == true
    fun canResumeResults(source: SourceSearchMode): Boolean = resultsBySource[source]?.canReopenResults() == true
    fun invalidateResults(source: SourceSearchMode) {
        resultsBySource.remove(source)?.dismiss()
        if (source == viewModel.selectedSource) viewModel.setResultsResumable(false)
    }

    fun cancelPendingSourceSearch() {
        if (!searchInProgress) return
        stopSearchWork()
        searchResultsView.dismiss()
        setSearchInProgress(false, "Поиск отменен")
        viewModel.setMainContentFocusBlocked(false)
    }
    fun isChallengeShowing(): Boolean = webSearch.isChallengeShowing()
    fun getChallengeWebView(): WebView? = webSearch.getChallengeWebView()
    fun getChallengeDoneButton(): Button? = webSearch.getChallengeDoneButton()
    fun getChallengeCloseButton(): Button? = webSearch.getChallengeCloseButton()
    fun handleResultsBackPressed(): Boolean = searchResultsView.handleBackPressed()
    fun restoreResultsFocus() { searchResultsView.restoreLastFocusedTorrent() }
    fun reopenResults() {
        if (searchResultsView.reopenResults()) viewModel.setMainContentFocusBlocked(true)
        else viewModel.setResultsResumable(false)
    }

    private fun requireRuTrackerLogin() {
        viewModel.setRuTrackerSiteCheckState(false, true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED, SourceSearchMode.HTML)
    }

    private var triedTrackers = emptySet<String>()

    fun search(query: String?, excluded: Set<String> = emptySet()) {
        val auth = viewModel.authState.value
        if (!auth.ruTrackerSearchAvailable || webSearch.isChallengeShowing()) return
        if (searchInProgress) { Toast.makeText(activity, "Поиск уже выполняется", Toast.LENGTH_SHORT).show(); return }
        val searchQuery = query?.trim().orEmpty()
        if (searchQuery.isEmpty()) { Toast.makeText(activity, "Введите текст для поиска", Toast.LENGTH_SHORT).show(); return }
        viewModel.setResultsResumable(false)
        triedTrackers = excluded
        setSearchInProgress(true, "Идёт поиск: $searchQuery ...")
        origins[viewModel.selectedSource] = address(viewModel.selectedSource)
        showSearchLoading(searchQuery)
        val generation = searchGeneration
        root.postOnAnimation {
            if (generation == searchGeneration) prepareAndStartSearch(searchQuery)
        }
    }

    private var searchStarted: ru.movieq.tv.SearchMeasurement? = null

    private fun prepareAndStartSearch(query: String) {
        if (!searchInProgress) return
        if (!viewModel.authState.value.ruTrackerSearchAvailable) {
            cancelSearch()
            return
        }
        stopSearchWork()
        searchStarted = Metrics.search(viewModel.selectedSource)
        if (viewModel.selectedSource == SourceSearchMode.HTML) {
            val generation = searchGeneration
            searchLaunchJob = scope.launch {
                try {
                    ExternalNetwork.awaitWebViewProxy()
                    if (generation != searchGeneration || !searchInProgress) return@launch
                    val auth = viewModel.authState.value
                    if (auth.source != SourceSearchMode.HTML || !auth.ruTrackerSearchAvailable) {
                        cancelSearch()
                    } else if (!sessionManager.hasAuthorizedSession(authRepository.getCurrentCookies())) {
                        requireRuTrackerLogin()
                        cancelSearch()
                    } else {
                        if (!auth.ruTrackerChallengeRequired) viewModel.saveSearchQuery(query)
                        else pendingChallengeQuery = query
                        webSearch.start(query, userAgent, viewModel.settingsState.value.search.sortMode,
                            challengeRequired = auth.ruTrackerChallengeRequired)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (generation == searchGeneration && searchInProgress) {
                        searchLaunchJob = null
                        Metrics.failure(FailureAt.WEB, error)
                        showSearchResults(query, emptyList(), error.message ?: "Не удалось открыть WebView")
                    }
                }
            }
        } else {
            viewModel.saveSearchQuery(query)
            startApiSearch(query)
        }
    }

    private fun retryWebSearch(query: String, error: String) {
        webSearch.cancel()
        val generation = searchGeneration
        searchLaunchJob = scope.launch {
            if (!callback.retryTrackerSearch(query, triedTrackers) && generation == searchGeneration && searchInProgress) {
                searchLaunchJob = null
                showSearchResults(query, emptyList(), error)
            }
        }
    }

    private fun startApiSearch(query: String) {
        val generation = searchGeneration
        val source = viewModel.selectedSource
        val sourceName = source.label
        val origin = address(source)
        val maxPages = viewModel.settingsState.value.search.maxSearchPages
        searchLaunchJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    searchRepository.searchApi(source, query, origin, maxPages)
                }
                if (generation == searchGeneration && searchInProgress &&
                    source == viewModel.selectedSource &&
                    (origin == address(source) || result.newOrigin == address(source))) {
                    searchLaunchJob = null
                    result.newOrigin?.let { selected ->
                        if (source == SourceSearchMode.RUTOR && selected in addresses.rutorOrigins) {
                            origins[source] = selected
                            addresses.selectRutorOrigin(selected)
                        }
                        origins[source] = address(source)
                    }
                    showSearchResults(query, result.items, null, result.warning)
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (generation == searchGeneration && searchInProgress &&
                    source == viewModel.selectedSource && origin == address(source)) {
                    searchLaunchJob = null
                    if (source != SourceSearchMode.RUTOR) AppErrorLogger.log("SearchController", "$sourceName search failed", error)
                    Metrics.failure(if (source == SourceSearchMode.RUTOR) FailureAt.RUTOR else FailureAt.JACRED, error)
                    val message = error.message ?: "ошибка соединения"
                    showSearchResults(query, emptyList(), if (message.startsWith("$sourceName:")) message else "$sourceName: $message")
                }
            }
        }
    }

    fun refreshHistory() {
        viewModel.refreshSearchHistory()
    }
    fun clearHistory() {
        viewModel.clearSearchHistory {
            if (!activity.isDestroyed) {
                mainScreenView?.focusSearchButton()
                Toast.makeText(activity, "История поиска очищена", Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun closeResults() {
        if (searchResultsView.isShowing()) searchResultsView.dismiss()
        viewModel.setMainContentFocusBlocked(false)
        if (viewModel.temporarySearch) activity.finish() else mainScreenView?.focusSearchInput()
    }
    fun closeChallenge(cancelled: Boolean) { webSearch.closeChallenge(cancelled) }
    private val addresses = ru.movieq.tv.data.settings.SearchSourcePreferences(activity)
    private fun address(source: SourceSearchMode) = when (source) {
        SourceSearchMode.HTML -> addresses.readRuTrackerSite().origin
        SourceSearchMode.JACRED -> addresses.jacRedUrl
        SourceSearchMode.HD_REZKA -> addresses.hdRezkaOrigin
        SourceSearchMode.RUTOR -> addresses.rutorOrigin
    }

    private val origins = mutableMapOf<SourceSearchMode, String>()
    private val stopObservingRutorOrigin = addresses.observeRutorOrigin(::invalidateChangedAddresses)

    fun invalidateChangedAddresses() {
        origins.toMap().forEach { (source, origin) ->
            if (address(source) != origin) {
                val visible = resultsBySource[source]?.isShowing() == true
                invalidateResults(source)
                origins.remove(source)
                if (visible && source == viewModel.selectedSource) {
                    stopSearchWork()
                    setSearchInProgress(false, "Адрес источника изменился")
                    viewModel.setMainContentFocusBlocked(false)
                    mainScreenView?.focusSearchInput()
                }
            }
        }
    }

    fun restoreSnapshots() {
        viewModel.retainedResults.forEach { (source, entry) ->
            val (origin, snapshot) = entry
            if (origin == address(source)) {
                origins[source] = origin
                resultsBySource.getOrPut(source, ::createResultsView).restore(snapshot)
                if (source == viewModel.selectedSource) {
                    viewModel.setResultsResumable(true)
                    viewModel.setMainContentFocusBlocked(snapshot.visible)
                }
            }
        }
        viewModel.retainedResults.clear()
    }

    fun destroy() {
        stopObservingRutorOrigin()
        if (activity.isChangingConfigurations) {
            resultsBySource.forEach { (source, results) ->
                results.snapshot()?.let {
                    viewModel.retainedResults[source] = (origins[source] ?: address(source)) to it
                }
            }
        }
        searchInProgress = false
        stopSearchWork()
        resultsBySource.values.forEach { if (it.isShowing()) it.dismiss() }
        resultsBySource.clear()
    }

    private fun cancelSearch() {
        searchInProgress = false
        stopSearchWork()
        closeResults()
        setSearchInProgress(false, "Поиск отменен")
    }
    private fun showSearchLoading(query: String?) { viewModel.setMainContentFocusBlocked(true); searchResultsView.showLoading(query) }
    private fun showSearchResults(query: String?, items: List<TorrentItem>, error: String?, warning: String? = null) {
        Metrics.finishSearch(searchStarted, error != null, items.isEmpty(), warning != null)
        searchStarted = null
        if (error == null && pendingChallengeQuery == query && query != null) viewModel.saveSearchQuery(query)
        stopSearchWork()
        val settings = viewModel.settingsState.value.search
        setSearchInProgress(false, if (error == null) "Найдено: ${items.size}" else "Ошибка подготовки поиска")
        viewModel.setMainContentFocusBlocked(true)
        searchResultsView.showResults(query, items, error, settings.sortMode, totalFoundCount = items.size, maxVisibleResults = settings.maxVisibleResults, warning = warning)
        viewModel.setResultsResumable(true)
    }
    private fun setSearchInProgress(inProgress: Boolean, status: String) { searchInProgress = inProgress; viewModel.updateSearchProgress(inProgress, status) }

    private fun stopSearchWork() {
        Metrics.finishSearch(searchStarted, cancelled = true)
        searchStarted = null
        pendingChallengeQuery = null
        searchGeneration++
        searchLaunchJob?.cancel()
        searchLaunchJob = null
        webSearch.cancel()
    }
}
