package ru.movieq.tv.ui.hdrezka

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import ru.movieq.tv.ui.common.TitleArtwork
import ru.movieq.tv.ui.main.TitleActions
import ru.movieq.tv.ui.main.TitleButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.ensureActive
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.MovieQApp
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.settings.SearchSourcePreferences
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
import ru.movieq.tv.ui.common.TvActionButton
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.search.AnimatedSearchSpinner
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel
import ru.movieq.tv.ui.theme.tvDialogPanel

internal class HdRezkaActivity : ComponentActivity() {
    private class Menu(val heading: String, val title: HdRezkaTitle? = null) {
        var status by mutableStateOf<String?>(null)
        var setup by mutableStateOf<PlaybackSetup?>(null)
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
    private var playbackLaunchJob: Job? = null
    private val library by lazy { AppPreferences(this) }
    private val progress by lazy { HdRezkaProgress(this) }
    private var openedFromLibrary = false
    private var searchQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        posterLoader = cached?.posters ?: HdRezkaPosterLoader()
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
                menus.add(Menu(title.title, title).also { it.setup = setup })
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
                key(menu) {
                    val setup = menu.setup
                    if (setup != null) SetupContent(setup)
                    else MenuContent(menu, showPosters = menu === results)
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
        val origins = mirrors.mapNotNull(HdRezkaSite::origin)
        lifecycleScope.launch {
            results.status = "Ищем фильмы и сериалы…"
            try {
                var quickSearchStatus: String? = null
                searchHdRezkaMirrors(origins, results.heading, onAttempt = {
                    results.status = "Ищем на " + it.host + "…"
                }).collect { (mirror, batch) ->
                    client = mirror
                    quickSearchStatus = batch.quickSearchReason?.let { reason ->
                        batch.titles.first().url.host + " · Неполная выдача · Быстрый поиск · " + reason
                    }
                    titles.addAll(batch.titles)
                }
                results.status = when {
                    titles.isEmpty() -> "Фильмы и сериалы не найдены"
                    else -> quickSearchStatus
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: HdRezkaSearchLoginRequired) {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_LOGIN_ORIGIN, error.origin.toString()))
                finish()
                return@launch
            } catch (error: Exception) {
                results.status = error.message ?: "Не удалось выполнить поиск"
                retrySearch = titles.isEmpty()
            }
            searchFinished = true
        }
    }

