package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.isTouchDevice
import ru.movieq.tv.Metrics
import ru.movieq.tv.Metric
import android.app.Activity
import androidx.compose.ui.input.key.onPreviewKeyEvent
import ru.movieq.tv.data.TorrentHistoryStore
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ru.movieq.tv.R
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.data.source.hdrezka.SavedViewing
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.ui.common.SourceConnectionSpinner
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.SearchUiState
import ru.movieq.tv.ui.state.TorrServerUiState
import ru.movieq.tv.ui.theme.newYearThemeEnabled
import ru.movieq.tv.ui.theme.newYearTrim
import ru.movieq.tv.ui.theme.santaHat
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors

private val HomeViewportScroll = object : BringIntoViewSpec {}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeScrollColumn(
    modifier: Modifier,
    verticalArrangement: Arrangement.Vertical,
    content: @Composable ColumnScope.() -> Unit
) {
    val childScroll = LocalBringIntoViewSpec.current
    // The TV pivot can keep shifting the viewport when the text field asks to reveal its cursor.
    // Only the vertical home viewport should leave already visible content in place.
    CompositionLocalProvider(LocalBringIntoViewSpec provides HomeViewportScroll) {
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = verticalArrangement) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides childScroll) { content() }
        }
    }
}

class MainScreenView(
    private val activity: Activity,
    private val authState: StateFlow<AuthUiState>,
    private val searchState: StateFlow<SearchUiState>,
    private val torrServerState: StateFlow<TorrServerUiState>,
    private val callback: Callback
) {
    interface Callback {
        fun onSourceSelected(source: SourceSearchMode) = Unit
        fun onAccountSettingsRequested() = onSettingsRequested()
        fun onResumeResultsRequested() = Unit
        fun onLibraryRequested() = Unit
        fun onTorrentFavoriteRequested(item: TorrentItem) = Unit
        fun onTorrentRemovalRequested(item: TorrentItem) = Unit
        fun onRuTrackerChallengeRequested() = onSettingsRequested()
        fun onHdRezkaLoginRequested() = onSettingsRequested()
        fun onTorrServeAppRequested() = Unit
        fun onSettingsRequested()
        fun onVoiceSearchRequested()
        fun onSearchRequested(query: String?)
        fun onSearchQueryChanged(query: String) = Unit
        fun onHistoryQuerySelected(query: String?)
        fun onClearHistoryRequested()
        fun onRemoveHistoryQuery(query: String) {}
        fun onTorrentSelected(item: TorrentItem?)
        fun onContinueWatching(item: TorrentItem) = onTorrentSelected(item)
    }

    private val focus = HomeFocus()
    private val posterLoader by lazy { PosterServices.get(activity).home }
    private val preferences by lazy { ru.movieq.tv.data.AppPreferences(activity) }
    private val viewingProgress by lazy { HdRezkaProgress(activity) }
    private val sourcePreferences by lazy { SearchSourcePreferences(activity) }
    private val hdRezkaContent by lazy { sourcePreferences.observeHdRezkaContent() }
    private var playbackRevision by mutableIntStateOf(0)
    private var root: FrameLayout? = null
    private var composeView: ComposeView? = null
    private var settingsReturnFocusRequester = focus.settingsButtonFocusRequester
    private var searchPanelHasFocus = false
    // Library updates and playback progress do not invalidate the home screen.
    private val initialSearchState = searchState.value
    private val homeSearchState = searchState.map {
        it.copy(library = emptyList(), libraryFolders = emptyList(), libraryLoading = false)
    }.distinctUntilChanged()

    private var helpVisible by mutableStateOf(false)
    private var sourceMenuVisible by mutableStateOf(false)
    private var selectedHelpTopic by mutableIntStateOf(0)
    private var libraryVisible by mutableStateOf(false)
    private val libraryNavigation = TorrentLibraryNavigation()
    private var restoreLibrary = false
    private var initialSearchFocusPending = true
    private var pendingSettingsFocus by mutableStateOf(false)
    private var hdRezkaTileFocus: FocusRequester? = null
    private var pendingHdRezkaTileFocus by mutableStateOf<FocusRequester?>(null)

    private val homeSearch = HomeSearch(authState, searchState, focus, callback,
        onUserInteraction = ::onUserInteraction, hideKeyboard = ::hideKeyboard, requestComposeFocus = ::requestComposeFocus)

    fun onUserInteraction() { initialSearchFocusPending = false }
    fun refreshPlaybackProgress() { playbackRevision++ }

    private fun openSettingsFrom(requester: FocusRequester, action: () -> Unit) {
        onUserInteraction()
        hideKeyboard()
        settingsReturnFocusRequester = requester
        action()
    }

    fun openSourceLogin(action: () -> Unit) = openSettingsFrom(focus.challengeButtonFocusRequester, action)

    fun restoreLibraryIfNeeded(): Boolean {
        if (!restoreLibrary) return false
        restoreLibrary = false
        libraryVisible = true
        return true
    }

    fun closeHelpIfShowing(): Boolean {
        if (libraryVisible) { closeLibrary(); return true }
        if (sourceMenuVisible) { dismissSourceMenu(); return true }
        if (homeSearch.closeHistoryIfShowing()) return true
        if (!helpVisible) return false
        dismissHelp()
        return true
    }

    private fun dismissSourceMenu() {
        sourceMenuVisible = false
        requestComposeFocus(focus.sourceSelectorFocusRequester)
    }

    private fun dismissHelp() {
        helpVisible = false
        requestComposeFocus(focus.helpButtonFocusRequester)
    }

    private fun closeLibrary() {
        libraryVisible = false
        requestComposeFocus(focus.libraryButtonFocusRequester)
    }

    fun build(): View {
        val frame = FrameLayout(activity).also { root = it }
        val cv = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { MainScreenContent() }
        }.also { composeView = it }
        frame.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return frame
    }

    @Composable
    private fun MainScreenContent() {
        val auth by authState.collectAsStateWithLifecycle()
        val search by homeSearchState.collectAsStateWithLifecycle(initialValue = initialSearchState)
        val blocked = search.mainContentFocusBlocked
        val searchReady = auth.ruTrackerReady && auth.ruTrackerSearchAvailable
        val searchTarget = primaryFocus(auth)
        val shelves = if (auth.hdRezkaMode) {
            val settings by hdRezkaContent.collectAsStateWithLifecycle(remember { sourcePreferences.hdRezkaContentSettings() })
            hdRezkaShelves(settings)
        } else emptyList()
        var restorePanelFocus by remember(searchTarget) { mutableStateOf(searchPanelHasFocus) }
        val startupCheckFinished = !auth.ruTrackerSiteChecking &&
            (auth.ruTrackerSiteAvailable != null || auth.ruTrackerSiteProblem != null)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(blocked, windowFocused, pendingHdRezkaTileFocus, auth.hdRezkaMode) {
            val requester = pendingHdRezkaTileFocus ?: return@LaunchedEffect
            if (blocked || !windowFocused) return@LaunchedEffect
            if (auth.hdRezkaMode) {
                withFrameNanos { }
                requestComposeFocus(requester)
            }
            pendingHdRezkaTileFocus = null
        }
        LaunchedEffect(searchTarget, startupCheckFinished, blocked) {
            if (blocked || helpVisible || libraryVisible || sourceMenuVisible) return@LaunchedEffect
            if (restorePanelFocus || (initialSearchFocusPending && startupCheckFinished)) {
                withFrameNanos { }
                if (!searchState.value.mainContentFocusBlocked) {
                    if (restorePanelFocus || (initialSearchFocusPending && startupCheckFinished)) searchTarget.requestFocus()
                    restorePanelFocus = false
                    if (startupCheckFinished) initialSearchFocusPending = false
                }
            }
        }
        LaunchedEffect(blocked, searchReady) {
            if (blocked || !searchReady) homeSearch.clearPendingVoiceFocus()
        }
        LaunchedEffect(blocked, pendingSettingsFocus, searchTarget) {
            if (blocked || !pendingSettingsFocus) return@LaunchedEffect
            val requester = settingsReturnFocusRequester
            if (requester === focus.challengeButtonFocusRequester && auth.ruTrackerSiteChecking && auth.ruTrackerReady) {
                focus.settingsButtonFocusRequester.requestFocus()
                return@LaunchedEffect
            }
            withFrameNanos { }
            if (searchState.value.mainContentFocusBlocked) return@LaunchedEffect
            val server = torrServerState.value
            val serverRecoveryGone = requester === focus.serverAppFocusRequester &&
                (server.available != false || server.testingConnection)
            (if (requester === focus.challengeButtonFocusRequester || serverRecoveryGone) searchTarget else requester).requestFocus()
            pendingSettingsFocus = false
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(TvScreenColors.background)) {
            // Search results and modal flows cover this view.
            if (!blocked) {
                val server by torrServerState.collectAsStateWithLifecycle()
                val feed by produceState<List<SavedViewing>>(emptyList(), search.results, playbackRevision) {
                    value = withContext(Dispatchers.IO) {
                        if (search.results.isEmpty()) return@withContext emptyList()
                        val fileOnly = search.results.any { it.source != TorrentSource.HD_REZKA } &&
                            preferences.getTorrServerSettingsAsync().addMode == ru.movieq.tv.data.settings.TorrServerAddMode.TORRENT_ONLY
                        continueWatchingFeed(search.results, fileOnly, { viewingProgress.unfinished(it) }) {
                            preferences.playableSavedItems(it, fileOnly)
                        }
                    }
                }
                var selectedKey by remember { mutableStateOf<String?>(null) }
                var previousIndex by remember { mutableIntStateOf(0) }
                var feedFocused by remember { mutableStateOf(false) }
                LaunchedEffect(feed) {
                    if (feedFocused && feed.isEmpty()) {
                        feedFocused = false
                        requestComposeFocus(searchTarget)
                    }
                }
                val current = feed.indexOfFirst { TorrentHistoryStore.libraryKey(it.item) == selectedKey }
                    .takeIf { it >= 0 } ?: previousIndex.coerceAtMost(feed.lastIndex)
                val featured = feed.getOrNull(current)
                val compact = maxWidth < 800.dp
                val narrowHeader = maxWidth < 560.dp
                val compactSearch = maxWidth < 680.dp
                val compactFeature = compactSearch || maxHeight < 600.dp
                val denseHome = featured != null && search.history.isNotEmpty() && maxHeight < 600.dp
                val emptyHome = search.history.isEmpty() && search.results.isEmpty() && shelves.isEmpty()
                val recentTarget = (focus.lastRecent ?: focus.recentShelfFocusRequester).takeIf { search.results.isNotEmpty() }
                val afterHistory = shelves.firstNotNullOfOrNull { it.focusTarget } ?: recentTarget
                val shortScreen = maxHeight < 400.dp
                HomeBackdrop(Modifier.fillMaxWidth().height(if (emptyHome) maxHeight else maxHeight * .66f))
                val newYear = newYearThemeEnabled()
                Box(Modifier.fillMaxSize().newYearTrim(newYear))
                val homeGap = when {
                    shortScreen -> 8.dp
                    denseHome -> 12.dp
                    else -> 18.dp
                }
                val headerGap = if (emptyHome && !phonePortrait()) (maxHeight * .31f - 56.dp).coerceIn(homeGap, 160.dp) else homeGap
                val recoveryAvailable = !auth.hdRezkaMode && server.available == false && !server.testingConnection
                Column(Modifier.fillMaxSize().padding(horizontal = if (phonePortrait()) 16.dp else if (compact) 32.dp else TvLayout.screenHorizontal,
                    vertical = when {
                        phonePortrait() -> 12.dp
                        shortScreen -> 14.dp
                        denseHome -> 20.dp
                        else -> TvLayout.screenVertical
                    })) {
                    val searchEntry = if (searchTarget === focus.settingsButtonFocusRequester)
                        focus.sourceSelectorFocusRequester else searchTarget
                    val lastSearch = focus.lastSearch?.takeUnless {
                        it == focus.serverAppFocusRequester && !recoveryAvailable
                    }
                    val headerReturn = when {
                        lastSearch == focus.sourceSelectorFocusRequester || lastSearch == focus.serverAppFocusRequester -> lastSearch
                        searchReady && homeSearch.voiceActive -> focus.voiceButtonFocusRequester
                        searchReady && !search.inProgress -> lastSearch
                        else -> null
                    }
                    val headerDown = when {
                        headerReturn == focus.serverAppFocusRequester -> focus.serverAppFocusRequester
                        featured != null -> focus.continueWatchingFocusRequester
                        else -> headerReturn ?: searchEntry
                    }
                    Header(compact, narrowHeader, headerDown, search.canResumeResults, newYear)
                    Spacer(Modifier.height(headerGap))
                    HomeScrollColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(homeGap)
                    ) {
                        if (featured != null) {
                            ContinueWatching(
                                featured, posterLoader, compactFeature,
                                Modifier.focusRequester(focus.continueWatchingFocusRequester).onFocusChanged {
                                    feedFocused = it.hasFocus
                                    if (it.hasFocus) {
                                        focus.lastSearch = null
                                        selectedKey = TorrentHistoryStore.libraryKey(featured.item)
                                        previousIndex = current
                                    }
                                }.onPreviewKeyEvent { event ->
                                    val step = when (event.nativeKeyEvent.keyCode) {
                                        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> -1
                                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                                        else -> return@onPreviewKeyEvent false
                                    }
                                    if (feed.size < 2) return@onPreviewKeyEvent false
                                    if (event.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN) {
                                        previousIndex = (current + step).coerceIn(feed.indices)
                                        selectedKey = TorrentHistoryStore.libraryKey(feed[previousIndex].item)
                                    }
                                    true
                                }.focusProperties {
                                    up = focus.libraryButtonFocusRequester
                                    down = focus.sourceSelectorFocusRequester
                                }, current, feed.size, onStep = { step ->
                                    previousIndex = (current + step + feed.size) % feed.size
                                    selectedKey = TorrentHistoryStore.libraryKey(feed[previousIndex].item)
                                }
                            ) {
                                onUserInteraction()
                                hideKeyboard()
                                callback.onContinueWatching(featured.item)
                            }
                        }
                        SearchPanel(auth, search, server, searchReady, searchTarget, recoveryAvailable, compactSearch,
                            if (featured != null) focus.continueWatchingFocusRequester
                            else if (search.canResumeResults) focus.resumeResultsFocusRequester
                            else focus.settingsButtonFocusRequester,
                            spaceAbove = if (featured != null) continueWatchingHeight(compactFeature) + homeGap else 0.dp,
                            showTitle = featured == null && (emptyHome || !shortScreen), afterHistory = afterHistory)
                        if (search.history.isNotEmpty() || search.results.isNotEmpty() || shelves.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth().testTag("home-activity"),
                                verticalArrangement = Arrangement.spacedBy(if (denseHome) 12.dp else 16.dp)) {
                                val shelfFocus = shelves.map { it.focusTarget }
                                val fromHistory = shelfFocus.firstOrNull { it != null } ?: focus.lastRecent
                                val aboveShelves = when {
                                    search.history.isNotEmpty() -> focus.historyTarget(search.history.size, searchReady)
                                    searchReady && !search.inProgress -> lastSearch ?: focus.searchInputFocusRequester
                                    else -> focus.sourceSelectorFocusRequester
                                }
                                homeSearch.HistoryPreview(search, searchReady, compact, denseHome, fromHistory)
                                if (shelves.isNotEmpty()) {
                                    val artwork by posterLoader.settings.collectAsStateWithLifecycle()
                                    shelves.forEachIndexed { index, shelf ->
                                        key(shelf) {
                                            HdRezkaShelfRow(shelf, artwork.isEnabled,
                                                shelfFocus.take(index).lastOrNull { it != null } ?: aboveShelves,
                                                shelfFocus.drop(index + 1).firstOrNull { it != null } ?: focus.lastRecent
                                            ) { title, cardFocus ->
                                                onUserInteraction()
                                                hideKeyboard()
                                                hdRezkaTileFocus = cardFocus
                                                callback.onTorrentSelected(TorrentItem(title = title.title,
                                                    url = title.url.toString(), source = TorrentSource.HD_REZKA))
                                            }
                                        }
                                    }
                                }
                                if (search.results.isNotEmpty()) {
                                    RecentTorrents(search.results, posterLoader, focus,
                                        shelfFocus.lastOrNull { it != null } ?: aboveShelves,
                                        callback::onTorrentSelected)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (helpVisible) HelpDialog()
        if (!blocked) homeSearch.HistoryDialogIfOpen(search.history, auth.ruTrackerReady && auth.ruTrackerSearchAvailable)
        if (libraryVisible) LibraryDialog()
    }

    @Composable
    private fun LibraryDialog() {
        val search by searchState.collectAsStateWithLifecycle()
        TorrentLibraryDialog(search.library, search.libraryFolders, search.libraryLoading, libraryNavigation,
            changed = callback::onLibraryRequested,
            onOpen = { libraryVisible = false; restoreLibrary = true; callback.onTorrentSelected(it) },
            onFavorite = callback::onTorrentFavoriteRequested, onRemove = callback::onTorrentRemovalRequested,
            onDismiss = ::closeLibrary)
    }

    @Composable
    private fun Header(compact: Boolean, narrow: Boolean, downTarget: FocusRequester, canResumeResults: Boolean, newYear: Boolean) {
        Row(Modifier.fillMaxWidth().focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!narrow || !canResumeResults) {
                    Image(painterResource(R.drawable.movieq_mark), contentDescription = null, Modifier.size(42.dp).santaHat(newYear))
                    if (!canResumeResults) HomeLabel(if (phonePortrait()) "movieQ" else stringResource(R.string.app_name), if (narrow) 16 else 24,
                        TvScreenColors.text, Modifier.testTag("home-app-name"), weight = FontWeight.Bold, maxLines = 1)
                }
                if (canResumeResults) {
                    HomeButton(if (compact) "Результаты" else "Вернуться к результатам",
                        Modifier.height(48.dp).testTag("resume-search-results")
                            .focusRequester(focus.resumeResultsFocusRequester)
                            .focusProperties {
                                left = FocusRequester.Cancel
                                right = focus.libraryButtonFocusRequester
                                down = downTarget
                            },
                        icon = if (phonePortrait()) null else HomeIcon.SEARCH, onClick = callback::onResumeResultsRequested)
                }
            }
            HomeButton("Библиотека", Modifier.height(48.dp)
                .then(if (compact) Modifier.width(48.dp) else Modifier)
                .testTag("main-library")
                .focusRequester(focus.libraryButtonFocusRequester)
                .focusProperties {
                    left = if (canResumeResults) focus.resumeResultsFocusRequester else FocusRequester.Cancel
                    right = focus.settingsButtonFocusRequester
                    down = downTarget
                }, navigation = true, icon = HomeIcon.LIBRARY, iconOnly = compact) {
                onUserInteraction()
                hideKeyboard()
                libraryVisible = true
                Metrics.hit(Metric.LIBRARY)
                callback.onLibraryRequested()
            }
            HomeButton("Настройки", Modifier.height(48.dp)
                .then(if (narrow) Modifier.width(48.dp) else Modifier).testTag("main-settings")
                .focusRequester(focus.settingsButtonFocusRequester)
                .focusProperties {
                    left = focus.libraryButtonFocusRequester
                    right = focus.helpButtonFocusRequester
                    down = downTarget
                }, navigation = true, icon = HomeIcon.SETTINGS, iconOnly = narrow) {
                openSettingsFrom(focus.settingsButtonFocusRequester, callback::onSettingsRequested)
            }
            HomeButton("Справка", Modifier.height(48.dp)
                .then(if (compact) Modifier.width(48.dp) else Modifier).testTag("main-help")
                .focusRequester(focus.helpButtonFocusRequester)
                .focusProperties {
                    left = focus.settingsButtonFocusRequester
                    right = FocusRequester.Cancel
                    down = downTarget
                }, navigation = true, icon = HomeIcon.HELP, iconOnly = compact) {
                onUserInteraction()
                hideKeyboard()
                helpVisible = true
            }
        }
    }

    @Composable
    private fun SearchPanel(
        auth: AuthUiState,
        search: SearchUiState,
        server: TorrServerUiState,
        searchReady: Boolean,
        searchTarget: FocusRequester,
        recoveryAvailable: Boolean,
        compact: Boolean,
        sourceUpTarget: FocusRequester,
        spaceAbove: androidx.compose.ui.unit.Dp,
        showTitle: Boolean,
        afterHistory: FocusRequester?
    ) {
        Column(Modifier.fillMaxWidth().testTag("search-panel").revealHomeRow(spaceAbove)) {
            if (showTitle) {
                HomeLabel("Что посмотрим?", if (phonePortrait()) 26 else if (compact) 36 else 48, TvScreenColors.text,
                    weight = FontWeight.Bold, maxLines = 1)
                Spacer(Modifier.height(12.dp))
            }
            val searchRowTarget = when {
                searchReady && homeSearch.voiceActive -> focus.voiceButtonFocusRequester
                searchTarget !== focus.settingsButtonFocusRequester -> searchTarget
                search.history.isNotEmpty() -> focus.historyMoreFocusRequester
                else -> afterHistory ?: FocusRequester.Cancel
            }
            HomeConnectionStatus(auth, server, focus,
                sourceUpTarget = sourceUpTarget,
                sourceDownTarget = searchRowTarget,
                serverDownTarget = if (searchReady && !homeSearch.voiceActive && !search.inProgress)
                    focus.searchButtonFocusRequester else searchRowTarget,
                sourceExpanded = sourceMenuVisible,
                onOpenSource = {
                    onUserInteraction()
                    hideKeyboard()
                    sourceMenuVisible = true
                },
                onDismissSource = ::dismissSourceMenu,
                onSelectSource = { source ->
                    if (auth.source != source) callback.onSourceSelected(source)
                    dismissSourceMenu()
                },
                onOpenTorrServe = { openSettingsFrom(focus.serverAppFocusRequester, callback::onTorrServeAppRequested) })
            Column(Modifier.fillMaxWidth().testTag("search-area").padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth().onFocusChanged { searchPanelHasFocus = it.hasFocus }.focusGroup()) {
                    if (searchReady) {
                        val buttonsUp = if (sourceUpTarget == focus.continueWatchingFocusRequester) sourceUpTarget
                            else focus.settingsButtonFocusRequester
                        homeSearch.SearchForm(search, recoveryAvailable, compact, afterHistory, buttonsUp)
                    } else if (phonePortrait()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { SearchAccess(auth) }
                    } else SearchAccess(auth)
                }
                if (searchReady) {
                    search.status?.takeUnless { it.startsWith("Найдено:") }?.let {
                        HomeLabel(it, 15, color(AppColors.TEXT_SECONDARY), maxLines = 1)
                    }
                }
            }
        }
    }

    @Composable
    private fun SearchAccess(auth: AuthUiState) {
        val needsLogin = !auth.ruTrackerReady
        val checking = auth.ruTrackerSiteChecking && (auth.hdRezkaMode || !needsLogin)
        val message = when {
            checking -> "Проверяем подключение…"
            auth.ruTrackerChallengeRequired -> auth.ruTrackerSiteProblem.orEmpty()
            auth.hdRezkaLoginRequired -> "Войдите в HDRezka, чтобы искать фильмы и сериалы"
            needsLogin -> "Войдите, чтобы искать раздачи"
            else -> auth.ruTrackerSiteProblem ?: "Поиск временно недоступен"
        }
        val phone = phonePortrait()
        if (phone) HomeLabel(message, 16, color(AppColors.TEXT_SECONDARY), maxLines = 3)
        Row(Modifier.fillMaxWidth().height(54.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (checking) SourceConnectionSpinner()
            if (!phone) HomeLabel(message, 18, color(AppColors.TEXT_SECONDARY), Modifier.weight(1f)
                .then(if ((!needsLogin || auth.ruTrackerChallengeRequired) && !checking) Modifier.testTag("site-problem") else Modifier), maxLines = 2)
            if (!checking) {
                val actionText = when {
                    auth.hdRezkaLoginRequired -> "Войти в HDRezka"
                    auth.ruTrackerChallengeRequired -> "Пройти проверку"
                    needsLogin -> "Войти в RuTracker"
                    auth.apiMode -> "Настройки сервера"
                    else -> "Проверить подключение"
                }
                val action = when {
                    auth.hdRezkaLoginRequired -> callback::onHdRezkaLoginRequested
                    needsLogin || auth.ruTrackerChallengeRequired -> callback::onRuTrackerChallengeRequested
                    else -> callback::onAccountSettingsRequested
                }
                HomeButton(actionText, Modifier.height(50.dp).then(if (phone) Modifier.fillMaxWidth() else Modifier.widthIn(min = 180.dp))
                    .focusRequester(focus.challengeButtonFocusRequester).testTag("connection-action")
                    .focusProperties {
                        up = focus.sourceSelectorFocusRequester
                        left = focus.sourceSelectorFocusRequester
                        right = FocusRequester.Cancel
                    }, primary = true) {
                    openSettingsFrom(focus.challengeButtonFocusRequester, action)
                }
            }
        }
    }

    @Composable
    private fun HelpDialog() {
        AtvHelpDialog(selectedHelpTopic, { selectedHelpTopic = it }, ::dismissHelp)
    }

    private fun primaryFocus(auth: AuthUiState) = when {
        auth.hdRezkaMode && auth.ruTrackerSiteChecking -> focus.settingsButtonFocusRequester
        !auth.ruTrackerReady -> focus.challengeButtonFocusRequester
        auth.ruTrackerSiteChecking -> focus.settingsButtonFocusRequester
        auth.ruTrackerSearchAvailable -> focus.searchInputFocusRequester
        else -> focus.challengeButtonFocusRequester
    }

    fun getRoot(): FrameLayout? = root
    fun showAuthenticated(authenticated: Boolean) { if (!authenticated) hideKeyboard() }
    fun focusInitial() { if (!activity.isTouchDevice()) requestComposeFocus(primaryFocus(authState.value)) }
    fun focusSearchInput() { requestComposeFocus(focus.searchInputFocusRequester) }
    fun focusSearchButton() = homeSearch.focusSearchButton()
    fun focusVoiceButton() = homeSearch.focusVoiceButton()
    fun setVoiceSearchState(state: VoiceSearchController.State) = homeSearch.setVoiceSearchState(state)
    fun setSearchQuery(query: String?) = homeSearch.setSearchQuery(query)
    fun restoreSourceQuery(query: String) = homeSearch.restoreSourceQuery(query)
    fun restoreFocusAfterSettings() {
        // Compose restores its removed focus nodes before the effect requests focus.
        pendingSettingsFocus = true
    }

    fun restoreHdRezkaTileFocus() {
        pendingHdRezkaTileFocus = hdRezkaTileFocus
        hdRezkaTileFocus = null
    }

    private fun requestComposeFocus(requester: FocusRequester) {
        composeView?.post {
            if (searchState.value.mainContentFocusBlocked) return@post
            val focused = try {
                requester.requestFocus()
            } catch (error: IllegalStateException) {
                AppErrorLogger.log("MainScreenView", "Focus target detached", error)
                false
            }
            if (!focused) composeView?.requestFocus()
        }
    }

    private fun hideKeyboard() {
        val view = activity.currentFocus ?: composeView ?: root
        val inputMethodManager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        inputMethodManager?.hideSoftInputFromWindow(view?.windowToken, 0)
    }

    private fun color(value: Int): Color = Color(value)

}
