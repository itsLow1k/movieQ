package ru.movieq.tv.ui.hdrezka

import ru.movieq.tv.data.network.ServerHealth
import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.touchInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import ru.movieq.tv.ui.common.TitleArtwork
import ru.movieq.tv.ui.main.TitleActions
import ru.movieq.tv.ui.main.TitleButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.ensureActive
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.MovieQApp
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.settings.HdRezkaFeature
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaDetails
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisode
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisodeCatalogue
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.source.hdrezka.HdRezkaOptions
import ru.movieq.tv.data.source.hdrezka.HdRezkaPremiumRequiredException
import ru.movieq.tv.data.source.hdrezka.preferredQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.data.source.hdrezka.HdRezkaQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaSearchLoginRequired
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.data.source.hdrezka.searchHdRezkaMirrors
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.domain.model.TitleDetails
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.main.TitleMorePanel
import ru.movieq.tv.ui.main.RememberTitleMetadata
import ru.movieq.tv.ui.search.AnimatedSearchSpinner
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

internal class HdRezkaActivity : ComponentActivity() {
    private enum class CardFocus { BACK, DETAILS, PLAY, PARAMETERS, MORE, COMMENTS, RETRY, SEASON, EPISODE }

    private class Menu(val heading: String, val title: HdRezkaTitle? = null) {
        var status by mutableStateOf<String?>(null)
        var setup by mutableStateOf<PlaybackSetup?>(null)
        var failed by mutableStateOf(false)
        var selection: Bundle? = null
        var focus: CardFocus? = null
        var focusedEpisode: HdRezkaEpisode? = null
    }

    // Keep only data and the network client, never player callbacks bound to the old Activity.
    internal class RecreationState : ViewModel() {
        var results: HdRezkaResults? = null
        var setup: PlaybackSetup? = null
    }

    internal class PlaybackSetup(
        val details: HdRezkaDetails,
        initialTranslation: HdRezkaTranslation,
        val hidePremium: Boolean,
        val hideTranslations: Boolean
    ) {
        var translation by mutableStateOf(initialTranslation)
        var season by mutableStateOf<Int?>(null)
        var episode by mutableStateOf<HdRezkaEpisode?>(null)
        var catalogue by mutableStateOf<HdRezkaEpisodeCatalogue?>(null)
        val episodes get() = catalogue?.episodes.orEmpty()
        var options by mutableStateOf<HdRezkaOptions?>(null)
        val availableTranslations get() = options?.takeIf { it.episode == episode }?.translations.orEmpty()

        suspend fun optionsFor(client: HdRezkaClient, target: HdRezkaEpisode?): HdRezkaOptions {
            val voices = if (target == null) details.translations else catalogue?.translationsFor(target).orEmpty()
            return client.options(details, target, voices, hidePremium, hideTranslations)
        }
        var qualities by mutableStateOf(emptyList<HdRezkaQuality>())
        var quality by mutableStateOf<HdRezkaQuality?>(null)
        var loading by mutableStateOf(true)
        var retryOptions by mutableStateOf<(() -> Unit)?>(null)
        var notice by mutableStateOf<String?>(null)
    }