    private fun goBack() {
        playbackLaunchJob?.cancel()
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

    private fun openTitle(title: HdRezkaTitle, selection: Bundle? = null) = load(title) { menu ->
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
                val episode = if (season != null) HdRezkaEpisode(season, number) else progress.lastEpisode(titleKey)
                episode?.takeIf { it in catalogue.episodes }?.let {
                    setup.episode = it
                    setup.season = it.season
                    loadOptions(setup, restoredQuality = quality)
                }
                if (catalogue.incomplete) setup.notice = "Часть списков серий HDRezka пока недоступна"
            } catch (error: IOException) {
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
            val stream = loadStream(options, voices, preferred)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            setup.translation = stream.translation
            setup.qualities = stream.qualities
            setup.quality = stream.quality
        } catch (error: IOException) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            setup.notice = error.message ?: "Не удалось загрузить параметры просмотра"
        }
        setup.loading = false
    }

    private fun selectOptions(setup: PlaybackSetup, requested: HdRezkaTranslation? = null) {
        selectionJob?.cancel()
        selectionJob = lifecycleScope.launch { loadOptions(setup, requested) }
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
                if (failure == null) failure = error
            }
        }
        throw failure ?: IOException("Для этой серии HDRezka не вернула озвучки")
    }

    private fun play(setup: PlaybackSetup, continueWatching: Boolean = false) {
        val quality = setup.quality ?: return
        if (setup.loading || playbackLaunchJob?.isActive == true) return
        val stream = HdRezkaStream(setup.translation, setup.qualities, quality)
        val playback = preparePlayback(setup, setup.options ?: return, stream)
            .copy(continueWatching = continueWatching)
        playbackLaunchJob = lifecycleScope.launch {
            this@HdRezkaActivity.playback = playback
        }
    }

    private fun preparePlayback(
        setup: PlaybackSetup, options: HdRezkaOptions, stream: HdRezkaStream
    ): HdRezkaPlayback {
        val details = setup.details
        val episode = options.episode
        val item = details.title.libraryItem(episode)
        val episodes = setup.episodes
        val index = episode?.let(episodes::indexOf) ?: -1
        fun loadEpisode(target: HdRezkaEpisode?): (suspend (HdRezkaStream) -> HdRezkaPlayback)? = target?.let { selectedEpisode ->
            { selected ->
                val next = setup.optionsFor(client, selectedEpisode)
                val nextStream = loadStream(next, next.translations.prefer(selected.translation), selected.quality.title)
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
            loadNext = loadEpisode(episodes.getOrNull(index + 1).takeIf { index >= 0 }),
            loadQualities = options.load
        )
    }

    private fun List<HdRezkaTranslation>.prefer(translation: HdRezkaTranslation) =
        if (translation in this) listOf(translation) + filterNot { it == translation } else this

    @Composable
    private fun SetupContent(setup: PlaybackSetup) {
        val title = setup.details.title
        val artwork by PosterServices.get(this).settings.collectAsState()
        val poster by key(title, artwork.isEnabled) {
            produceState<Bitmap?>(null) {
                if (!artwork.isEnabled) return@produceState
                val image = posterLoader.load(title, client) ?: return@produceState
                value = image
                PosterServices.get(this@HdRezkaActivity).rememberCatalogPoster(title.url.encodedPath, image)
            }
        }
        val backFocus = remember { FocusRequester() }
        val playFocus = remember { FocusRequester() }
        val activeTabFocus = remember { FocusRequester() }
        val canPlay = setup.quality != null && !setup.loading
        Row(
            Modifier.tvScreen().padding(horizontal = 4.dp, vertical = 3.dp)
                .testTag("hdrezka-catalog"),
            horizontalArrangement = Arrangement.spacedBy(TvLayout.columnGap)
        ) {
            Column(
                Modifier.weight(.42f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TvActionButton(
                    "Назад",
                    Modifier.focusRequester(backFocus).focusProperties {
                        down = if (canPlay) playFocus else activeTabFocus
                        right = activeTabFocus
                    }.testTag("hdrezka-setup-back"),
                    onClick = ::goBack
                )
                Row(
                    Modifier.fillMaxWidth().tvDialogPanel().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (artwork.isEnabled) TitleArtwork(poster, Modifier.size(88.dp, 132.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val context = setup.episode?.let { "Сезон ${it.season} · Серия ${it.number}" }
                            ?: listOf(title.type, title.metadata).filter(String::isNotBlank).joinToString(" · ")
                        TrackText(listOf("HDRezka", context).filter(String::isNotBlank).joinToString(" · "),
                            14, color = TvScreenColors.accent, lines = 2)
                        TrackText(title.title, 24, weight = FontWeight.SemiBold, lines = 2)
                        if (setup.details.description.isNotBlank()) {
                            TrackText(setup.details.description, 14, color = TvScreenColors.secondaryText, lines = 2)
                        }
                    }
                }
                HdRezkaPlayButton(
                    canPlay,
                    Modifier.fillMaxWidth().focusRequester(playFocus).focusProperties {
                        up = backFocus
                        right = activeTabFocus
                    },
                    label = "▶  Смотреть"
                ) { play(setup) }
                if (!setup.loading && !canPlay && setup.notice != null) {
                    TitleButton("Повторить", Modifier.fillMaxWidth(), onClick = {
                        if (setup.details.isSeries && setup.episodes.isEmpty()) {
                            menus.removeAt(menus.lastIndex)
                            openTitle(title)
                        } else selectOptions(setup)
                    })
                }
                TitleActions(remember(title) { TitleDetails.from(title.libraryItem()) }) {}
                val savedPosition = if (canPlay) progress.position(TorrentHistoryStore.itemKey(title.libraryItem(setup.episode))) else 0L
                if (savedPosition > 0) TrackText("Остановились на ${playbackTime(savedPosition)}", 14,
                    color = TvScreenColors.secondaryText)
                else if (!canPlay) TrackText(
                    when {
                        setup.loading -> "Загружаем параметры просмотра…"
                        setup.details.isSeries && setup.episode == null -> "Выберите серию"
                        else -> setup.notice ?: "Выберите озвучку"
                    }, 14, color = TvScreenColors.accent, lines = 3
                )
            }
            HdRezkaTrackPicker(
                setup.availableTranslations, setup.translation.takeIf { it in setup.availableTranslations },
                setup.qualities, setup.quality,
                Modifier.weight(.58f).fillMaxHeight(),
                busy = if (!setup.loading) null else if (setup.details.isSeries && setup.episodes.isEmpty()) {
                    "Загружаем сезоны и серии…"
                } else {
                    "Загружаем параметры просмотра…"
                },
                notice = setup.notice,
                onTranslation = {
                    if (it != setup.translation || (!setup.loading && setup.quality == null)) {
                        selectOptions(setup, it)
                    }
                },
                onQuality = { setup.quality = it },
                series = if (setup.details.isSeries) HdRezkaSeriesPicker(
                    setup.episodes, setup.season, setup.episode,
                    onSeason = {
                        if (it != setup.season) {
                            selectionJob?.cancel()
                            setup.season = it
                            setup.episode = null
                            setup.quality = null
                            setup.qualities = emptyList()
                            setup.notice = null
                            setup.loading = false
                        }
                    },
                    onEpisode = {
                        setup.episode = it
                        selectOptions(setup)
                    },
                    episodeDetail = {
                        val key = TorrentHistoryStore.itemKey(title.libraryItem(it))
                        when {
                            progress.completed(key) -> "Просмотрено"
                            progress.position(key) > 0 -> "Продолжить с ${playbackTime(progress.position(key))}"
                            else -> null
                        }
                    }
                ) else null,
                playFocus = playFocus,
                backFocus = backFocus,
                activeTabFocus = activeTabFocus
            )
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
        AppErrorLogger.log("HdRezkaActivity", message, error)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        null
    }

    private fun HdRezkaTitle.libraryItem(episode: HdRezkaEpisode? = null) = TorrentItem(
        title = title, url = url.toString(), source = TorrentSource.HD_REZKA,
        episode = episode?.let { LibraryEpisode(it.season, it.number) },
        searchQuery = searchQuery, genres = genres
    )

    private fun load(title: HdRezkaTitle, fetch: suspend (Menu) -> Unit) {
        val menu = Menu(title.title, title)
        menu.status = "Загрузка…"
        menus.add(menu)
        selectionJob = lifecycleScope.launch {
            try {
                fetch(menu)
                menu.status = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                menu.status = error.message ?: "Не удалось загрузить данные"
            }
        }
    }

    @Composable
    private fun MenuContent(menu: Menu, showPosters: Boolean) {
        val back = remember { FocusRequester() }
        val target = remember { FocusRequester() }
        val hasOptions = showPosters && titles.isNotEmpty()
        val searching = showPosters && !searchFinished
        val waitingForResults = searching && !hasOptions
        val status = menu.status
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val showRetry = showPosters && retrySearch && !searching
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
                TvScreenLabel(menu.heading, 30, TvScreenColors.text, Modifier.weight(1f),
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
            menu.title?.let { record ->
                Column(Modifier.fillMaxWidth(.42f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TitleActions(remember(record) { TitleDetails.from(record.libraryItem()) }) {}
                    if (status != "Загрузка…" && status != null) {
                        TitleButton("Повторить", Modifier.fillMaxWidth()) {
                            menus.removeAt(menus.lastIndex)
                            openTitle(record)
                        }
                    }
                }
            }
            if (showRetry) {
                TvScreenButton("Повторить поиск", Modifier.focusRequester(target).focusProperties { up = back }) {
                    if (retrySearch && searchFinished) search(menu)
                }
            } else if (showPosters && !waitingForResults) {
                HdRezkaPosterGrid(
                    titles, posterGridScroll, selectedPoster, target,
                    loadPoster = { posterLoader.load(it, client) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    onFocused = { selectedPoster = it },
                    onFavorite = ::toggleFavorite
                ) { index, title ->
                    selectedPoster = index
                    openTitle(title)
                }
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

        fun libraryIntent(context: Context, item: TorrentItem, continueWatching: Boolean = false): Intent =
            Intent(context, HdRezkaActivity::class.java)
                .putExtra(EXTRA_QUERY, item.searchQuery)
                .putExtra(EXTRA_TITLE_NAME, item.title)
                .putExtra(EXTRA_TITLE_URL, item.url)
                .putExtra(EXTRA_CONTINUE, continueWatching)
                .apply {
                    if (continueWatching) item.episode?.let {
                        putExtra(EXTRA_SEASON, it.season)
                        putExtra(EXTRA_EPISODE, it.number)
                    }
                }
    }
}
