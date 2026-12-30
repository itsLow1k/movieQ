package ru.movieq.tv

import ru.movieq.tv.ui.common.isTouchDevice
import ru.movieq.tv.ui.common.touchInsets
import ru.movieq.tv.Metrics
import android.Manifest
import android.content.Intent
import kotlinx.coroutines.flow.first
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.config.AppConfig
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.hdrezka.HdRezkaActivity
import ru.movieq.tv.di.AppContainer
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.data.torrserver.TorrServerClient
import ru.movieq.tv.ui.web.WebCursorController
import ru.movieq.tv.ui.web.WebPanelFocus
import ru.movieq.tv.ui.auth.AuthWebViewController
import ru.movieq.tv.ui.auth.CookieSettingsDialogController
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.main.MovieQLaunchPreview
import ru.movieq.tv.ui.main.VoiceSearchController
import ru.movieq.tv.ui.search.SearchController
import ru.movieq.tv.ui.settings.AppUpdateSettings
import ru.movieq.tv.ui.settings.SettingsController
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.ui.torrserver.TorrServerController
import ru.movieq.tv.ui.torrserver.TorrServeAppLauncher
import ru.movieq.tv.ui.common.ClipboardTextProvider
import ru.movieq.tv.ui.common.TvConfirmKeyGuard

internal class RelatedSearchActivity : MainActivity()

