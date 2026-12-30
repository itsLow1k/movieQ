package ru.movieq.tv.ui.state

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.withContext
import ru.movieq.tv.config.AppConfig
import ru.movieq.tv.data.AuthRepository
import ru.movieq.tv.data.SearchRepository
import ru.movieq.tv.data.SavedTorrent
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.TorrServerSettingsRepository
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.data.settings.SearchSettings
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.TorrServerSettings
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy

class MovieQViewModel(
    private val authRepository: AuthRepository,
    private val searchRepository: SearchRepository,
    private val torrServerSettingsRepository: TorrServerSettingsRepository
) : ViewModel() {
    private val _authState = MutableStateFlow(AuthUiState(source = searchRepository.selectedSource))
    private data class SourceCheck(val checking: Boolean = false, val available: Boolean? = null, val problem: String? = null)
    private val sourceChecks = MutableStateFlow<Map<SourceSearchMode, SourceCheck>>(emptyMap())
    private val queryDrafts = mutableMapOf<SourceSearchMode, String>()
    val selectedSource: SourceSearchMode get() = authState.value.source

    internal val retainedResults = mutableMapOf<SourceSearchMode, Pair<String, ru.movieq.tv.ui.search.SearchResultsView.Snapshot>>()
    internal var temporarySearch = false
    internal var cardItem by androidx.compose.runtime.mutableStateOf<TorrentItem?>(null)

    fun selectSource(source: SourceSearchMode, canResumeResults: Boolean) {
        if (source == selectedSource) return
        queryDrafts[selectedSource] = _searchState.value.query
        if (!temporarySearch) searchRepository.selectSource(source)
        _searchState.update {
            it.copy(query = queryDrafts[source].orEmpty(), status = null, canResumeResults = canResumeResults)
        }
        _authState.update { it.withSourceCheck(source, sourceChecks.value[source]) }
    }

    private fun AuthUiState.withSourceCheck(source: SourceSearchMode, check: SourceCheck?) = copy(
        source = source,
        ruTrackerSiteChecking = check?.checking == true,
        ruTrackerSiteAvailable = check?.available,
        ruTrackerSiteProblem = check?.problem
    )

    internal fun sourceAuth(source: SourceSearchMode): AuthUiState =
        authState.value.let { if (it.source == source) it else it.withSourceCheck(source, sourceChecks.value[source]) }

    internal fun observeSourceAuth(source: SourceSearchMode) = combine(authState, sourceChecks) { auth, checks ->
        if (auth.source == source) auth else auth.withSourceCheck(source, checks[source])
    }

    fun hasSourceCheck(source: SourceSearchMode): Boolean = source in sourceChecks.value

    internal fun forgetBackgroundSourceCheck(source: SourceSearchMode) {
        if (source != selectedSource) sourceChecks.update { it - source }
    }
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _searchState = MutableStateFlow(SearchUiState())
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private val _torrServerState = MutableStateFlow(TorrServerUiState())
    val torrServerState: StateFlow<TorrServerUiState> = _torrServerState.asStateFlow()
    private val _settingsState = MutableStateFlow(SettingsUiState())
    val settingsState: StateFlow<SettingsUiState> = _settingsState.asStateFlow()
    private var lastResultsLoaded = false
    private var initialized = false
    private var initialTorrServerSettingsLoad: Job? = null
    private var authRestore: Job? = null
    private val storageMutex = Mutex()
    private val errorMessages = Channel<String>(Channel.BUFFERED)
    val errors = errorMessages.receiveAsFlow()

    private fun launchOperation(point: String, message: String, onFailure: () -> Unit = {}, block: suspend () -> Unit) =
        viewModelScope.launch {
            try {
                storageMutex.withLock { block() }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Metrics.failure(FailureAt.STORAGE, error, point = point)
                AppErrorLogger.log("MovieQViewModel", message, error)
                errorMessages.trySend(message)
                onFailure()
            }
        }

    /** Controllers and their WebViews belong to the old Activity, unlike this ViewModel. */
    fun attachScreen() {
        sourceChecks.value = emptyMap()
        _authState.update {
            it.copy(ruTrackerSiteChecking = it.hdRezkaMode, ruTrackerSiteAvailable = null, ruTrackerSiteProblem = null)
        }
        _searchState.update {
            it.copy(inProgress = false, mainContentFocusBlocked = false, canResumeResults = false,
                status = if (it.inProgress) "Поиск прерван. Повторите запрос." else it.status)
        }
        setTorrentAdding(false)
        setTorrServerTesting(false)
    }

    fun initialize(sessionData: SessionRepository.SessionData? = null) {
        sessionData?.let(::updateAuth)
        if (initialized) {
            // A recreated Activity can return from playback with a retained ViewModel.
            refreshSearchHistory()
            if (lastResultsLoaded) refreshOpenedItems() else loadLastSearchResultsIfNeeded()
            return
        }
        initialized = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { searchRepository.migrateJacRed() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorMessages.trySend("Не удалось перенести настройки JacRed. Проверьте хранилище устройства.")
            }
        }
        launchOperation("read", "Не удалось загрузить историю запросов") {
            val history = withContext(Dispatchers.IO) { searchRepository.getHistoryAsync() }
            updateSearchHistory(history)
        }
        initialTorrServerSettingsLoad = launchOperation("settings", "Не удалось загрузить настройки воспроизведения") {
            val settings = withContext(Dispatchers.IO) { torrServerSettingsRepository.getSettingsAsync() }
            updateTorrServerSettings(settings)
        }
        loadLastSearchResultsIfNeeded()
    }

    internal suspend fun awaitInitialTorrServerSettings() {
        initialTorrServerSettingsLoad?.join()
    }

    fun loadLastSearchResultsIfNeeded() {
        if (lastResultsLoaded) return
        lastResultsLoaded = true
        launchOperation("read", "Не удалось загрузить сохранённые торренты", onFailure = { lastResultsLoaded = false }) {
            val settings = withContext(Dispatchers.IO) { searchRepository.getSettingsAsync() }
            updateSearchSettings(settings)
            val retained = try {
                withContext(Dispatchers.IO) { searchRepository.getLaunchedTorrentsAsync() }
            } catch (failure: java.io.IOException) {
                if (refreshLibraryState()) {
                    lastResultsLoaded = false
                    return@launchOperation
                }
                throw failure
            }
            val results = if (settings.showLaunchedOnMain) retained else emptyList()
            updateSearchResults(results)
            refreshLibraryState()
        }
    }

    fun restoreAuth(onRestored: (SessionRepository.SessionData) -> Unit) {
        authRestore = launchOperation("session", "Не удалось восстановить сессию RuTracker") {
            val sessionData = withContext(Dispatchers.IO) { authRepository.restoreSessionAsync() }.also(::updateAuth)
            onRestored(sessionData)
        }
    }

    suspend fun awaitAuthRestore() {
        authRestore?.join()
    }

    fun saveAuth(cookies: String?, userAgent: String?, onSaved: (SessionRepository.SessionData) -> Unit) {
        launchOperation("session", "Не удалось сохранить сессию RuTracker") {
            val sessionData = withContext(Dispatchers.IO) { authRepository.saveAuthSettingsAsync(cookies, userAgent) }.also(::updateAuth)
            onSaved(sessionData)
        }
    }

    fun syncAuthFromCookieManager(userAgent: String?, onSaved: (SessionRepository.SessionData) -> Unit) {
        launchOperation("session", "Не удалось сохранить сессию RuTracker") {
            val sessionData = withContext(Dispatchers.IO) { authRepository.syncAuthSettingsFromCookieManagerAsync(userAgent) }.also(::updateAuth)
            onSaved(sessionData)
        }
    }

    fun clearAuthSettings(onCleared: (SessionRepository.SessionData) -> Unit) {
        launchOperation("session", "Не удалось удалить сессию RuTracker") {
            val sessionData = withContext(Dispatchers.IO) { authRepository.clearAuthSettingsAsync() }.also(::updateAuth)
            onCleared(sessionData)
        }
    }

    fun saveSearchQuery(query: String?) {
        if (!temporarySearch) updateSearchQuery(query)
        launchOperation("write", "Не удалось сохранить запрос в истории") {
            withContext(Dispatchers.IO) { searchRepository.saveQueryAsync(query) }
            val history = withContext(Dispatchers.IO) { searchRepository.getHistoryAsync() }
            updateSearchHistory(history)
        }
    }

    fun clearSearchHistory(query: String? = null, onCleared: () -> Unit = {}) {
        launchOperation("clear", "Не удалось очистить историю запросов") {
            val history = withContext(Dispatchers.IO) {
                searchRepository.clearHistoryAsync(query)
                searchRepository.getHistoryAsync()
            }
            updateSearchHistory(history)
            refreshRecentAndLibrary()
            onCleared()
        }
    }

    fun refreshSearchHistory() {
        launchOperation("read", "Не удалось загрузить историю запросов") {
            updateSearchHistory(withContext(Dispatchers.IO) { searchRepository.getHistoryAsync() })
        }
    }

    fun prepareForExit(onFailure: () -> Unit, onReady: () -> Unit) {
        launchOperation("clear", "Не удалось очистить историю. Повторите выход.", onFailure) {
            withContext(Dispatchers.IO) {
                if (searchRepository.getSettingsAsync().clearHistoryOnExit) {
                    searchRepository.clearHistoryAsync()
                    updateSearchHistory(emptyList())
                }
            }
            onReady()
        }
    }

    fun saveSearchSettings(settings: SearchSettings, onFailure: () -> Unit = {}, onSaved: (SearchSettings) -> Unit = {}) =
        launchOperation("settings", "Не удалось сохранить настройки поиска", onFailure) {
            val normalized = settings.normalized()
            withContext(Dispatchers.IO) { searchRepository.saveSettingsAsync(normalized) }
            updateSearchSettings(normalized)
            val history = withContext(Dispatchers.IO) { searchRepository.getHistoryAsync() }
            updateSearchHistory(history)
            val retained = withContext(Dispatchers.IO) { searchRepository.getLaunchedTorrentsAsync() }
            updateSearchResults(if (normalized.showLaunchedOnMain) retained else emptyList())
            refreshLibraryState()
            onSaved(normalized)
        }

    fun saveTorrServerSettings(
        settings: TorrServerSettings,
        onFailure: () -> Unit = {},
        onAddressChanged: () -> Unit = {},
        onSaved: (TorrServerSettings) -> Unit = {}
    ) {
        launchOperation("settings", "Не удалось сохранить настройки воспроизведения", onFailure) {
            val saved = withContext(Dispatchers.IO) { torrServerSettingsRepository.saveSettingsAsync(settings) }
            val addressChanged = saved.url != _torrServerState.value.url
            updateTorrServerSettings(saved)
            if (addressChanged) onAddressChanged()
            onSaved(saved)
        }
    }

    fun normalizeTorrServerUrl(url: String?): String =
        torrServerSettingsRepository.normalizeUrl(url)

    fun updateAuth(sessionData: SessionRepository.SessionData) {
        _authState.update {
            it.copy(
                cookies = sessionData.cookies,
                userAgent = sessionData.userAgent.orEmpty().ifEmpty { System.getProperty("http.agent").orEmpty() },
                authenticated = RuTrackerPagePolicy.hasSessionCookies(sessionData.cookies)
            )
        }
    }

    fun setRuTrackerSiteCheckState(checking: Boolean, available: Boolean? = null, problem: String? = null,
        source: SourceSearchMode = selectedSource) {
        val check = SourceCheck(checking, available, problem)
        sourceChecks.update { it + (source to check) }
        _authState.update {
            val authenticated = when {
                source != SourceSearchMode.HTML -> it.authenticated
                problem == RuTrackerAvailabilityPolicy.LOGIN_REQUIRED -> false
                !checking && available == true && problem == null -> RuTrackerPagePolicy.hasSessionCookies(it.cookies)
                else -> it.authenticated
            }
            val auth = it.copy(authenticated = authenticated)
            if (source == it.source) auth.withSourceCheck(source, check) else auth
        }
    }

    fun updateSearchQuery(query: String?) {
        _searchState.update { it.copy(query = query.orEmpty()) }
    }

    fun updateSearchHistory(history: List<String>?) {
        _searchState.update { it.copy(history = history.orEmpty()) }
    }

    fun updateSearchSettings(settings: SearchSettings?) {
        _settingsState.update { it.copy(search = settings?.normalized() ?: SearchSettings()) }
    }

    fun updateSearchProgress(inProgress: Boolean, status: String?) {
        _searchState.update { it.copy(inProgress = inProgress, status = status) }
    }

    fun updateSearchResults(results: List<TorrentItem>?) {
        _searchState.update { it.copy(results = results.orEmpty()) }
    }

    suspend fun getSavedTorrent(item: TorrentItem): SavedTorrent? = withContext(Dispatchers.IO) {
        searchRepository.getSavedTorrentAsync(item)
    }

    suspend fun savePreparedTorrent(item: TorrentItem, content: SavedTorrent, status: WatchStatus? = null) {
        storageMutex.withLock {
            val retained = withContext(Dispatchers.IO) {
                searchRepository.savePreparedTorrentAsync(item, content, status)
                searchRepository.getLaunchedTorrentsAsync()
            }
            lastResultsLoaded = true
            updateSearchResults(if (settingsState.value.search.showLaunchedOnMain) retained else emptyList())
            refreshLibraryState()
        }
    }

    private suspend fun refreshLibraryState(): Boolean {
        val library = withContext(Dispatchers.IO) { searchRepository.getLibrary() }
        _searchState.update { it.copy(library = library.entries, libraryFolders = library.folders, libraryLoading = false) }
        if (library.incomplete) errorMessages.trySend("Часть медиатеки не удалось прочитать. Показаны доступные записи.")
        return library.incomplete
    }

    fun refreshTorrentLibrary() {
        _searchState.update { it.copy(libraryLoading = true) }
        launchOperation("read", "Не удалось загрузить историю торрентов", onFailure = {
            _searchState.update { it.copy(libraryLoading = false) }
        }) { refreshLibraryState() }
    }

    internal fun toggleTorrentFavorite(item: TorrentItem, onSaved: (Boolean) -> Unit) {
        launchOperation("favorite", "Не удалось изменить избранное") {
            val favorite = withContext(Dispatchers.IO) { searchRepository.toggleTorrentFavoriteAsync(item) }
            refreshRecentAndLibrary()
            onSaved(favorite)
        }
    }

    private suspend fun refreshRecentAndLibrary() {
        val recent = withContext(Dispatchers.IO) { searchRepository.getLaunchedTorrentsAsync() }
        updateSearchResults(if (settingsState.value.search.showLaunchedOnMain) recent else emptyList())
        refreshLibraryState()
    }

    internal fun refreshOpenedItems() {
        launchOperation("write", "Не удалось обновить историю открытий") {
            refreshRecentAndLibrary()
        }
    }

    fun removeTorrent(item: TorrentItem, onRemoved: () -> Unit = {}) {
        launchOperation("clear", "Не удалось удалить торрент из истории") {
            withContext(Dispatchers.IO) { searchRepository.removeTorrentAsync(item) }
            refreshRecentAndLibrary()
            onRemoved()
        }
    }

    fun setResultsResumable(available: Boolean) {
        _searchState.update { it.copy(canResumeResults = available) }
    }

    fun setMainContentFocusBlocked(blocked: Boolean) {
        _searchState.update { it.copy(mainContentFocusBlocked = blocked) }
    }

    fun updateTorrServerUrl(url: String?) {
        val resolved = url.orEmpty().ifEmpty { AppConfig.DEFAULT_TORR_SERVER_URL }
        updateTorrServerSettings(_settingsState.value.torrServer.copy(url = resolved))
    }

    fun updateTorrServerSettings(settings: TorrServerSettings?) {
        val safeSettings = settings ?: TorrServerSettings()
        _settingsState.update { it.copy(torrServer = safeSettings) }
        _torrServerState.update {
            if (it.url == safeSettings.url) it
            else it.copy(url = safeSettings.url, available = null, localServerNotResponding = false)
        }
    }

    fun setTorrServerTesting(
        testing: Boolean,
        available: Boolean? = _torrServerState.value.available,
        localServerNotResponding: Boolean = available == false && _torrServerState.value.localServerNotResponding
    ) {
        _torrServerState.update {
            it.copy(testingConnection = testing, available = available, localServerNotResponding = localServerNotResponding)
        }
    }

    fun setTorrentAdding(inProgress: Boolean, title: String? = null) {
        _torrServerState.update { it.copy(addingTorrent = inProgress, currentTorrentTitle = title) }
    }

    class Factory(
        private val authRepository: AuthRepository,
        private val searchRepository: SearchRepository,
        private val torrServerSettingsRepository: TorrServerSettingsRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MovieQViewModel::class.java)) {
                return MovieQViewModel(authRepository, searchRepository, torrServerSettingsRepository) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
