package ru.movieq.tv.ui.settings

import ru.movieq.tv.ui.common.NavigationPanels
import ru.movieq.tv.ui.common.phonePortrait
import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.BuildConfig
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.toggleNewYearTheme
import ru.movieq.tv.ui.theme.newYearThemeEnabled
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.NetworkSettings
import ru.movieq.tv.data.settings.CursorSettings
import ru.movieq.tv.data.settings.RuTrackerInteraction
import ru.movieq.tv.MovieQApp
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.settings.HdRezkaFeature
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.TorrServerAddMode
import ru.movieq.tv.data.torrserver.TorrServerClient
import ru.movieq.tv.data.source.rutor.RutorSite
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.domain.search.TorrentSortMode
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenHeader
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

class SettingsController internal constructor(
    private val activity: Activity,
    private val root: FrameLayout,
    private val scope: CoroutineScope,
    private val viewModel: MovieQViewModel,
    private val sessionRepository: SessionRepository,
    torrServerClient: TorrServerClient,
    private val callback: Callback,
    private val appUpdate: AppUpdateSettings = AppUpdateSettings(activity, scope)
) {
    interface Callback {
        fun onTorrServeAppRequested() {}
        fun onLoginRequestedFromSettings()
        fun onDomainChallengeRequested(site: RuTrackerSite)
        fun onCookieSettingsRequestedFromSettings()
        fun onSettingsClosed()
        fun onRuTrackerSiteChanged(site: RuTrackerSite, showSourceServers: Boolean = false)
        fun onRuTrackerDomainFallback(site: RuTrackerSite, reopenSettings: Boolean, showSourceServers: Boolean) {
            onRuTrackerSiteChanged(site, showSourceServers)
        }
        fun onApiServerChanged(source: SourceSearchMode) {}
    }

    private var container: FrameLayout? = null
    private val cursorPreferences = AppPreferences(activity)
    private val sourcePreferences = SearchSourcePreferences(activity)
    private var rutorOrigin by mutableStateOf(sourcePreferences.rutorOrigin)
    private var rutorOrigins by mutableStateOf(sourcePreferences.rutorOrigins)
    private var rutorMirrorsOpen by mutableStateOf(false)
    private var hdRezkaOrigin by mutableStateOf(sourcePreferences.hdRezkaOrigin)
    private var hdRezkaOrigins by mutableStateOf(sourcePreferences.hdRezkaOrigins)
    private var autoPlayNextEpisode by mutableStateOf(sourcePreferences.autoPlayNextEpisode)
    private var hideHdRezkaPremiumQualities by mutableStateOf(sourcePreferences.hideHdRezkaPremiumQualities)
    private var hidePremiumTranslations by mutableStateOf(sourcePreferences.hideHdRezkaPremiumTranslations)
    private var hdRezkaDomainsOpen by mutableStateOf(false)
    private var hdRezkaLoginAddress by mutableStateOf<String?>(null)
    private var ruTrackerLoginOpen by mutableStateOf(false)
    private var hdRezkaLoginBrowserOpen by mutableStateOf(false)
    private var closeSettingsAfterHdRezkaLogin = false
    private val posterSection = PosterSettingsSection(activity, scope)
    private var savedInteraction by mutableStateOf(RuTrackerInteraction(jacRedUrl = cursorPreferences.jacRedUrl))
    var editedSource by mutableStateOf(viewModel.selectedSource)
        private set
    private fun readInteraction() = savedInteraction.copy(mode = editedSource)
    private val connectionChecks = ConnectionChecks(
        activity, root, scope, viewModel, sessionRepository, torrServerClient, cursorPreferences,
        onApiFallback = { source ->
            savedInteraction = RuTrackerInteraction(jacRedUrl = cursorPreferences.jacRedUrl)
            callback.onApiServerChanged(source)
        },
        onDomainFallback = ::openFallbackDomain,
        onHdRezkaFallback = { refreshHdRezkaDomains(recheck = false) }
    )
    private val drafts = SettingsDrafts(activity, scope, viewModel, cursorPreferences) {
        checkTorrServerAvailability(showToast = false)
    }
    private val sourceDialogs: SourceSettingsDialogs = SourceSettingsDialogs(
        activity, scope, cursorPreferences, sessionRepository.ruTrackerSite, ::readInteraction,
        checkRuTrackerDomain = connectionChecks::checkRuTrackerDomain,
        checkSelectedJacRedServer = connectionChecks::checkSelectedJacRedServer,
        retryCurrentDomain = { connectionChecks.checkSource(showToast = false, source = SourceSearchMode.HTML) },
        cancelAvailabilityCheck = { connectionChecks.cancelSourceCheck(SourceSearchMode.HTML) },
        restoreAccountFocus = { id -> composeView?.post { rows.focus(SettingsSection.ACCOUNT, id) } },
        onSiteChanged = callback::onRuTrackerSiteChanged,
        onDomainChallenge = { site ->
            connectionChecks.cancelSourceCheck(SourceSearchMode.HTML)
            close(restoreMainFocus = false)
            root.post {
                if (!activity.isFinishing && !activity.isDestroyed) callback.onDomainChallengeRequested(site)
            }
        },
        onApiServerChanged = { source, showServers ->
            savedInteraction = RuTrackerInteraction(jacRedUrl = cursorPreferences.jacRedUrl)
            callback.onApiServerChanged(source)
            val inAccount = isShowing() && source == editedSource && selectedSection == SettingsSection.ACCOUNT
            if (showServers && inAccount) {
                refreshSourceServers()
            } else {
                if (inAccount) composeView?.post { rows.enterSection(SettingsSection.ACCOUNT) }
                connectionChecks.checkSelectedJacRedServer()
            }
        }
    )
    private var composeView: ComposeView? = null
    private var networkSaving by mutableStateOf(false)
    private var contentHasFocus by mutableStateOf(false)
    private val tabs = SettingsSection.entries.map { FocusRequester() }
    fun isShowing(): Boolean = container != null

    private fun openFallbackDomain(site: RuTrackerSite) {
        callback.onRuTrackerDomainFallback(site, isShowing(), sourceDialogs.isRuTrackerDomainsOpen)
    }

    fun showAccount(source: SourceSearchMode = viewModel.selectedSource) {
        if (isShowing()) return
        editedSource = source
        selectedSection = SettingsSection.ACCOUNT
        show(initialRow = null)
    }

    fun returnToAccountRow(row: String, source: SourceSearchMode = viewModel.selectedSource) {
        editedSource = source
        selectedSection = SettingsSection.ACCOUNT
        show(initialRow = row)
    }

    fun showJacRedServers() = sourceDialogs.showJacRedServers()

    fun showSourceServers() = sourceDialogs.showSourceServers()

    private fun refreshSourceServers() { sourceDialogs.showSourceServers() }

    fun show() = showAccount()

    fun showHdRezkaLogin(address: String? = null) {
        closeSettingsAfterHdRezkaLogin = !isShowing()
        returnToAccountRow("hdRezkaLogin", SourceSearchMode.HD_REZKA)
        hdRezkaLoginAddress = address ?: hdRezkaOrigin
    }

    fun requireHdRezkaLogin(address: String) = connectionChecks.requireHdRezkaLogin(address)

    private fun show(initialRow: String?) {
        if (container != null) return
        contentHasFocus = false
        choiceRequest = null
        editorRequest = null
        hdRezkaDomainsOpen = false
        sourceDialogs.reset()
        rutorMirrorsOpen = false
        refreshRutorMirrors()
        savedInteraction = RuTrackerInteraction(jacRedUrl = cursorPreferences.jacRedUrl)
        hdRezkaOrigin = sourcePreferences.hdRezkaOrigin
        hdRezkaOrigins = sourcePreferences.hdRezkaOrigins
        drafts.load()
        val c = FrameLayout(activity).also { container = it }
        val cv = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { SettingsContent(initialRow) }
        }.also { composeView = it }
        c.addView(
            cv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            c,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        viewModel.setMainContentFocusBlocked(true)
        cv.requestFocus()
    }

    fun close() = close(restoreMainFocus = true)

    private fun close(restoreMainFocus: Boolean) {
        appUpdate.close()
        sourceDialogs.reset()
        rutorMirrorsOpen = false
        editorRequest = null
        hdRezkaDomainsOpen = false
        hdRezkaLoginAddress = null
        ruTrackerLoginOpen = false
        hdRezkaLoginBrowserOpen = false
        closeSettingsAfterHdRezkaLogin = false
        choiceRequest = null
        hideKeyboard()
        container?.let { root.removeView(it) }
        container = null
        composeView = null
        viewModel.setMainContentFocusBlocked(false)
        if (restoreMainFocus) callback.onSettingsClosed()
    }

    private var selectedSection by mutableStateOf(SettingsSection.ACCOUNT)
    private val rows = SettingsRows({ editedSource }) { selectedSection }
    private var choiceRequest by mutableStateOf<ChoiceRequest?>(null)
    private var editorRequest by mutableStateOf<EditorRequest?>(null)
    fun handleBackPressed() {
        when {
            appUpdate.dismiss() -> Unit
            rutorMirrorsOpen -> closeRutorMirrors()
            sourceDialogs.closeIfOpen() -> Unit
            editorRequest != null -> editorRequest = null
            choiceRequest != null -> choiceRequest = null
            contentHasFocus -> tabs[selectedSection.ordinal].requestFocus()
            else -> close()
        }
    }

    private fun enterSection(section: SettingsSection) {
        composeView?.post { rows.enterSection(section) }
    }

    @Composable
    @OptIn(ExperimentalFoundationApi::class)
    private fun SettingsContent(initialRow: String?) {
        val source = editedSource
        val auth = key(source) {
            remember(source) { viewModel.observeSourceAuth(source) }
                .collectAsStateWithLifecycle(initialValue = viewModel.sourceAuth(source)).value
        }
        val newYear = newYearThemeEnabled()
        val cursor by cursorPreferences.cursorSettingsFlow.collectAsStateWithLifecycle(initialValue = CursorSettings())
        val initialPosterFocusRevision = remember { posterSection.posterFocusRevision }
        val inputMode = LocalInputModeManager.current
        LaunchedEffect(posterSection.posterFocusRevision) {
            if (posterSection.posterFocusRevision == initialPosterFocusRevision) return@LaunchedEffect
            withFrameNanos { }
            withFrameNanos { }
            if (isShowing() && selectedSection == SettingsSection.SEARCH && !posterSection.posterSaving &&
                editorRequest == null && choiceRequest == null) {
                inputMode.requestInputMode(InputMode.Keyboard)
                composeView?.requestFocus()
                rows.restoreFocus(SettingsSection.SEARCH, "posterProvider")
            }
        }
        val visibleSections = SettingsSection.entries.filter { section ->
            when (section) {
                SettingsSection.CURSOR -> source == SourceSearchMode.HTML
                SettingsSection.TORR_SERVER -> source != SourceSearchMode.HD_REZKA
                else -> true
            }
        }
        val back = rows.doneButtonFocus
        val sourcePicker = remember { FocusRequester() }
        val accountTab = tabs[SettingsSection.ACCOUNT.ordinal]
        val scrollStates = SettingsSection.entries.map { remember(it) { ScrollState(0) } }
        var focusSourceSettings by remember { mutableStateOf(false) }
        LaunchedEffect(focusSourceSettings) {
            if (focusSourceSettings) {
                scrollStates[SettingsSection.ACCOUNT.ordinal].scrollTo(0)
                withFrameNanos { }
                rows.enterSection(SettingsSection.ACCOUNT)
                focusSourceSettings = false
            }
        }
        var viewportHeight by remember { mutableFloatStateOf(0f) }
        val bringIntoView = remember {
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                    return settingsScrollDistance(offset, size, containerSize)
                }
            }
        }
        LaunchedEffect(Unit) {
            inputMode.requestInputMode(InputMode.Keyboard)
            tabs[selectedSection.ordinal].requestFocus()
            if (initialRow != null) {
                withFrameNanos { }
                rows.focus(selectedSection, initialRow)
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoView, rows.localScrollViewport provides viewportHeight) {
            Column(Modifier.fillMaxSize().focusProperties {
                onEnter = { tabs[selectedSection.ordinal].requestFocus() }
                onExit = { cancelFocusChange() }
            }.focusGroup().tvScreen(newYear),
                verticalArrangement = Arrangement.spacedBy(TvLayout.screenGap)) {
                TvScreenHeader("Настройки", "Готово", Modifier.focusRequester(back)
                    .focusProperties {
                        down = if (selectedSection == SettingsSection.ACCOUNT) sourcePicker else tabs[selectedSection.ordinal]
                    }
                    .onFocusChanged { if (it.isFocused) contentHasFocus = false }) { close() }
                val phone = phonePortrait()
                NavigationPanels(Modifier.weight(1f), tabs = {
                        TvScreenButton(source.label, (if (phone) Modifier.width(132.dp) else Modifier.fillMaxWidth().padding(bottom = 5.dp)).height(if (phone) 48.dp else 57.dp)
                            .testTag("settings-source-picker")
                            .focusRequester(sourcePicker)
                            .focusProperties {
                                up = back
                                down = accountTab
                                right = accountTab
                            }
                            .onFocusChanged { if (it.isFocused) contentHasFocus = false },
                            caption = if (phone) "Источник" else "Настраиваемый источник", showDisclosure = true) {
                            choiceRequest = ChoiceRequest(
                                title = "Настраиваемый источник",
                                description = "",
                                selected = source.name,
                                choices = SourceSearchMode.entries.map { Choice(it.label, it.name) }
                            ) {
                                val nextSource = SourceSearchMode.valueOf(it)
                                focusSourceSettings = nextSource != source || selectedSection != SettingsSection.ACCOUNT
                                editedSource = nextSource
                                selectedSection = SettingsSection.ACCOUNT
                            }
                        }
                        visibleSections.forEachIndexed { index, section ->
                            if (!phonePortrait() && section == SettingsSection.SEARCH) {
                                SettingsText("Общие настройки", Modifier.padding(start = 14.dp, top = 14.dp, bottom = 4.dp))
                            }
                            TvScreenButton(section.title, Modifier.fillMaxWidth().height(TvLayout.navigationRowHeight)
                                .focusRequester(tabs[section.ordinal])
                                .focusProperties {
                                    up = if (index == 0) sourcePicker else tabs[visibleSections[index - 1].ordinal]
                                    down = if (index == visibleSections.lastIndex) tabs[section.ordinal] else tabs[visibleSections[index + 1].ordinal]
                                }
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        contentHasFocus = false
                                        selectedSection = section
                                    }
                                }
                                .onPreviewKeyEvent {
                                    if (it.key == Key.DirectionRight) {
                                        if (it.type == KeyEventType.KeyDown) enterSection(section)
                                        true
                                    } else false
                                }, sectionSelected = selectedSection == section) {
                                if (phone) {
                                    selectedSection = section
                                    return@TvScreenButton
                                }
                                inputMode.requestInputMode(InputMode.Keyboard)
                                tabs[section.ordinal].requestFocus()
                                selectedSection = section
                                enterSection(section)
                            }
                        }
                    }) { panel ->
                    Column(panel.tvPanel()
                        .padding(start = 14.dp, top = 16.dp, end = 14.dp, bottom = 8.dp)) {
                        val heading = when (selectedSection) {
                            SettingsSection.ACCOUNT -> "Настройки источника"
                            SettingsSection.TORR_SERVER -> "Сервер воспроизведения"
                            SettingsSection.SEARCH -> if (source == SourceSearchMode.HD_REZKA) "История" else "Результаты и история"
                            SettingsSection.CURSOR -> "Курсор в браузере"
                            SettingsSection.ADVANCED -> "Параметры приложения"
                            SettingsSection.NETWORK -> "Подключение приложения"
                        }
                        TvScreenLabel(heading, if (phone) 20 else 26, color(AppColors.TEXT_PRIMARY),
                            Modifier.padding(start = 14.dp, bottom = 13.dp), weight = FontWeight.SemiBold)
                        key(selectedSection) {
                            val scroll = scrollStates[selectedSection.ordinal]
                            Column(Modifier.weight(1f).onSizeChanged { viewportHeight = it.height.toFloat() }
                                .drawWithContent {
                                    drawContent()
                                    val overflow = scroll.maxValue
                                    if (overflow in 1 until Int.MAX_VALUE) {
                                        val thumb = (size.height * size.height / (size.height + overflow))
                                            .coerceIn(18.dp.toPx().coerceAtMost(size.height), size.height)
                                        val top = (size.height - thumb) * scroll.value / overflow
                                        val width = 2.dp.toPx()
                                        drawRect(TvScreenColors.accent.copy(alpha = .44f),
                                            Offset(size.width - width, top), Size(width, thumb))
                                    }
                                }
                                .padding(end = 5.dp).verticalScroll(scroll)
                                .testTag("settings-content")
                                .onFocusChanged { contentHasFocus = it.hasFocus }
                                .focusGroup()
                                .onPreviewKeyEvent {
                                    if (it.key == Key.DirectionLeft) {
                                        if (it.type == KeyEventType.KeyDown) tabs[selectedSection.ordinal].requestFocus()
                                        true
                                    } else false
                                },
                                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                when (selectedSection) {
                                    SettingsSection.ACCOUNT -> SourceSection(auth)
                                    SettingsSection.TORR_SERVER -> TorrServerSection()
                                    SettingsSection.SEARCH -> SearchSection(source)
                                    SettingsSection.CURSOR -> CursorSection(cursor)
                                    SettingsSection.ADVANCED -> AdvancedSection(newYear)
                                    SettingsSection.NETWORK -> NetworkSection(
                                        rows, networkSaving, { choiceRequest = it }, { editorRequest = it }, ::saveNetworkSettings
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        choiceRequest?.let { SettingsChoiceDialog(it) { choiceRequest = null } }
        editorRequest?.let { request ->
            SettingsEditorDialog(request) {
                if (editorRequest === request) editorRequest = null
                hideKeyboard()
            }
        }
        sourceDialogs.Content(auth)
        if (ruTrackerLoginOpen) {
            SourceLoginDialog(
                title = "Вход в RuTracker",
                address = sessionRepository.ruTrackerSite.origin,
                loginLabel = "Логин",
                tagPrefix = "rutracker",
                submitLabel = if (auth.ruTrackerChallengeRequired) "Пройти проверку" else "Войти на сайте",
                onDismiss = {
                    ruTrackerLoginOpen = false
                    composeView?.post { rows.focus(SettingsSection.ACCOUNT, "login") }
                },
                loadCredentials = { sessionRepository.getRuTrackerCredentialsAsync().let { it.login to it.password } },
                saveCredentials = { login, password -> sessionRepository.saveRuTrackerCredentialsAsync(login, password) },
                onSubmit = { _, _ -> openLoginWebView() }
            )
        }
        hdRezkaLoginAddress?.let { address ->
            if (hdRezkaLoginBrowserOpen) {
                SourceWebsitePreview(address, hdRezkaOrigins, onDismiss = { page ->
                    finishHdRezkaLogin(recheck = true, page = page)
                })
            } else {
                HdRezkaLoginDialog(address,
                    onSubmitted = { page ->
                        finishHdRezkaLogin(recheck = true, page = page)
                    },
                    onBrowser = { hdRezkaLoginBrowserOpen = true },
                    onDismiss = { finishHdRezkaLogin(recheck = false) },
                    knownAddresses = sourcePreferences.hdRezkaOrigins)
            }
        }
        if (rutorMirrorsOpen) RutorMirrors(auth)
        if (hdRezkaDomainsOpen) HdRezkaDomainsDialog(
            hdRezkaOrigin, hdRezkaOrigins, auth,
            onRetryCurrent = ::checkHdRezkaAvailability,
            onCheckLoginPage = ::checkHdRezkaLoginPage,
            onSelect = { address ->
                sourcePreferences.selectHdRezkaOrigin(address)
                refreshHdRezkaDomains(recheck = false)
                checkHdRezkaAvailability()
            },
            onDelete = { address ->
                sourcePreferences.deleteHdRezkaOrigin(address)
                refreshHdRezkaDomains()
            },
            onDismiss = {
                hdRezkaDomainsOpen = false
                composeView?.post { rows.focus(SettingsSection.ACCOUNT, "hdRezkaOrigin") }
            }
        )
    }

    @Composable
    private fun RutorMirrors(auth: AuthUiState) {
        val ui = remember {
            AddressSourceUi(ru.movieq.tv.data.settings.SourceSearchMode.RUTOR,
                title = "Зеркала Rutor", addLabel = "Добавить зеркало", deleteLabel = "Удалить зеркало",
                editorDescription = "Введите домен Rutor или адрес HTTPS.",
                detailsTitle = "Доступ к Rutor", details = "Проверка отправляет служебный поисковый запрос.",
                tagPrefix = "rutor-mirror", normalize = { RutorSite.origin(it)?.toString()?.trimEnd('/') },
                deleteActiveDescription = { next ->
                    if (next != null) "После удаления будет выбрано $next." else "Сначала добавьте другое зеркало."
                }
            )
        }
        val kind = when {
            auth.ruTrackerSiteChecking -> RuTrackerDomainStatus.Kind.CHECKING
            auth.ruTrackerSiteAvailable == true -> RuTrackerDomainStatus.Kind.AVAILABLE
            auth.ruTrackerSiteAvailable == false -> RuTrackerDomainStatus.Kind.UNAVAILABLE
            else -> RuTrackerDomainStatus.Kind.WAITING
        }
        AddressSourcesDialog(
            ui, rutorOrigins, rutorOrigin, onSave = {},
            onDelete = { address ->
                sourcePreferences.deleteRutorOrigin(address)
                refreshRutorMirrors()
                false
            },
            onSelect = { address ->
                ru.movieq.tv.data.network.ServerHealth.rutor.record(address, true)
                sourcePreferences.selectRutorOrigin(address)
                refreshRutorMirrors()
                if (!viewModel.hasSourceCheck(SourceSearchMode.RUTOR)) checkRutorMirror()
            },
            onDismiss = ::closeRutorMirrors,
            check = { address ->
                val result = connectionChecks.probeRutor(address)
                if (result.available == true) RuTrackerDomainStatus(RuTrackerDomainStatus.Kind.AVAILABLE, "Поиск доступен")
                else RuTrackerDomainStatus(RuTrackerDomainStatus.Kind.UNAVAILABLE, result.problem ?: "Сайт недоступен")
            },
            currentStatus = RuTrackerDomainStatus(kind, auth.ruTrackerSiteStatus),
            onRetryCurrent = ::checkRutorMirror
        )
    }

    private fun closeRutorMirrors() {
        rutorMirrorsOpen = false
        composeView?.post { rows.focus(SettingsSection.ACCOUNT, "rutorOrigin") }
    }

    private fun refreshRutorMirrors() {
        rutorOrigin = sourcePreferences.rutorOrigin
        rutorOrigins = sourcePreferences.rutorOrigins
    }

    private fun checkRutorMirror() =
        connectionChecks.checkSource(showToast = false, restart = true, source = SourceSearchMode.RUTOR)

    private fun finishHdRezkaLogin(recheck: Boolean, page: HttpUrl? = null) {
        hdRezkaLoginAddress = null
        hdRezkaLoginBrowserOpen = false
        if (page != null) checkHdRezkaLoginPage(page)
        else if (recheck) checkHdRezkaAvailability()
        if (closeSettingsAfterHdRezkaLogin) close()
        else composeView?.post { rows.focus(SettingsSection.ACCOUNT, "hdRezkaLogin") }
    }

    private fun refreshHdRezkaDomains(recheck: Boolean = true) {
        val origin = sourcePreferences.hdRezkaOrigin
        val origins = sourcePreferences.hdRezkaOrigins
        val changed = origin != hdRezkaOrigin || origins != hdRezkaOrigins
        if (origin != hdRezkaOrigin) {
            (activity.application as MovieQApp).hdRezkaResults = null
            if (viewModel.selectedSource == SourceSearchMode.HD_REZKA) viewModel.setResultsResumable(false)
        }
        hdRezkaOrigin = origin
        hdRezkaOrigins = origins
        if (recheck && changed) checkHdRezkaAvailability()
    }

    private fun checkHdRezkaAvailability() =
        connectionChecks.checkSource(showToast = false, restart = true, source = SourceSearchMode.HD_REZKA)

    private fun checkHdRezkaLoginPage(page: HttpUrl) =
        connectionChecks.checkSource(showToast = false, restart = true, source = SourceSearchMode.HD_REZKA,
            hdRezkaLoginPage = page)

    private fun saveNetworkSettings(next: NetworkSettings) {
        val previous = ExternalNetwork.settings.value
        if (networkSaving || previous == next) return
        networkSaving = true
        scope.launch {
            try {
                ExternalNetwork.save(activity, next).await()
                if (next.proxyRoute != previous.proxyRoute) {
                    connectionChecks.recheckConfiguredSources()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Toast.makeText(activity, error.message ?: "Не удалось сохранить настройки сети", Toast.LENGTH_LONG).show()
            } finally {
                networkSaving = false
            }
        }
    }

    @Composable
    private fun SourceSection(auth: AuthUiState) {
        if (auth.hdRezkaMode) {
            rows.Group("Аккаунт HDRezka", "hdRezkaLogin") {
                rows.SettingRow("hdRezkaLogin", "Авторизация на HDRezka", hdRezkaOrigin) {
                    showHdRezkaLogin()
                }
            }
            rows.Group("Подключение", "hdRezkaOrigin") {
                rows.SettingRow("hdRezkaOrigin", "Домены HDRezka", hdRezkaOrigin) { hdRezkaDomainsOpen = true }
            }
            rows.Group("Воспроизведение", "hdRezkaHidePremium") {
                rows.SettingRow(
                    "hdRezkaHidePremium", "Скрывать премиум-качества", checked = hideHdRezkaPremiumQualities
                ) {
                    hideHdRezkaPremiumQualities = !hideHdRezkaPremiumQualities
                    sourcePreferences.saveHideHdRezkaPremiumQualities(hideHdRezkaPremiumQualities)
                }
                rows.SettingRow(
                    "hdRezkaHidePremiumTranslations", "Скрывать премиум-озвучки", checked = hidePremiumTranslations
                ) {
                    hidePremiumTranslations = !hidePremiumTranslations
                    sourcePreferences.saveHideHdRezkaPremiumTranslations(hidePremiumTranslations)
                }
                rows.SettingRow("hdRezkaAutoNext", "Автопереход к следующей серии", checked = autoPlayNextEpisode) {
                    autoPlayNextEpisode = !autoPlayNextEpisode
                    sourcePreferences.autoPlayNextEpisode = autoPlayNextEpisode
                }
            }
            val content by remember { sourcePreferences.observeHdRezkaContent() }
                .collectAsStateWithLifecycle(remember { sourcePreferences.hdRezkaContentSettings() })
            rows.Group("Подборки и комментарии", HdRezkaFeature.WATCHING.key) {
                HdRezkaFeature.entries.forEach { feature ->
                    val enabled = feature in content.enabled
                    rows.SettingRow(feature.key, feature.label, checked = enabled) {
                        sourcePreferences.saveHdRezkaFeature(feature, !enabled)
                    }
                }
            }
            return
        }
        val interaction = readInteraction()
        val addressRow = when (interaction.mode) {
            SourceSearchMode.HTML -> "domain"
            SourceSearchMode.JACRED -> "jacRedUrl"
            SourceSearchMode.HD_REZKA -> return
            SourceSearchMode.RUTOR -> "rutorOrigin"
        }
        rows.Group("Подключение", addressRow) {
            if (interaction.mode == SourceSearchMode.RUTOR) {
                rows.SettingRow("rutorOrigin", "Зеркала Rutor", rutorOrigin) {
                    refreshRutorMirrors()
                    if (!viewModel.hasSourceCheck(SourceSearchMode.RUTOR)) checkRutorMirror()
                    rutorMirrorsOpen = true
                }
            }
            if (interaction.mode == SourceSearchMode.JACRED) {
                rows.SettingRow("jacRedUrl", "Серверы JacRed", interaction.jacRedUrl.ifBlank { "Выбрать сервер" }, enabled = !sourceDialogs.interactionSaving) {
                    showJacRedServers()
                }
            }
            if (interaction.mode == SourceSearchMode.HTML) {
                rows.SettingRow("domain", "Домен RuTracker", sessionRepository.ruTrackerSite.host, enabled = !sourceDialogs.interactionSaving) {
                    showSourceServers()
                }
            }
            if (interaction.mode == SourceSearchMode.HTML) {
                val loginStatus = when {
                    auth.ruTrackerChallengeRequired -> "Требуется проверка браузера"
                    auth.ruTrackerLoggedIn -> "Вход выполнен"
                    else -> "Вход не выполнен"
                }
                rows.SettingRow("login", "Авторизация на RuTracker", loginStatus) { ruTrackerLoginOpen = true }
            }
        }
        if (interaction.mode == SourceSearchMode.HTML) {
            rows.Group("Ручной перенос сессии", "cookies") {
                rows.SettingRow("cookies", "Cookies и User-Agent") {
                    close(restoreMainFocus = false); callback.onCookieSettingsRequestedFromSettings()
                }
            }
        }
        if (interaction.mode == SourceSearchMode.HTML || interaction.mode == SourceSearchMode.RUTOR) {
            val pages = drafts.draftSearchSettings.maxSearchPages
            rows.Group("Параметры поиска", "pages") {
                rows.SettingRow("pages", "Глубина поиска", "$pages стр.") {
                    chooseNumber("Глубина поиска", "Больше страниц увеличивают время поиска.", pages, (1..10).toList(), 10) {
                        val current = drafts.draftSearchSettings
                        drafts.applySearchSettings(current.copy(maxSearchPages = it))
                    }
                }
            }
            rows.Group("Формат для TorrServe", "mode") {
                val addMode = drafts.draftTorrServerSettings.addMode
                rows.SettingRow("mode", "Как открывать новые торренты", addModeLabel(addMode)) {
                    choiceRequest = ChoiceRequest("Способ открытия",
                        "Автоматический режим пробует файл .torrent, затем magnet.",
                        addMode, listOf(
                            Choice("Автоматически · рекомендуется", TorrServerAddMode.TORRENT_THEN_MAGNET),
                            Choice("Только файл .torrent", TorrServerAddMode.TORRENT_ONLY),
                            Choice("Только magnet", TorrServerAddMode.MAGNET_ONLY)
                        )) { drafts.applyTorrServerSettings(drafts.draftTorrServerSettings.copy(addMode = it)) }
                }
            }
        }
    }

    @Composable
    private fun TorrServerSection() {
        rows.Group("Сервер и приложение", "server") {
            rows.SettingRow("server", "Адрес сервера", drafts.torrServerUrl) {
                editorRequest = EditorRequest("Адрес TorrServer", "Укажите адрес и порт сервера. Для этого ТВ используйте ${TorrServerDefaults.URL}.", drafts.torrServerUrl,
                    validate = { value ->
                        if (viewModel.normalizeTorrServerUrl(value).toHttpUrlOrNull() == null) "Введите адрес сервера, например http://192.168.1.10:8090" else null
                    }) { drafts.applyTorrServerSettings(drafts.draftTorrServerSettings.copy(url = it)) }
            }
            rows.SettingRow("serverApp", "Открыть или установить TorrServer",
                modifier = Modifier.testTag("settings-server-recovery"), opensExternal = true,
                onClick = callback::onTorrServeAppRequested)
        }
        rows.Group("Открытие торрентов", "package") {
            rows.SettingRow("package", "Приложение для воспроизведения", drafts.externalPackage) {
                editorRequest = EditorRequest("Пакет приложения", "Имя пакета вашей сборки TorrServe. По умолчанию используется ${TorrServerDefaults.EXTERNAL_PACKAGE}.", drafts.externalPackage,
                    validate = { if (it.isNotBlank() && !it.trim().matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) "Укажите имя пакета, например ru.yourok.torrserve" else null }) {
                    drafts.applyTorrServerSettings(drafts.draftTorrServerSettings.copy(externalPackage = it))
                }
            }
            rows.SettingRow("timeout", "Время ожидания открытия", "${drafts.draftTorrServerSettings.addTimeoutMs / 1000} сек") {
                chooseNumber("Ожидание открытия торрента", "Сколько ждать подготовки раздачи.", (drafts.draftTorrServerSettings.addTimeoutMs / 1000).toInt(),
                    listOf(15, 30, 45, 60, 90, 120, 180), 180) { drafts.applyTorrServerSettings(drafts.draftTorrServerSettings.copy(addTimeoutMs = it * 1000L)) }
            }
        }
    }

    @Composable
    private fun SearchSection(source: SourceSearchMode) {
        if (source != SourceSearchMode.HD_REZKA) TorrentResultsSettings()
        HistorySettings()
    }

    @Composable
    private fun TorrentResultsSettings() {
        rows.Group("Результаты поиска", "sort") {
            rows.SettingRow("sort", "Сначала показывать", sortModeLabel(drafts.draftSearchSettings.sortMode)) {
                choiceRequest = ChoiceRequest("Сортировка", "", drafts.draftSearchSettings.sortMode.toString(),
                    listOf(Choice("Больше раздающих", "1"), Choice("Более новые", "2"), Choice("По соответствию запросу", "0"))) {
                    drafts.applySearchSettings(drafts.draftSearchSettings.copy(sortMode = it.toInt()))
                }
            }
            rows.SettingRow("results", "Результатов за один раз", "${drafts.draftSearchSettings.maxVisibleResults}") {
                chooseNumber("Количество результатов", "Остальные раздачи доступны по кнопке «Показать ещё».", drafts.draftSearchSettings.maxVisibleResults,
                    listOf(20, 50, 100, 200, 500, 1000), 1000, custom = true) { drafts.applySearchSettings(drafts.draftSearchSettings.copy(maxVisibleResults = it)) }
            }
        }
        posterSection.Content(
            rows,
            showChoice = { choiceRequest = it },
            showEditor = { editorRequest = it }
        )
    }

    @Composable
    private fun HistorySettings() {
        rows.Group("История запросов", "history") {
            val search = drafts.draftSearchSettings
            rows.SettingRow("history", "Сохранять запросы", checked = search.historyEnabled) {
                drafts.applySearchSettings(drafts.draftSearchSettings.copy(historyEnabled = !drafts.draftSearchSettings.historyEnabled))
            }
            rows.SettingRow("queries", "Количество запросов", drafts.draftSearchSettings.maxHistoryItems.toString(), enabled = drafts.draftSearchSettings.historyEnabled) {
                chooseNumber("Запросов в истории", "", drafts.draftSearchSettings.maxHistoryItems,
                    listOf(5, 10, 20, 50), 50) { drafts.applySearchSettings(drafts.draftSearchSettings.copy(maxHistoryItems = it)) }
            }
            rows.SettingRow("clear", "Очищать запросы при выходе",
                enabled = search.historyEnabled, checked = search.clearHistoryOnExit) {
                drafts.applySearchSettings(drafts.draftSearchSettings.copy(clearHistoryOnExit = !drafts.draftSearchSettings.clearHistoryOnExit))
            }
            rows.SettingRow("clearNow", "Очистить историю запросов") {
                choiceRequest = ChoiceRequest("Очистить историю запросов?", "История запросов будет удалена. История открытий и избранное сохранятся.", "cancel",
                    listOf(Choice("Очистить", "clear"), Choice("Оставить историю", "cancel"))) {
                    if (it == "clear") viewModel.clearSearchHistory()
                }
            }
        }
        rows.Group("Недавно открытые", "recent") {
            val showOnMain = drafts.draftSearchSettings.showLaunchedOnMain
            rows.SettingRow("recent", "Показывать на главном экране", checked = showOnMain) {
                drafts.applySearchSettings(drafts.draftSearchSettings.copy(showLaunchedOnMain = !drafts.draftSearchSettings.showLaunchedOnMain))
            }
            rows.SettingRow("files", "Количество недавних открытий", "${drafts.draftSearchSettings.maxLaunchedItems}") {
                chooseNumber("Недавних открытий", "При уменьшении лимита удаляются старые записи и их файлы. Избранное сохраняется.", drafts.draftSearchSettings.maxLaunchedItems,
                    listOf(5, 10, 20, 50), 50) { drafts.applySearchSettings(drafts.draftSearchSettings.copy(maxLaunchedItems = it)) }
            }
        }
    }

    @Composable
    private fun CursorSection(cursor: CursorSettings) {
        rows.Group("Управление с пульта", "cursorStep") {
            rows.SettingRow("cursorStep", "Шаг короткого нажатия", "${cursor.step} пикс.") {
                chooseNumber("Точность курсора", "Расстояние за одно нажатие стрелки.", cursor.step,
                    listOf(4, 8, 12, 24, 48), 48) { drafts.saveCursorSettings(cursor.copy(step = it)) }
            }
            rows.SettingRow("cursorAcceleration", "Ускорение при удержании", checked = cursor.accelerationEnabled) {
                drafts.saveCursorSettings(cursor.copy(accelerationEnabled = !cursor.accelerationEnabled))
            }
            rows.SettingRow("cursorSpeed", "Скорость при удержании", "${cursor.holdStep} пикс.", enabled = cursor.accelerationEnabled) {
                chooseNumber("Скорость при удержании", "Расстояние за один повтор после разгона.", cursor.holdStep,
                    listOf(48, 72, 96, 120, 144), 144) { drafts.saveCursorSettings(cursor.copy(holdStep = it)) }
            }
            rows.SettingRow("cursorDelay", "Задержка ускорения", "${cursor.accelerationDelayMs} мс", enabled = cursor.accelerationEnabled) {
                chooseNumber("Задержка ускорения", "Сколько удерживать стрелку до начала разгона.", cursor.accelerationDelayMs,
                    listOf(200, 400, 600, 900, 1200, 1500), 1500) { drafts.saveCursorSettings(cursor.copy(accelerationDelayMs = it)) }
            }
            rows.SettingRow("cursorReset", "Сбросить настройки курсора") {
                drafts.saveCursorSettings(CursorSettings())
            }
        }
    }

    @Composable
    private fun AdvancedSection(newYear: Boolean) {
        rows.Group("Обновление приложения", "appUpdate") {
            rows.SettingRow("appUpdate", "Проверить обновления на GitHub", "Версия ${BuildConfig.VERSION_NAME}",
                onClick = appUpdate::check)
            rows.SettingRow("terms", "О приложении", "Лицензия, правила и данные") {
                activity.startActivity(android.content.Intent(activity, ru.movieq.tv.TermsActivity::class.java))
            }
        }
        rows.Group("Оформление", "newYear") {
            rows.SettingRow("newYear", "Новогодняя тема", checked = newYear) {
                scope.launch {
                    try {
                        activity.toggleNewYearTheme()
                    } catch (error: java.io.IOException) {
                        AppErrorLogger.log("SettingsController", "Cannot save theme", error)
                        Toast.makeText(activity, "Не удалось сохранить тему", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        rows.Group("Диагностика", "logs") {
            rows.SettingRow("logs", "Где найти журналы ошибок") {
                val directory = AppErrorLogger.getLogFilePath().substringBeforeLast('/')
                choiceRequest = ChoiceRequest(
                    "Журналы ошибок", "$directory/\nerrors.log — текущий журнал\nerrors-prev.log — предыдущий журнал",
                    "close", listOf(Choice("Закрыть", "close")), showCancel = false
                ) { }
            }
        }
    }

    fun restoreFocusAfterServerApp() {
        composeView?.post { rows.focus(SettingsSection.TORR_SERVER, "serverApp") }
    }

    private fun chooseNumber(title: String, description: String, current: Int, values: List<Int>, maximum: Int, custom: Boolean = false, save: (Int) -> Unit) {
        val options = (values + current).distinct().sorted().map { Choice(it.toString(), it.toString()) }.toMutableList()
        if (custom) options.add(Choice("Ввести своё число…", "custom"))
        choiceRequest = ChoiceRequest(title, description, current.toString(), options) {
            if (it == "custom") {
                editorRequest = EditorRequest(title, "Допустимо от 1 до $maximum.", current.toString(), number = true,
                    validate = { input -> if (input.toIntOrNull() in 1..maximum) null else "Введите целое число от 1 до $maximum" }) { input -> save(input.toInt()) }
            } else save(it.toInt())
        }
    }

    private fun openLoginWebView() {
        close(restoreMainFocus = false)
        callback.onLoginRequestedFromSettings()
    }

    fun checkTorrServerAvailability(showToast: Boolean = true, restart: Boolean = false, retryLocal: Boolean = false) =
        connectionChecks.checkTorrServer(showToast, restart, retryLocal)

    suspend fun findTrackerBackup(excluded: Set<String>) = connectionChecks.findTrackerBackup(excluded)

    fun checkRuTrackerAvailability(showToast: Boolean = true, restart: Boolean = false,
        source: SourceSearchMode = viewModel.selectedSource) =
        connectionChecks.checkSource(showToast, restart, source)

    fun destroyRuTrackerAvailabilityCheck() = connectionChecks.destroy()

    private fun hideKeyboard() {
        val inputMethodManager =
            activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        inputMethodManager?.hideSoftInputFromWindow(
            (activity.currentFocus ?: container ?: root).windowToken, 0
        )
    }

    private fun sortModeLabel(mode: Int): String = when (mode) {
        TorrentSortMode.SEEDS -> "Больше раздающих"
        TorrentSortMode.DATE -> "Более новые"
        else -> "По соответствию запросу"
    }

    private fun addModeLabel(mode: String): String = when (mode) {
        TorrServerAddMode.TORRENT_ONLY -> "Только файл .torrent"
        TorrServerAddMode.MAGNET_ONLY -> "Только magnet"
        else -> "Автоматически · рекомендуется"
    }

    private fun color(value: Int): Color = Color(value)
}