    private lateinit var client: HdRezkaClient
    private val retained by lazy { ViewModelProvider(this)[RecreationState::class.java] }
    private var deferredSearch = false
    private val menus = mutableStateListOf<Menu>()
    private val titles = mutableStateListOf<HdRezkaTitle>()
    private lateinit var posterGridScroll: LazyGridState
    private lateinit var posterLoader: HdRezkaPosterLoader
    private var selectedPoster = 0
    private var searchFinished by mutableStateOf(false)
    private var retrySearch by mutableStateOf(false)
    private var catalogueOrigin: String? = null
    internal var playback by mutableStateOf<HdRezkaPlayback?>(null)
        private set
    private var selectionJob: Job? = null
    private val library by lazy { AppPreferences(this) }
    private val progress by lazy { HdRezkaProgress(this) }
    private val sourcePreferences by lazy { SearchSourcePreferences(this) }
    private val hdRezkaContent by lazy { sourcePreferences.observeHdRezkaContent() }
    private var openedFromLibrary = false
    private var searchQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ru.movieq.tv.TermsActivity.requireAcceptance(this)) return
        val savedUrl = intent.getStringExtra(EXTRA_TITLE_URL)
        openedFromLibrary = savedUrl != null
        searchQuery = intent.getStringExtra(EXTRA_QUERY)?.trim().orEmpty()
        val heading = intent.getStringExtra(EXTRA_TITLE_NAME) ?: searchQuery
        if (heading.isBlank()) {
            finish()
            return
        }
        val cached = retained.results ?: if (intent.getBooleanExtra(EXTRA_RESUME_RESULTS, false)) {
            (application as MovieQApp).hdRezkaResults?.takeIf { it.query == searchQuery }
        } else null
        retained.results = null
        if (intent.getBooleanExtra("related", false) && savedInstanceState != null && cached == null) {
            setResult(RESULT_CANCELED, Intent().putExtra("interrupted", true))
            finish()
            return
        }
        val results = Menu(heading)
        posterGridScroll = LazyGridState(cached?.firstVisibleIndex ?: 0, cached?.scrollOffset ?: 0)
        posterLoader = cached?.posters ?: PosterServices.get(this).hdRezkaLoader
        if (cached != null) {
            catalogueOrigin = SearchSourcePreferences(this).hdRezkaOrigin
            cached.client?.let { client = it }
            titles.addAll(cached.titles)
            selectedPoster = cached.focusedIndex
            results.status = cached.status
            searchFinished = true
        }
        if (!openedFromLibrary) menus.add(results)
        val address = savedInstanceState?.getString(EXTRA_TITLE_URL) ?: savedUrl
        if (address != null) {
            val cachedTitle = cached?.titles?.firstOrNull { it.url.toString() == address }
            val preferences = SearchSourcePreferences(this)
            val url = cachedTitle?.url ?: HdRezkaSite.libraryUrl(address, preferences.hdRezkaOrigin, preferences.hdRezkaOrigins)
            if (url == null) {
                finish()
                return
            }
            if (cachedTitle == null || !::client.isInitialized) client = HdRezkaClient(checkNotNull(url.resolve("/")))
            val title = cachedTitle ?: HdRezkaTitle(url, savedInstanceState?.getString(EXTRA_TITLE_NAME) ?: heading, "", "")
            val selection = savedInstanceState ?: intent.extras
            val setup = retained.setup?.takeIf { it.details.title.url == title.url }
            retained.setup = null
            if (setup != null) {
                menus.add(Menu(title.title, title).also {
                    it.setup = setup
                    it.restoreFocus(selection)
                })
                if (selection?.getBoolean(STATE_PLAYER) == true) play(setup, selection.getBoolean(EXTRA_CONTINUE))
            } else {
                openTitle(title, selection)
            }
            // After process death the catalogue must be fetched again, but only once we return to it.
            deferredSearch = !openedFromLibrary && cached == null
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        setContent {
            val video = playback
            if (video != null) {
                HdRezkaPlayer(video, lifecycle, ::goBack)
            } else {
                val menu = menus.last()
                Box(Modifier.fillMaxSize().touchInsets()) {
                    key(menu) {
                        if (menu.title != null) SetupContent(menu)
                        else SearchContent(menu)
                    }
                }
            }
        }
        if (address == null && cached == null) search(results)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val menu = menus.lastOrNull() ?: return
        retained.results = if (!openedFromLibrary) snapshotResults() else null
        val setup = menu.setup
        retained.setup = setup?.takeUnless { it.loading }
        val title = menu.title ?: return
        outState.putString(EXTRA_TITLE_URL, title.url.toString())
        outState.putString(EXTRA_TITLE_NAME, title.title)
        menu.focus?.let { outState.putString(STATE_CARD_FOCUS, it.name) }
        menu.focusedEpisode?.let {
            outState.putInt(STATE_FOCUSED_SEASON, it.season)
            outState.putInt(STATE_FOCUSED_EPISODE, it.number)
        }
        outState.putBoolean(STATE_PLAYER, playback != null)
        outState.putBoolean(EXTRA_CONTINUE, playback?.continueWatching
            ?: (setup?.loading != false && intent.getBooleanExtra(EXTRA_CONTINUE, false)))
        setup?.season?.let { outState.putInt(EXTRA_SEASON, it) }
        setup?.episode?.let { outState.putInt(EXTRA_EPISODE, it.number) }
        setup?.translation?.let { outState.putInt(STATE_TRANSLATION, it.id) }
        setup?.quality?.let { outState.putString(STATE_QUALITY, it.title) }
        if (setup?.season == null && openedFromLibrary) {
            outState.putInt(EXTRA_SEASON, intent.getIntExtra(EXTRA_SEASON, -1))
            outState.putInt(EXTRA_EPISODE, intent.getIntExtra(EXTRA_EPISODE, -1))
        }
    }

    private fun search(results: Menu) {
        retrySearch = false
        searchFinished = false
        val preferences = SearchSourcePreferences(this)
        val active = preferences.hdRezkaOrigin
        catalogueOrigin = active
        val mirrors = if (intent.getBooleanExtra("related", false) && preferences.isHdRezkaOriginManuallySelected) listOf(active)
            else listOf(active) + (preferences.hdRezkaOrigins - active)
        val ordered = if (preferences.isHdRezkaOriginManuallySelected) mirrors
            else ServerHealth.rezka.ordered(mirrors) { it }
        val origins = ordered.mapNotNull(HdRezkaSite::origin)
        lifecycleScope.launch {
            val started = Metrics.search(ru.movieq.tv.data.settings.SourceSearchMode.HD_REZKA)
            results.status = "Ищем фильмы и сериалы…"
            try {
                var partialStatus: String? = null
                searchHdRezkaMirrors(origins, results.heading, health = ServerHealth.rezka, onAttempt = {
                    results.status = "Ищем на " + it.host + "…"
                }).collect { (mirror, batch) ->
                    if (titles.isEmpty() && mirror.origin.toString() != active &&
                        preferences.selectCheckedHdRezkaOrigin(active, mirror.origin.toString())) {
                        catalogueOrigin = mirror.origin.toString()
                    }
                    client = mirror
                    if (batch.repeatedPage) {
                        partialStatus = "Неполная выдача · Сайт повторяет одну и ту же страницу"
                        return@collect
                    }
                    partialStatus = batch.quickSearchReason?.let { reason ->
                        batch.titles.first().url.host + " · Неполная выдача · Быстрый поиск · " + reason
                    }
                    titles.addAll(batch.titles)
                }
                Metrics.finishSearch(started, empty = titles.isEmpty(), partial = partialStatus != null)
                results.status = when {
                    titles.isEmpty() -> "Фильмы и сериалы не найдены"
                    else -> partialStatus
                }
            } catch (error: CancellationException) {
                Metrics.finishSearch(started, cancelled = true)
                throw error
            } catch (error: HdRezkaSearchLoginRequired) {
                Metrics.finishSearch(started, cancelled = true)
                setResult(RESULT_OK, Intent().putExtra(EXTRA_LOGIN_ORIGIN, error.origin.toString()))
                finish()
                return@launch
            } catch (error: Exception) {
                Metrics.failure(FailureAt.REZKA, error)
                Metrics.finishSearch(started, true)
                results.status = error.message ?: "Не удалось выполнить поиск"
                retrySearch = titles.isEmpty()
            }
            searchFinished = true
        }
    }

    private fun goBack() {
        when {
            playback != null -> playback = null
            menus.size > 1 -> {
                selectionJob?.cancel()
                menus.removeAt(menus.lastIndex)
                if (deferredSearch) {
                    deferredSearch = false
                    search(menus.first())
                }
            }
            else -> {
                if (!openedFromLibrary && !intent.getBooleanExtra("related", false)) snapshotResults()?.let { (application as MovieQApp).hdRezkaResults = it }
                finish()
            }
        }
    }

    private fun snapshotResults(): HdRezkaResults? {
        if ((!searchFinished || retrySearch) && titles.isEmpty()) return null
        if (catalogueOrigin != SearchSourcePreferences(this).hdRezkaOrigin) return null
        val menu = menus.first()
        return HdRezkaResults(
            query = menu.heading,
            titles = titles.toList(),
            client = if (::client.isInitialized) client else null,
            status = if (searchFinished) menu.status else "Поиск остановлен. Показаны загруженные результаты.",
            focusedIndex = selectedPoster,
            firstVisibleIndex = posterGridScroll.firstVisibleItemIndex,
            scrollOffset = posterGridScroll.firstVisibleItemScrollOffset,
            posters = posterLoader
        )
    }

    private fun Menu.restoreFocus(selection: Bundle?) {
        focus = CardFocus.entries.find { it.name == selection?.getString(STATE_CARD_FOCUS) }
        if (selection?.containsKey(STATE_FOCUSED_SEASON) == true) {
            focusedEpisode = HdRezkaEpisode(selection.getInt(STATE_FOCUSED_SEASON), selection.getInt(STATE_FOCUSED_EPISODE))
        }
    }

    private fun openTitle(title: HdRezkaTitle, selection: Bundle? = null, existing: Menu? = null) =
        load(title, selection, existing) { menu ->
        val details = client.details(title)
        val preferences = SearchSourcePreferences(this)
        val setup = PlaybackSetup(details, details.translations.first(),
            preferences.hideHdRezkaPremiumQualities, preferences.hideHdRezkaPremiumTranslations)
        menu.setup = setup
        val titleKey = TorrentHistoryStore.itemKey(title.libraryItem())
        val preferredTranslation = selection?.getInt(STATE_TRANSLATION, -1)?.takeIf { it >= 0 } ?: progress.translation(titleKey)
        val quality = selection?.getString(STATE_QUALITY)
        setup.translation = details.translations.firstOrNull { it.id == preferredTranslation } ?: setup.translation
        if (details.isSeries) {
            try {
                val catalogue = client.episodeCatalogue(details)
                setup.catalogue = catalogue
                val season = selection?.getInt(EXTRA_SEASON, -1)?.takeIf { n -> catalogue.episodes.any { it.season == n } }
                val number = selection?.getInt(EXTRA_EPISODE, -1) ?: -1
                setup.season = season ?: catalogue.episodes.first().season
                val episode = when {
                    season != null -> HdRezkaEpisode(season, number)
                    selection?.getBoolean(EXTRA_CONTINUE) == true && number >= 0 -> null
                    else -> progress.lastEpisode(titleKey)
                }
                episode?.takeIf { it in catalogue.episodes }?.let {
                    setup.episode = it
                    setup.season = it.season
                    loadOptions(setup, restoredQuality = quality)
                }
                if (catalogue.incomplete && setup.notice == null) setup.notice = "Часть списков серий HDRezka пока недоступна"
            } catch (error: IOException) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                Metrics.failure(FailureAt.TITLE, error)
                setup.notice = error.message
            } finally {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                setup.loading = false
            }
        } else {
            loadOptions(setup, restoredQuality = quality)
        }
        val resume = selection?.getBoolean(EXTRA_CONTINUE) == true
        if (setup.quality?.requiresPremium == false && !setup.translation.requiresPremium &&
            (!details.isSeries || setup.episode != null) && selection?.getBoolean(STATE_PLAYER) == true) {
            play(setup, continueWatching = resume)
        }
    }

    private suspend fun loadOptions(
        setup: PlaybackSetup, requested: HdRezkaTranslation? = null, restoredQuality: String? = null
    ) {
        val preferred = restoredQuality ?: setup.quality?.title ?: progress.quality(TorrentHistoryStore.itemKey(setup.details.title.libraryItem()))
        if (requested != null) setup.translation = requested
        setup.loading = true
        setup.retryOptions = null
        setup.notice = null
        setup.quality = null
        setup.qualities = emptyList()
        try {
            val options = setup.options?.takeIf { it.episode == setup.episode }
                ?: setup.optionsFor(client, setup.episode).also {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    setup.options = it
                }
            val voices = requested?.let { listOf(it) } ?: options.translations.prefer(setup.translation)
            val stage = when {
                requested != null -> "voiceurl"
                setup.episode != null -> "episodeurl"
                else -> "lookup"
            }
            val stream = streamLookup(stage) { loadStream(options, voices, preferred) }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            setup.translation = stream.translation
            setup.qualities = stream.qualities
            setup.quality = stream.quality
        } catch (error: IOException) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (error.isStreamUnavailable()) {
                setup.notice = STREAM_UNAVAILABLE
                setup.retryOptions = { selectOptions(setup, requested, preferred) }
            } else {
                setup.notice = error.message ?: "Не удалось загрузить параметры просмотра"
            }
        }
        setup.loading = false
    }

    private fun selectOptions(
        setup: PlaybackSetup, requested: HdRezkaTranslation? = null, preferred: String? = null
    ) {
        selectionJob?.cancel()
        selectionJob = lifecycleScope.launch { loadOptions(setup, requested, preferred) }
    }

    private suspend fun loadStream(
        options: HdRezkaOptions, translations: List<HdRezkaTranslation>, preferred: String?
    ): HdRezkaStream {
        if (translations.isEmpty()) throw HdRezkaPremiumRequiredException("Нет доступных озвучек без подписки HDRezka")
        var failure: IOException? = null
        for (translation in translations) {
            try {
                val qualities = options.load(translation)
                return HdRezkaStream(translation, qualities, qualities.preferredQuality(preferred))
            } catch (error: IOException) {
                if (error.isStreamUnavailable()) throw error
                if (failure == null) failure = error
            }
        }
        throw failure ?: IOException("Для этой серии HDRezka не вернула озвучки")
    }

    private fun play(setup: PlaybackSetup, continueWatching: Boolean = false) {
        val quality = setup.quality ?: return
        if (setup.loading || playback != null) return
        val stream = HdRezkaStream(setup.translation, setup.qualities, quality)
        playback = preparePlayback(setup, setup.options ?: return, stream)
            .copy(continueWatching = continueWatching)
    }

    private fun preparePlayback(
        setup: PlaybackSetup, options: HdRezkaOptions, stream: HdRezkaStream
    ): HdRezkaPlayback {
        val details = setup.details
        val episode = options.episode
        val item = details.title.libraryItem(episode)
        val episodes = setup.episodes
        val index = episode?.let(episodes::indexOf) ?: -1
        val nextEpisode = episodes.getOrNull(index + 1).takeIf { index >= 0 }
        fun loadEpisode(target: HdRezkaEpisode?): (suspend (HdRezkaStream) -> HdRezkaPlayback)? = target?.let { selectedEpisode ->
            { selected ->
                val next = setup.optionsFor(client, selectedEpisode)
                val nextStream = streamLookup("episodeurl") {
                    loadStream(next, next.translations.prefer(selected.translation), selected.quality.title)
                }
                preparePlayback(setup, next, nextStream)
            }
        }
        var recorded = false
        return HdRezkaPlayback(
            listOfNotNull(item.title, item.episode?.label).joinToString(" · "), item.url, options.translations, stream,
            progressKey = TorrentHistoryStore.itemKey(item),
            onReady = { selected ->
                if (!recorded) {
                    recorded = true
                    if (episode != null) progress.rememberNext(TorrentHistoryStore.itemKey(item), nextEpisode)
                    lifecycleScope.launch {
                        updateLibrary("Не удалось сохранить видео в истории") { library.recordOnlinePlayback(details.title.libraryItem()) }
                    }
                }
                progress.rememberSelection(TorrentHistoryStore.itemKey(details.title.libraryItem()), episode,
                    selected.translation, selected.quality.title)
                menus.lastOrNull()?.setup?.takeIf { it.details.title.url == details.title.url }?.let {
                    it.options = options
                    it.episode = episode
                    it.season = episode?.season
                    it.translation = selected.translation
                    it.qualities = selected.qualities
                    it.quality = selected.quality
                }
            },
            loadPrevious = loadEpisode(episodes.getOrNull(index - 1)),
            loadNext = loadEpisode(nextEpisode),
            loadQualities = { voice -> streamLookup("voiceurl") { options.load(voice) } }
        )
    }

    private fun List<HdRezkaTranslation>.prefer(translation: HdRezkaTranslation) =
        if (translation in this) listOf(translation) + filterNot { it == translation } else this

    @Composable
    private fun SetupContent(menu: Menu) {
        val setup = menu.setup
        val title = setup?.details?.title ?: checkNotNull(menu.title)
        val details = remember(title) { TitleDetails.from(title.libraryItem()) }
        RememberTitleMetadata(details) {}
        val artwork by PosterServices.get(this).settings.collectAsStateWithLifecycle()
        val poster by key(title.url, artwork.isEnabled) {
            produceState<Bitmap?>(null, menu) {
                if (!artwork.isEnabled || value != null) return@produceState
                val image = posterLoader.loadForCard(title, client) {
                    snapshotFlow { menu.setup }.filterNotNull().first().details.extraPosters
                } ?: return@produceState
                value = image
                PosterServices.get(this@HdRezkaActivity).rememberCatalogPoster(title.url.encodedPath, image)
            }
        }
        val back = remember { FocusRequester() }
        val play = remember { FocusRequester() }
        val parameters = remember { FocusRequester() }
        val more = remember { FocusRequester() }
        val retry = remember { FocusRequester() }
        val episode = remember { FocusRequester() }
        val season = remember { FocusRequester() }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        var opened by remember { mutableStateOf(false) }
        var showParameters by remember { mutableStateOf(false) }
        var showMore by remember { mutableStateOf(false) }
        var previousAction by remember { mutableStateOf<FocusRequester?>(null) }
        var focusedEpisode by remember { mutableStateOf(menu.focusedEpisode) }
        val restore = remember { menu.focus }
        val canPlay = setup?.quality != null && !setup.loading
        val canEdit = setup?.availableTranslations?.isNotEmpty() == true
        val isSeries = setup?.details?.isSeries ?: title.url.encodedPath.startsWith("/series/")
        val hasEpisodes = setup?.episodes?.isNotEmpty() == true
        val status = when {
            setup == null -> menu.status
            setup.loading && isSeries && !hasEpisodes -> "Загружаем сезоны и серии…"
            setup.loading -> "Загружаем параметры просмотра…"
            setup.notice != null -> setup.notice
            isSeries && setup.episode == null -> "Выберите серию"
            else -> null
        }
        val failed = if (setup == null) menu.failed else !setup.loading && setup.notice != null
        val canRetry = failed && (setup == null || !canPlay && (!hasEpisodes || setup.episode != null))
        val selected = setup?.episode
        val context = listOfNotNull(
            selected?.let { "Сезон ${it.season} · Серия ${it.number}" },
            setup?.translation?.title?.takeIf { canEdit },
            setup?.quality?.title
        ).joinToString(" · ")
        val saved = if (setup != null && (!isSeries || selected != null)) {
            progress.position(TorrentHistoryStore.itemKey(title.libraryItem(selected)))
        } else 0L
        val settings by hdRezkaContent.collectAsStateWithLifecycle(remember { sourcePreferences.hdRezkaContentSettings() })
        val hasComments = HdRezkaFeature.COMMENTS in settings.enabled
        val comments = remember { FocusRequester() }
        val detailsFocus = remember { FocusRequester() }
        val cast = setup?.details?.actors.orEmpty()
        val description = setup?.details?.description.orEmpty()
        val castFocus = remember { FocusRequester() }
        val hasDescription = description.isNotBlank()
        val aboveActions = if (hasDescription) detailsFocus else back
        val firstAction = when {
            canPlay -> play
            canRetry -> retry
            canEdit -> parameters
            else -> more
        }
        var lastAction by remember { mutableStateOf<FocusRequester?>(null) }
        val returnAction = when (lastAction) {
            play -> play.takeIf { canPlay }
            parameters -> parameters.takeIf { canEdit }
            comments -> comments.takeIf { hasComments }
            retry -> retry.takeIf { canRetry }
            more -> more
            else -> null
        } ?: firstAction
        val fallback = when {
            canPlay -> play
            hasEpisodes -> episode
            canEdit -> parameters
            canRetry -> retry
            else -> back
        }
        LaunchedEffect(windowFocused, hasEpisodes, canPlay, canEdit, canRetry, hasComments, setup?.loading) {
            if (opened || !windowFocused) return@LaunchedEffect
            val target = when (restore) {
                CardFocus.PLAY -> play.takeIf { canPlay }
                CardFocus.PARAMETERS -> parameters.takeIf { canEdit }
                CardFocus.EPISODE -> episode.takeIf { hasEpisodes }
                CardFocus.SEASON -> season.takeIf { hasEpisodes }
                CardFocus.COMMENTS -> comments.takeIf { hasComments }
                CardFocus.MORE -> more
                CardFocus.RETRY -> retry.takeIf { canRetry }
                CardFocus.DETAILS -> detailsFocus.takeIf { hasDescription }
                CardFocus.BACK -> back
                null -> fallback.takeIf { hasEpisodes || canPlay || canRetry || setup?.loading == false }
            }
            if (target != null || failed || setup?.loading == false) {
                withFrameNanos { }
                (target ?: fallback).requestFocus()
                opened = true
            }
        }
        LaunchedEffect(canRetry, canPlay, canEdit, windowFocused, hasComments) {
            if (opened && windowFocused && !showParameters && !showMore) {
                val lost = when (menu.focus) {
                    CardFocus.PLAY -> !canPlay
                    CardFocus.PARAMETERS -> !canEdit
                    CardFocus.COMMENTS -> !hasComments
                    CardFocus.RETRY -> !canRetry
                    else -> false
                }
                if (lost) {
                    withFrameNanos { }
                    fallback.requestFocus()
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize().background(TvScreenColors.screenBackdrop).testTag("hdrezka-catalog")) {
            val phone = phonePortrait()
            val compact = phone || maxHeight < 460.dp
            val scrollPage = phone || maxHeight < 460.dp || maxWidth < 810.dp
            val horizontal = maxWidth * .05f
            val vertical = if (compact) 10.dp else maxHeight * .045f
            val episodesWidth = maxWidth * .26f
            val posterWidth = when {
                compact -> 100.dp
                isSeries -> minOf(maxWidth * .18f, maxHeight * .35f)
                else -> minOf(maxWidth * .24f, maxHeight * .37f)
            }
            val gap = if (compact) 6.dp else 10.dp
            val knownType = title.type.ifBlank {
                when (title.url.pathSegments.firstOrNull()) {
                    "series" -> "Сериал"
                    "films" -> "Фильм"
                    "cartoons", "animation" -> "Мультфильм"
                    "anime" -> "Аниме"
                    else -> if (isSeries) "Сериал" else ""
                }
            }
            val metadata = listOf("HDRezka", knownType, title.metadata).filter(String::isNotBlank).distinct()
                .joinToString(" · ")
            val episodes = setup?.episodes.orEmpty()
            val episodeInfo = remember(episodes) {
                if (episodes.isEmpty()) "" else "Сезонов: ${episodes.distinctBy { it.season }.size} · Серий: ${episodes.size}"
            }
            val facts = listOf(title.genres.takeUnless { it in title.metadata }.orEmpty(), episodeInfo)
                .filter(String::isNotBlank).joinToString(" · ")
            val page = if (scrollPage) Modifier.verticalScroll(rememberScrollState()) else Modifier
            Column(Modifier.fillMaxSize().padding(horizontal = horizontal, vertical = vertical).then(page),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                @Composable
                fun BackButton(modifier: Modifier) {
                    TitleButton("Назад", modifier.focusRequester(back).focusProperties {
                        down = if (hasDescription) detailsFocus else returnAction
                        right = if (hasEpisodes) episode else if (hasDescription) detailsFocus else returnAction
                    }.onFocusChanged {
                        if (it.isFocused) {
                            menu.focus = CardFocus.BACK
                            previousAction = back
                        }
                    }.testTag("hdrezka-setup-back"), onClick = ::goBack)
                }

                fun Modifier.action(target: FocusRequester, focus: CardFocus) = focusRequester(target)
                    .focusProperties {
                        up = aboveActions
                        if (cast.isNotEmpty()) down = castFocus
                        if (target == more && hasEpisodes) right = episode
                    }.onFocusChanged {
                        if (it.isFocused) {
                            lastAction = target
                            previousAction = target
                            menu.focus = focus
                        }
                    }

                @Composable
                fun Information(modifier: Modifier) {
                    val showPoster = !phone && artwork.isEnabled
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                        if (!showPoster) BackButton(Modifier)
                        val content = if (scrollPage) Modifier else Modifier.weight(1f)
                        Row(content.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            if (showPoster) {
                                Box {
                                    TitleArtwork(poster, Modifier.size(posterWidth, posterWidth * 1.5f),
                                        contentScale = ContentScale.Crop)
                                    BackButton(Modifier.padding(8.dp))
                                }
                            }
                            HdRezkaSynopsis(title.title, metadata, facts, description, compact, scrollPage,
                                Modifier.weight(1f),
                                Modifier.focusRequester(detailsFocus).focusProperties {
                                    up = back
                                    left = back
                                    down = returnAction
                                    if (hasEpisodes) right = episode
                                }.onFocusChanged {
                                    if (it.isFocused) {
                                        menu.focus = CardFocus.DETAILS
                                        previousAction = detailsFocus
                                    }
                                })
                        }
                        val position = if (saved > 0) "Остановились на ${playbackTime(saved)}" else null
                        val displayStatus = status.takeUnless { showParameters }
                        val summary = listOfNotNull(context.takeIf(String::isNotBlank), displayStatus ?: position)
                            .joinToString("  ·  ")
                        if (summary.isNotBlank()) {
                            TrackText(summary, 15, Modifier.testTag("hdrezka-status")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                                color = if (failed && displayStatus != null) TvScreenColors.error
                                        else TvScreenColors.secondaryText, lines = 2)
                        }
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (canRetry && !showParameters) {
                                TitleButton("Повторить", Modifier.action(retry, CardFocus.RETRY), primary = true) {
                                    if (setup == null || isSeries && !hasEpisodes) {
                                        setup?.loading = true
                                        openTitle(checkNotNull(menu.title), menu.selection, menu)
                                    } else setup.retryOptions?.invoke() ?: selectOptions(setup)
                                }
                            } else {
                                HdRezkaPlayButton(canPlay, Modifier.widthIn(min = 142.dp).action(play, CardFocus.PLAY)) {
                                    setup?.let { play(it) }
                                }
                            }
                            TitleButton("Озвучка и качество", Modifier.height(48.dp)
                                .action(parameters, CardFocus.PARAMETERS).testTag("hdrezka-parameters"),
                                enabled = canEdit) { showParameters = true }
                            if (hasComments) {
                                HdRezkaCommentsAction(title.title, Modifier.height(48.dp)
                                    .action(comments, CardFocus.COMMENTS)) { page ->
                                    client.comments(title, setup?.details?.id, page)
                                }
                            }
                            TitleButton("Ещё", Modifier.height(48.dp).action(more, CardFocus.MORE)
                                .testTag("title-more")) { showMore = true }
                        }
                    }
                }

                @Composable
                fun Episodes(side: Modifier) {
                    if (isSeries) {
                        HdRezkaEpisodes(setup?.episodes.orEmpty(), setup?.season, selected,
                            side,
                            episode, season,
                            left = when (previousAction) {
                                back -> back
                                detailsFocus -> aboveActions
                                null -> firstAction
                                else -> returnAction
                            },
                            onEpisodeFocused = {
                                menu.focus = CardFocus.EPISODE
                                focusedEpisode = it
                                menu.focusedEpisode = it
                            },
                            focusedEpisode = focusedEpisode,
                            onSeasonFocused = { menu.focus = CardFocus.SEASON },
                            onSeason = { number ->
                                if (setup != null && number != setup.season) {
                                    selectionJob?.cancel()
                                    focusedEpisode = null
                                    menu.focusedEpisode = null
                                    setup.season = number
                                    setup.episode = null
                                    setup.quality = null
                                    setup.qualities = emptyList()
                                    setup.retryOptions = null
                                    setup.notice = null
                                    setup.loading = false
                                }
                            },
                            onEpisode = { selectedEpisode ->
                                if (setup != null && (selectedEpisode != setup.episode || setup.quality == null && !setup.loading)) {
                                    previousAction = null
                                    setup.episode = selectedEpisode
                                    selectOptions(setup)
                                }
                            },
                            episodeDetail = { entry ->
                                val key = TorrentHistoryStore.itemKey(title.libraryItem(entry))
                                when {
                                    progress.completed(key) -> "Просмотрено"
                                    progress.position(key) > 0 -> "Продолжить с ${playbackTime(progress.position(key))}"
                                    else -> null
                                }
                            })
                    }
                }

                if (phone) {
                    Information(Modifier.fillMaxWidth())
                } else {
                    val body = if (scrollPage) Modifier else Modifier.weight(1f)
                    Row(body.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Information(Modifier.weight(1f))
                        Episodes(Modifier.width(episodesWidth).then(
                            if (scrollPage) Modifier.height(320.dp) else Modifier.fillMaxHeight()))
                    }
                }
                if (cast.isNotEmpty()) {
                    HdRezkaCast(cast, artwork.isEnabled, castFocus, above = returnAction) { actor ->
                        posterLoader.portrait(actor, title.url, client)
                    }
                }
                if (phone) Episodes(Modifier.fillMaxWidth().height(260.dp))
            }
        }
        if (showParameters && setup != null) {
            HdRezkaTrackPicker(setup.availableTranslations, setup.translation, setup.qualities, setup.quality,
                busy = setup.loading, notice = setup.notice, onRetry = setup.retryOptions,
                onTranslation = {
                    if (it != setup.translation || (!setup.loading && setup.quality == null)) selectOptions(setup, it)
                },
                onQuality = { setup.quality = it },
                close = { showParameters = false })
        }
        if (showMore) {
            TitleMorePanel({ showMore = false }) { first ->
                TitleActions(details, first) {}
            }
        }
    }

    private fun toggleFavorite(title: HdRezkaTitle) {
        lifecycleScope.launch {
            val favorite = updateLibrary("Не удалось изменить избранное") {
                library.toggleTorrentFavoriteAsync(title.libraryItem())
            } ?: return@launch
            Toast.makeText(this@HdRezkaActivity,
                if (favorite) "Добавлено в избранное" else "Удалено из избранного", Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun <T> updateLibrary(message: String, update: suspend () -> T): T? = try {
        withContext(Dispatchers.IO) { update() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Metrics.failure(FailureAt.LIBRARY, error)
        AppErrorLogger.log("HdRezkaActivity", message, error)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        null
    }

    private fun HdRezkaTitle.libraryItem(episode: HdRezkaEpisode? = null) = TorrentItem(
        title = title, url = url.toString(), source = TorrentSource.HD_REZKA,
        episode = episode?.let { LibraryEpisode(it.season, it.number) },
        searchQuery = searchQuery, genres = genres
    )

    private fun load(title: HdRezkaTitle, selection: Bundle?, existing: Menu?, fetch: suspend (Menu) -> Unit) {
        val menu = existing ?: Menu(title.title, title).also {
            it.selection = selection
            it.restoreFocus(selection)
            menus.add(it)
        }
        menu.failed = false
        menu.status = "Загрузка…"
        selectionJob?.cancel()
        selectionJob = lifecycleScope.launch {
            try {
                fetch(menu)
                menu.status = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Metrics.failure(FailureAt.TITLE, error)
                menu.failed = true
                menu.setup?.loading = false
                menu.setup?.notice = error.message ?: "Не удалось загрузить данные"
                menu.status = error.message ?: "Не удалось загрузить данные"
            }
        }
    }

    @Composable
    private fun SearchContent(menu: Menu) {
        val artwork by PosterServices.get(this).settings.collectAsStateWithLifecycle()
        val back = remember { FocusRequester() }
        val target = remember { FocusRequester() }
        val hasOptions = titles.isNotEmpty()
        val searching = !searchFinished
        val waitingForResults = searching && !hasOptions
        val status = menu.status
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val showRetry = retrySearch && !searching
        LaunchedEffect(hasOptions, showRetry, windowFocused) {
            if (!windowFocused) return@LaunchedEffect
            if (hasOptions && posterGridScroll.layoutInfo.visibleItemsInfo.none { it.index == selectedPoster }) {
                posterGridScroll.scrollToItem(selectedPoster)
            }
            withFrameNanos { }
            (if (hasOptions || showRetry) target else back).requestFocus()
        }
        Column(
            Modifier.tvScreen()
                .testTag("hdrezka-catalog"),
            verticalArrangement = Arrangement.spacedBy(TvLayout.screenGap)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                TvScreenLabel(menu.heading, if (phonePortrait()) 20 else 30, TvScreenColors.text, Modifier.weight(1f),
                    weight = FontWeight.SemiBold, maxLines = 2)
                if (searching && hasOptions) {
                    AnimatedSearchSpinner(Modifier.testTag("hdrezka-search-progress"), diameter = 28.dp)
                }
                TvScreenButton("Назад", Modifier.width(108.dp).height(46.dp).focusRequester(back)
                    .focusProperties { if (hasOptions || showRetry) down = target }, onClick = ::goBack)
            }
            if (waitingForResults) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier.widthIn(max = 360.dp).fillMaxWidth().tvPanel().padding(TvLayout.panelPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        AnimatedSearchSpinner(Modifier.testTag("hdrezka-search-progress"))
                        TvScreenLabel(status ?: "Ищем фильмы и сериалы…", 18, TvScreenColors.text,
                            Modifier.testTag("hdrezka-status"), maxLines = 2, align = TextAlign.Center)
                    }
                }
            } else if (!searching && status != null) {
                TvScreenLabel(status, 16, TvScreenColors.secondaryText, Modifier.testTag("hdrezka-status"), maxLines = 2)
            }
            if (showRetry) {
                TvScreenButton("Повторить поиск", Modifier.focusRequester(target).focusProperties { up = back }) {
                    if (retrySearch && searchFinished) search(menu)
                }
            } else if (!waitingForResults) {
                HdRezkaPosterGrid(
                    titles, posterGridScroll, selectedPoster, target,
                    loadPoster = { posterLoader.load(it, client) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    onFocused = { selectedPoster = it },
                    onFavorite = ::toggleFavorite,
                    artwork = artwork.isEnabled,
                    onSelect = { index, title ->
                        selectedPoster = index
                        openTitle(title)
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_QUERY = "query"
        const val EXTRA_RESUME_RESULTS = "resume_results"
        const val EXTRA_LOGIN_ORIGIN = "login_origin"
        private const val EXTRA_TITLE_URL = "title_url"
        private const val EXTRA_TITLE_NAME = "title_name"
        private const val EXTRA_CONTINUE = "continue_watching"
        private const val EXTRA_SEASON = "continue_season"
        private const val EXTRA_EPISODE = "continue_episode"
        private const val STATE_PLAYER = "player_open"
        private const val STATE_TRANSLATION = "translation_id"
        private const val STATE_QUALITY = "quality_title"
        private const val STATE_CARD_FOCUS = "card_focus"
        private const val STATE_FOCUSED_SEASON = "focused_season"
        private const val STATE_FOCUSED_EPISODE = "focused_episode"

        fun libraryIntent(context: Context, item: TorrentItem, continueWatching: Boolean = false): Intent =
            Intent(context, HdRezkaActivity::class.java)
                .putExtra(EXTRA_QUERY, item.searchQuery)
                .putExtra(EXTRA_TITLE_NAME, item.title)
                .putExtra(EXTRA_TITLE_URL, item.url)
                .putExtra(EXTRA_CONTINUE, continueWatching)
                .putExtra(STATE_PLAYER, continueWatching)
                .apply {
                    if (continueWatching) item.episode?.let {
                        putExtra(EXTRA_SEASON, it.season)
                        putExtra(EXTRA_EPISODE, it.number)
                    }
                }
    }
}