open class MainActivity : ComponentActivity(),
    MainScreenView.Callback,
    AuthWebViewController.Callback,
    CookieSettingsDialogController.Callback,
    SearchController.Callback,
    SettingsController.Callback,
    TorrServerController.Callback {

    private val voiceSearchController by lazy {
        VoiceSearchController(this, onResult = { text ->
            mainScreenView.setSearchQuery(text)
            mainScreenView.focusSearchButton()
        }, onStateChanged = { mainScreenView.setVoiceSearchState(it) },
            onClosed = { mainScreenView.focusVoiceButton() })
    }
    private val microphonePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            voiceSearchController.start()
        } else {
            Toast.makeText(this, "Для голосового ввода разрешите доступ к микрофону", Toast.LENGTH_LONG).show()
            mainScreenView.focusVoiceButton()
        }
    }

    internal fun knownSearchProblem(source: SourceSearchMode): String? {
        val auth = viewModel.sourceAuth(source)
        return when {
            auth.ruTrackerSiteChecking -> "Идёт проверка"
            auth.ruTrackerLoginRequired || auth.hdRezkaLoginRequired -> "Требуется вход"
            auth.ruTrackerChallengeRequired -> "Требуется проверка сайта"
            auth.ruTrackerSiteAvailable == false -> "Недоступен"
            else -> null
        }
    }

    private val related get() = this is RelatedSearchActivity
    private var preparingCard by mutableStateOf(false)

    private val hdRezkaLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        mainScreenView.restoreHdRezkaTileFocus()
        mainScreenView.restoreLibraryIfNeeded()
        val address = result.data?.getStringExtra(HdRezkaActivity.EXTRA_LOGIN_ORIGIN)
        if (related && result.data?.getBooleanExtra("interrupted", false) == true) {
            mainScreenView.focusSearchInput()
            return@registerForActivityResult
        }
        if (related && address == null) {
            finish()
            return@registerForActivityResult
        }
        if (result.resultCode == RESULT_OK && address != null &&
            viewModel.selectedSource == SourceSearchMode.HD_REZKA &&
            address in appContainer.appPreferences.hdRezkaOrigins) {
            settingsController.requireHdRezkaLogin(address)
            mainScreenView.openSourceLogin { settingsController.showHdRezkaLogin(address) }
        }
    }

    override fun onVoiceSearchRequested() {
        Metrics.hit(Metric.VOICE)
        if (voiceSearchController.state != VoiceSearchController.State.IDLE) {
            voiceSearchController.close()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voiceSearchController.start()
        } else {
            microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private lateinit var appContainer: AppContainer
    private lateinit var viewModel: MovieQViewModel
    private var lastCookies = ""
    private var userAgent: String? = null
    private val confirmKeyGuard = TvConfirmKeyGuard()
    private var lastBackPressedAt = 0L
    private var exitInProgress = false
    private var restoreSearchFocusOnResume = false
    private var reopenSettingsAfterCookieDialog = false
    private var reopenSettingsAfterLogin = false
    private var domainChallengeSite: RuTrackerSite? = null
    private lateinit var mainScreenView: MainScreenView
    private lateinit var authController: AuthWebViewController
    private lateinit var cookieSettingsController: CookieSettingsDialogController
    private lateinit var searchController: SearchController
    private lateinit var torrServerController: TorrServerController
    private lateinit var settingsController: SettingsController
    private lateinit var torrServerClient: TorrServerClient
    private lateinit var torrServeAppLauncher: TorrServeAppLauncher
    private var serverAppResumePending = false
    private var torrentHandoffPending = false
    private lateinit var webCursorController: WebCursorController
    private var showLaunchPreview by mutableStateOf(false)
    private val appUpdate by lazy { AppUpdateSettings(this, lifecycleScope) }

    private var awaitingTerms = false
    private var hasResumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_MovieQ)
        super.onCreate(savedInstanceState)
        awaitingTerms = !TermsActivity.requireAcceptance(this)
        if (awaitingTerms) return
        if (!related && savedInstanceState == null) ru.movieq.tv.data.settings.SourceDirectory.refresh(this)
        Metrics.start(this, !related && savedInstanceState == null)
        showLaunchPreview = !related && savedInstanceState == null
        torrServeAppLauncher = TorrServeAppLauncher(this)
        if (savedInstanceState?.getBoolean(TORRSERVE_PERMISSION_PENDING) == true) {
            torrServeAppLauncher.restorePermissionRequest()
        }
        AppErrorLogger.log("MainActivity", "onCreate")
        setupWindow()
        createDependencies()
        if (related) {
            viewModel.temporarySearch = true
            val target = SourceSearchMode.entries.first { it.name == intent.getStringExtra("target") }
            viewModel.selectSource(target, false)
            viewModel.updateSearchQuery(intent.getStringExtra("query"))
        }
        (savedInstanceState?.getString(SEARCH_QUERY_STATE) ?: intent.getStringExtra(SEARCH_QUERY_STATE))
            ?.let(viewModel::updateSearchQuery)
        intent.removeExtra(SEARCH_QUERY_STATE)
        viewModel.attachScreen()
        showMainScreen()
        onBackPressedDispatcher.addCallback(this) { handleBack() }
        if (!related && savedInstanceState == null) {
            appUpdate.checkOnLaunch {
                snapshotFlow { !showLaunchPreview }.first { it }
                lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            }
        }
        if (intent.getBooleanExtra(SHOW_ACCOUNT_SETTINGS, false)) {
            intent.removeExtra(SHOW_ACCOUNT_SETTINGS)
            val showServers = intent.getBooleanExtra(SHOW_SOURCE_SERVERS, false)
            intent.removeExtra(SHOW_SOURCE_SERVERS)
            val settingsSource = intent.getStringExtra(SETTINGS_SOURCE)
            intent.removeExtra(SETTINGS_SOURCE)
            // Let the main Compose/AndroidView hierarchy finish its first layout before
            // inserting the settings view after a domain change.
            requireRoot().doOnLayout { view ->
                view.post {
                    if (!isFinishing && !isDestroyed) {
                        val source = SourceSearchMode.entries.firstOrNull { it.name == settingsSource }
                            ?: viewModel.selectedSource
                        settingsController.showAccount(source)
                        if (showServers) settingsController.showSourceServers()
                        if (source == SourceSearchMode.HTML && source != viewModel.selectedSource) {
                            settingsController.checkRuTrackerAvailability(showToast = false, source = source)
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.errors.collect { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
            }
        }
        restoreSession()
        scheduleStartupSourceCheck()
        if (related && viewModel.selectedSource == SourceSearchMode.JACRED &&
            appContainer.appPreferences.jacRedUrl.isBlank()) {
            requireRoot().post {
                settingsController.showAccount(SourceSearchMode.JACRED)
                settingsController.showSourceServers()
            }
        } else if ((related || intent.hasExtra(TRIED_TRACKERS)) && savedInstanceState == null &&
            !intent.getBooleanExtra("skipAutoSearch", false)) {
            val confirmed = viewModel.searchState.value.query
            lifecycleScope.launch {
                val ready = kotlinx.coroutines.withTimeoutOrNull(30_000) {
                    viewModel.authState.first { !it.ruTrackerSiteChecking &&
                        (it.ruTrackerSiteAvailable != null || it.ruTrackerSiteProblem != null) }
                }
                if (confirmed != viewModel.searchState.value.query || isFinishing || settingsController.isShowing() ||
                    searchController.isResultsShowing() || viewModel.cardItem != null) return@launch
                if (ready != null && ready.ruTrackerSearchAvailable) {
                    val tried = intent.getStringArrayListExtra(TRIED_TRACKERS).orEmpty().toSet()
                    if (tried.isNotEmpty() && viewModel.selectedSource == SourceSearchMode.HTML) {
                        searchController.search(confirmed, tried)
                    } else onSearchRequested(confirmed)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (awaitingTerms) return super.onSaveInstanceState(outState)
        outState.putString(SEARCH_QUERY_STATE, viewModel.searchState.value.query)
        outState.putBoolean(TORRSERVE_PERMISSION_PENDING, torrServeAppLauncher.waitingForPermission)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        if (awaitingTerms) return super.onStop()
        Metrics.flush()
        voiceSearchController.destroy()
        super.onStop()
    }

    override fun onDestroy() {
        if (awaitingTerms) return super.onDestroy()
        torrServeAppLauncher.close()
        voiceSearchController.destroy()
        if (::authController.isInitialized) authController.destroy()
        if (::settingsController.isInitialized) settingsController.destroyRuTrackerAvailabilityCheck()
        AppErrorLogger.log("MainActivity", "onDestroy")
        searchController.destroy()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (awaitingTerms) return
        searchController.invalidateChangedAddresses()
        // The first load is already queued by initialize(). Refresh after leaving the screen.
        if (hasResumed) {
            mainScreenView.refreshPlaybackProgress()
            viewModel.refreshSearchHistory()
            viewModel.refreshOpenedItems()
        }
        hasResumed = true
        if (!related && viewModel.selectedSource == SourceSearchMode.HD_REZKA) {
            viewModel.setResultsResumable((application as MovieQApp).hdRezkaResults != null)
        }
        torrServeAppLauncher.onResume()
        val refreshTorrServer = serverAppResumePending || torrentHandoffPending
        if (serverAppResumePending) {
            serverAppResumePending = false
            if (settingsController.isShowing()) settingsController.restoreFocusAfterServerApp()
            else mainScreenView.restoreFocusAfterSettings()
        }
        if (refreshTorrServer) {
            torrentHandoffPending = false
            settingsController.checkTorrServerAvailability(showToast = false, restart = true, retryLocal = true)
        }
        if (restoreSearchFocusOnResume) {
            restoreSearchFocusOnResume = false
            restoreBrowseFocus()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (awaitingTerms) return
        if (hasFocus && restoreSearchFocusOnResume) {
            restoreSearchFocusOnResume = false
            requireRoot().post {
                restoreBrowseFocus()
            }
        }
    }

    private fun setupWindow() {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (isTouchDevice()) {
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        } else {
            WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun createDependencies() {
        appContainer = AppContainer(this)
        viewModel = ViewModelProvider(
            this,
            MovieQViewModel.Factory(
                appContainer.authRepository,
                appContainer.searchRepository,
                appContainer.torrServerSettingsRepository
            )
        )[MovieQViewModel::class.java]
        viewModel.initialize()
        webCursorController = WebCursorController(this)
        webCursorController.setPanelFocusProvider(
            WebPanelFocus(
                searchController = ::searchControllerOrNull,
                authController = ::authControllerOrNull,
                currentFocus = { currentFocus }
            )
        )
    }

    private fun showMainScreen() {
        mainScreenView = MainScreenView(this, viewModel.authState, viewModel.searchState, viewModel.torrServerState, this)
        val mainView = mainScreenView.build()
        setContent {
            Box(Modifier.fillMaxSize().touchInsets()) {
                AndroidView(factory = { mainView }, modifier = Modifier.fillMaxSize())
                val item = viewModel.cardItem
                if (item != null && !preparingCard) {
                    ru.movieq.tv.ui.main.TorrentCard(item, viewModel::refreshOpenedItems, close = {
                        viewModel.cardItem = null
                        requireRoot().post { restoreBrowseFocus() }
                    }) { torrent ->
                        torrServerController.openTorrent(torrent)
                        preparingCard = torrServerController.isAddInProgress()
                    }
                }
                if (showLaunchPreview) {
                    MovieQLaunchPreview(onFinished = { showLaunchPreview = false })
                }
                appUpdate.Content()
            }
        }

        authController = AuthWebViewController(this, requireRoot(), webCursorController, appContainer.sessionRepository, lifecycleScope, this)
        cookieSettingsController = CookieSettingsDialogController(
            this,
            requireRoot(),
            appContainer.sessionRepository,
            ClipboardTextProvider(this),
            lifecycleScope,
            this
        )
        searchController = SearchController(
            this,
            requireRoot(),
            lifecycleScope,
            appContainer.searchRepository,
            appContainer.authRepository,
            appContainer.parser,
            appContainer.searchService,
            appContainer.sessionManager,
            appContainer.urlBuilder,
            appContainer.torrentSorter,
            webCursorController,
            viewModel,
            this
        )
        setupPlaybackAndSettings()
        searchController.restoreSnapshots()
        if (!searchController.isResultsShowing()) mainScreenView.focusInitial()
    }

    private fun setupPlaybackAndSettings() {
        torrServerClient = TorrServerClient(object : TorrServerClient.BaseUrlProvider {
            override fun getTorrServerUrl(): String = viewModel.torrServerState.value.url
        }, object : TorrServerClient.TimeoutProvider {
            override fun getConnectTimeoutMs(): Long = viewModel.settingsState.value.torrServer.connectTimeoutMs

            override fun getReadTimeoutMs(): Long = viewModel.settingsState.value.torrServer.readTimeoutMs
        })
        val useCase = appContainer.createPlaybackUseCase { userAgent }
        torrServerController = TorrServerController(
            this,
            requireRoot(),
            lifecycleScope,
            useCase,
            viewModel,
            this
        )
        settingsController = SettingsController(
            this,
            requireRoot(),
            lifecycleScope,
            viewModel,
            appContainer.sessionRepository,
            torrServerClient,
            this,
            appUpdate
        )
        scheduleStartupTorrServerCheck()
    }

    private fun scheduleStartupTorrServerCheck() {
        lifecycleScope.launch {
            viewModel.awaitInitialTorrServerSettings()
            settingsController.checkTorrServerAvailability(showToast = false, retryLocal = true)
        }
    }

    private fun restoreSession() {
        viewModel.restoreAuth { session ->
            if (isDestroyed || isFinishing) return@restoreAuth
            applySession(session)
        }
    }

    private fun scheduleStartupSourceCheck() {
        val startupSource = viewModel.selectedSource
        lifecycleScope.launch {
            // Let the home screen draw before starting Chromium on Android TV.
            if (!usesAutomaticHdRezkaDomain(startupSource)) delay(STARTUP_SOURCE_CHECK_DELAY_MS)
            if (!viewModel.hasSourceCheck(startupSource)) {
                settingsController.checkRuTrackerAvailability(showToast = false, source = startupSource)
            }
        }
    }

    private fun usesAutomaticHdRezkaDomain(source: SourceSearchMode): Boolean =
        source == SourceSearchMode.HD_REZKA && !appContainer.appPreferences.isHdRezkaOriginManuallySelected

    override fun onSourceSelected(source: SourceSearchMode) {
        if (related || source == viewModel.selectedSource) return
        voiceSearchController.close(restoreFocus = false)
        searchController.cancelPendingSourceSearch()
        val canResume = if (source == SourceSearchMode.HD_REZKA) {
            (application as MovieQApp).hdRezkaResults != null
        } else searchController.canResumeResults(source)
        viewModel.selectSource(source, canResume)
        mainScreenView.restoreSourceQuery(viewModel.searchState.value.query)
        if (usesAutomaticHdRezkaDomain(source) || !viewModel.hasSourceCheck(source)) {
            settingsController.checkRuTrackerAvailability(showToast = false, source = source)
        }
    }

    private fun applySession(sessionData: SessionRepository.SessionData) {
        if (isDestroyed || isFinishing) return
        lastCookies = sessionData.cookies
        userAgent = sessionData.userAgent
        viewModel.updateAuth(sessionData)
        mainScreenView.showAuthenticated(sessionData.hasCookies())
        searchController.bind(mainScreenView, userAgent)
    }

    override fun onSettingsRequested() {
        Metrics.hit(Metric.SETTINGS)
        voiceSearchController.close(restoreFocus = false)
        settingsController.show()
    }

    override fun onTorrServeAppRequested() {
        voiceSearchController.close(restoreFocus = false)
        serverAppResumePending = true
        if (!torrServeAppLauncher.open(viewModel.settingsState.value.torrServer.externalPackage)) {
            serverAppResumePending = false
            if (settingsController.isShowing()) settingsController.restoreFocusAfterServerApp()
            else mainScreenView.restoreFocusAfterSettings()
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::mainScreenView.isInitialized) mainScreenView.onUserInteraction()
    }

    override fun onAccountSettingsRequested() {
        voiceSearchController.close(restoreFocus = false)
        val row = when (viewModel.selectedSource) {
            SourceSearchMode.HTML -> "domain"
            SourceSearchMode.JACRED -> "jacRedUrl"
            SourceSearchMode.HD_REZKA -> "hdRezkaOrigin"
            SourceSearchMode.RUTOR -> "rutorOrigin"
        }
        settingsController.returnToAccountRow(row)
    }

    override fun onHdRezkaLoginRequested() {
        voiceSearchController.close(restoreFocus = false)
        settingsController.showHdRezkaLogin()
    }

    override fun onResumeResultsRequested() {
        voiceSearchController.close(restoreFocus = false)
        if (viewModel.selectedSource == SourceSearchMode.HD_REZKA) {
            val results = (application as MovieQApp).hdRezkaResults
            if (results == null) {
                viewModel.setResultsResumable(false)
                return
            }
            hdRezkaLauncher.launch(Intent(this, HdRezkaActivity::class.java)
                .putExtra(HdRezkaActivity.EXTRA_QUERY, results.query)
                .putExtra(HdRezkaActivity.EXTRA_RESUME_RESULTS, true))
            return
        }
        searchController.reopenResults()
    }

    override fun onLibraryRequested() = viewModel.refreshTorrentLibrary()
    override fun onTorrentFavoriteRequested(item: TorrentItem) = viewModel.toggleTorrentFavorite(item) { }
    override fun onTorrentRemovalRequested(item: TorrentItem) = viewModel.removeTorrent(item)

    private fun restoreBrowseFocus() {
        preparingCard = false
        if (viewModel.cardItem != null) return
        if (!mainScreenView.restoreLibraryIfNeeded()) searchController.restoreResultsFocus()
    }

    override fun onSearchRequested(query: String?) {
        voiceSearchController.close(restoreFocus = false)
        mainScreenView.setSearchQuery(query)
        val auth = viewModel.authState.value
        if (auth.source == SourceSearchMode.HTML && !auth.ruTrackerReady && !auth.ruTrackerChallengeRequired) {
            onRuTrackerChallengeRequested()
            return
        }
        if (auth.hdRezkaMode) {
            if (!auth.ruTrackerSearchAvailable) {
                if (!auth.ruTrackerSiteChecking && auth.hdRezkaLoginRequired) {
                    mainScreenView.openSourceLogin(::onHdRezkaLoginRequested)
                }
                return
            }
            val title = query?.trim().orEmpty()
            if (title.isEmpty()) {
                Toast.makeText(this, "Введите название фильма или сериала", Toast.LENGTH_SHORT).show()
                return
            }
            if (!related) (application as MovieQApp).hdRezkaResults = null
            viewModel.setResultsResumable(false)
            viewModel.saveSearchQuery(title)
            hdRezkaLauncher.launch(Intent(this, HdRezkaActivity::class.java).putExtra(HdRezkaActivity.EXTRA_QUERY, title).putExtra("related", related))
            return
        }
        searchController.search(query)
    }

    override fun onSearchQueryChanged(query: String) {
        viewModel.updateSearchQuery(query)
    }

    override fun onHistoryQuerySelected(query: String?) {
        onSearchRequested(query)
    }

    override fun onRemoveHistoryQuery(query: String) {
        viewModel.clearSearchHistory(query)
    }

    override fun onClearHistoryRequested() {
        searchController.clearHistory()
    }

    override fun onTorrentSelected(item: TorrentItem?) {
        if (item?.source == TorrentSource.HD_REZKA) {
            hdRezkaLauncher.launch(HdRezkaActivity.libraryIntent(this, item))
        } else {
            if (item != null) Metrics.hit(Metric.TORRENT)
            viewModel.cardItem = item
        }
    }

    override fun onContinueWatching(item: TorrentItem) {
        if (item.source == TorrentSource.HD_REZKA) {
            hdRezkaLauncher.launch(HdRezkaActivity.libraryIntent(this, item, continueWatching = true))
        } else {
            onTorrentSelected(item)
        }
    }

    override fun onTorrServerActivityStarted() {
        Metrics.hit(Metric.HANDOFF)
        torrentHandoffPending = true
        restoreSearchFocusOnResume = true
    }

    override fun onTorrServerAppUnavailable() {
        Metrics.hit(Metric.TORRENT_ERROR)
        Metrics.failure(FailureAt.HANDOFF, reason = FailureKind.MISSING)
        onTorrServerCancelled()
        torrServeAppLauncher.showInstallOffer()
    }

    override fun onTorrServerCancelled() {
        requireRoot().post {
            restoreBrowseFocus()
        }
    }

    override fun onAuthCompleted(cookies: String?, userAgent: String?) {
        viewModel.setMainContentFocusBlocked(false)
        val returnToSettings = reopenSettingsAfterLogin
        if (returnToSettings) {
            reopenSettingsAfterLogin = false
            requireRoot().post {
                if (!isDestroyed && !isFinishing) settingsController.returnToAccountRow("login", SourceSearchMode.HTML)
            }
        }
        viewModel.saveAuth(cookies, userAgent) {
            if (!isDestroyed && !isFinishing) {
                applySessionAndCheckAvailability(it)
                if (!returnToSettings) mainScreenView.restoreFocusAfterSettings()
                Toast.makeText(this, "Сессия RuTracker сохранена", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onSearchSessionUpdated(cookies: String?, userAgent: String?) {
        viewModel.syncAuthFromCookieManager(userAgent) { session ->
            applySession(session)
            if (session.hasCookies()) viewModel.setRuTrackerSiteCheckState(false, true, source = SourceSearchMode.HTML)
        }
    }

    override fun onAuthCancelled() {
        viewModel.setMainContentFocusBlocked(false)
        val challengeSite = domainChallengeSite
        if (challengeSite != null) {
            domainChallengeSite = null
            appContainer.sessionRepository.flushCookies()
            settingsController.showAccount(SourceSearchMode.HTML)
            settingsController.showSourceServers()
            settingsController.checkRuTrackerAvailability(showToast = false, restart = true, source = SourceSearchMode.HTML)
            return
        }
        if (viewModel.sourceAuth(SourceSearchMode.HTML).ruTrackerChallengeRequired) {
            appContainer.sessionRepository.flushCookies()
            settingsController.checkRuTrackerAvailability(showToast = false, restart = true, source = SourceSearchMode.HTML)
        }
        if (reopenSettingsAfterLogin) {
            reopenSettingsAfterLogin = false
            settingsController.returnToAccountRow("login", SourceSearchMode.HTML)
            return
        }
        if (related) finish() else mainScreenView.focusInitial()
    }

    override fun onAuthCleared() {
        viewModel.clearAuthSettings {
            if (!isDestroyed && !isFinishing) {
                applySessionAndCheckAvailability(it)
                Toast.makeText(this, "Cookies очищены", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applySessionAndCheckAvailability(session: SessionRepository.SessionData) {
        if (isDestroyed || isFinishing) return
        applySession(session)
        settingsController.checkRuTrackerAvailability(showToast = false, restart = true, source = SourceSearchMode.HTML)
    }

    override fun onLoginRequestedFromSettings() {
        reopenSettingsAfterLogin = true
        openRuTrackerLogin()
    }

    private fun openRuTrackerLogin() {
        viewModel.setMainContentFocusBlocked(true)
        authController.openLoginWebView(verifySearch = viewModel.sourceAuth(SourceSearchMode.HTML).ruTrackerChallengeRequired)
    }

    override fun onDomainChallengeRequested(site: RuTrackerSite) {
        domainChallengeSite = site
        viewModel.setMainContentFocusBlocked(true)
        authController.openLoginWebView(site)
    }

    override fun onRuTrackerChallengeRequested() {
        voiceSearchController.close(restoreFocus = false)
        openRuTrackerLogin()
    }

    override fun onCookieSettingsRequestedFromSettings() {
        reopenSettingsAfterCookieDialog = true
        viewModel.setMainContentFocusBlocked(true)
        cookieSettingsController.show(lastCookies, userAgent)
    }

    override fun onRuTrackerSiteChanged(site: RuTrackerSite, showSourceServers: Boolean) {
        openRuTrackerDomain(site, reopenSettings = true, showSourceServers = showSourceServers)
    }

    override fun onRuTrackerDomainFallback(site: RuTrackerSite, reopenSettings: Boolean, showSourceServers: Boolean) {
        openRuTrackerDomain(site, reopenSettings, showSourceServers)
    }

    override suspend fun retryTrackerSearch(query: String, excluded: Set<String>): Boolean {
        val tried = excluded + appContainer.appPreferences.ruTrackerSite.host
        val site = settingsController.findTrackerBackup(tried) ?: return false
        if (isFinishing || isDestroyed || viewModel.selectedSource != SourceSearchMode.HTML ||
            settingsController.isShowing() || query != viewModel.searchState.value.query.trim()) return false
        openRuTrackerDomain(site, false, false, ArrayList(tried))
        return true
    }

    private fun openRuTrackerDomain(site: RuTrackerSite, reopenSettings: Boolean, showSourceServers: Boolean,
        tried: ArrayList<String>? = null) {
        if (isFinishing || isDestroyed) return
        appContainer.appPreferences.saveRuTrackerSite(site)
        startActivity(Intent(this, javaClass)
            .putExtra("target", viewModel.selectedSource.name)
            .putExtra("skipAutoSearch", tried == null)
            .apply { if (tried != null) putStringArrayListExtra(TRIED_TRACKERS, tried) }
            .putExtra(SEARCH_QUERY_STATE, viewModel.searchState.value.query)
            .putExtra(SHOW_ACCOUNT_SETTINGS, reopenSettings)
            .putExtra(SETTINGS_SOURCE, settingsController.editedSource.name)
            .putExtra(SHOW_SOURCE_SERVERS, showSourceServers))
        finish()
    }

    override fun onApiServerChanged(source: SourceSearchMode) {
        searchController.invalidateResults(source)
    }

    override fun onSettingsClosed() {
        mainScreenView.refreshPlaybackProgress()
        if (related && viewModel.selectedSource == SourceSearchMode.JACRED &&
            appContainer.appPreferences.jacRedUrl.isBlank()) {
            finish()
            return
        }
        mainScreenView.restoreFocusAfterSettings()
    }

    override fun onClosed() {
        viewModel.setMainContentFocusBlocked(false)
        if (reopenSettingsAfterCookieDialog) {
            reopenSettingsAfterCookieDialog = false
            settingsController.returnToAccountRow("cookies", SourceSearchMode.HTML)
        } else {
            mainScreenView.restoreFocusAfterSettings()
        }
    }

    @Suppress("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (awaitingTerms) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) showLaunchPreview = false
        if (confirmKeyGuard.shouldConsume(event)) return true
        if (webCursorController.handleGlobalKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleBack() {
        showLaunchPreview = false
        if (voiceSearchController.state != VoiceSearchController.State.IDLE) {
            voiceSearchController.close()
            return
        }
        if (mainScreenView.closeHelpIfShowing()) return
        if (torrServerController.isAddInProgress()) {
            // onCancelRequested() уже вызывает callback.onTorrServerCancelled(), который сам
            // восстанавливает фокус в списке результатов — повторный прямой вызов здесь был
            // избыточным и мог приводить к двойному запросу фокуса.
            torrServerController.onCancelRequested()
            return
        }

        if (cookieSettingsController.isShowing()) {
            cookieSettingsController.close()
            return
        }
        if (::settingsController.isInitialized && settingsController.isShowing()) {
            settingsController.handleBackPressed()
            return
        }
        if ((searchController.isChallengeShowing() || authController.getWebView() != null) &&
            webCursorController.returnToPanelOnBack()) return
        if (domainChallengeSite != null && authController.handleBackPressed()) return
        if (searchController.isChallengeShowing()) {
            searchController.closeChallenge(true)
            return
        }
        if (searchController.isResultsShowing()) {
            if (searchController.handleResultsBackPressed()) return
            searchController.closeResults()
            return
        }
        if (authController.handleBackPressed()) return
        if (related) {
            finish()
            return
        }
        confirmExit()
    }

    private fun confirmExit() {
        if (torrServerController.isAddInProgress() ||
            cookieSettingsController.isShowing() ||
            searchController.isChallengeShowing() ||
            searchController.isResultsShowing() ||
            authController.isShowing()
        ) {
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (exitInProgress) return
        if (now - lastBackPressedAt < AppConfig.EXIT_CONFIRM_WINDOW_MS) {
            exitInProgress = true
            viewModel.prepareForExit(onFailure = {
                exitInProgress = false
                lastBackPressedAt = 0L
            }) { if (!isDestroyed && !isFinishing) finish() }
        } else {
            lastBackPressedAt = now
            Toast.makeText(this, R.string.toast_press_back_again_to_exit, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requireRoot() = requireNotNull(mainScreenView.getRoot()) { "Main screen root is not built" }

    private fun searchControllerOrNull(): SearchController? =
        if (::searchController.isInitialized) searchController else null

    private fun authControllerOrNull(): AuthWebViewController? =
        if (::authController.isInitialized) authController else null

    private companion object {
        private const val SHOW_ACCOUNT_SETTINGS = "show_account_settings"
        private const val SHOW_SOURCE_SERVERS = "show_source_servers"
        private const val SETTINGS_SOURCE = "settings_source"
        // Only a restart initiated in this process may automatically replay a home search.
        private val TRIED_TRACKERS = "tried_trackers_" + java.util.UUID.randomUUID()
        private const val SEARCH_QUERY_STATE = "search_query"
        private const val TORRSERVE_PERMISSION_PENDING = "torrserve_permission_pending"
        private const val STARTUP_SOURCE_CHECK_DELAY_MS = 700L
    }
}
