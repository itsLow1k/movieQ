package ru.movieq.tv.ui.search

import ru.movieq.tv.ui.common.phoneScroll
import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.touchDevice
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.search.TorrentSortMode
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

class SearchResultsView(
    private val activity: Activity,
    private val root: FrameLayout,
    torrentSorter: TorrentSorter,
    private val callback: Callback,
    private val posterLoader: ru.movieq.tv.data.poster.PosterLoader = ru.movieq.tv.data.poster.PosterServices.get(activity)
) {
    interface Callback {
        fun onCloseRequested()
        fun onCancelSearchRequested()
        fun onRetrySearchRequested(query: String?) = Unit
        fun onFavoriteRequested(item: TorrentItem) = Unit
        fun onTorrentSelected(item: TorrentItem?)
    }

    private enum class Mode { Loading, Results }

    private var selection = SearchResultSelection(torrentSorter)

    internal data class Snapshot(
        val selection: SearchResultSelection, val query: String?, val warning: String?,
        val focused: Int, val index: Int, val offset: Int, val visible: Boolean
    )

    internal fun snapshot(): Snapshot? =
        if (!canReopenResults() || error != null) null else
            Snapshot(selection, query, warning, lastFocusedTorrentIndex, savedScrollIndex, savedScrollOffset, isShowing())

    internal fun restore(snapshot: Snapshot) {
        selection = snapshot.selection
        query = snapshot.query
        warning = snapshot.warning
        lastFocusedTorrentIndex = snapshot.focused
        savedScrollIndex = snapshot.index
        savedScrollOffset = snapshot.offset
        lastResultsAvailable = true
        mode = Mode.Results
        if (snapshot.visible) reopenResults()
    }

    private var container: FrameLayout? = null
    private var composeView: ComposeView? = null
    private var mode by mutableStateOf(Mode.Loading)
    private var coveredByChallenge by mutableStateOf(false)
    private var query by mutableStateOf<String?>(null)
    private var error by mutableStateOf<String?>(null)
    private var warning by mutableStateOf<String?>(null)
    private var lastFocusedTorrentIndex by mutableIntStateOf(0)
    private var restoreFocusRequest by mutableIntStateOf(0)
    private var pendingSortFocusRequester by mutableStateOf<FocusRequester?>(null)
    private var sortMenuOpen by mutableStateOf(false)
    private var voiceOverMenuOpen by mutableStateOf(false)
    private var restoreSortButtonFocusAfterBack by mutableStateOf(false)
    private var restoreVoiceOverButtonFocusAfterBack by mutableStateOf(false)
    private var scrollToTopRequest by mutableIntStateOf(0)
    private var filtersOpen by mutableStateOf(false)
    private var lastResultsAvailable = false
    private var savedScrollIndex = 0
    private var savedScrollOffset = 0
    private var handledScrollRequest = 0
    // Реальный прогресс параллельной загрузки страниц выдачи (0/0 — прогресс ещё
    // неизвестен, например пока грузится/проходит Cloudflare первая страница —
    // в этом случае показываем неопределённый спиннер вместо полосы прогресса).
    private var pagesDone by mutableIntStateOf(0)
    private var pagesTotal by mutableIntStateOf(0)
    private var itemsFoundDuringLoading by mutableIntStateOf(0)

    fun isShowing(): Boolean = container != null
    fun updateChallengeCoverage(covered: Boolean) { coveredByChallenge = covered }
    fun handleBackPressed(): Boolean {
        return when {
            filtersOpen -> { filtersOpen = false; true }
            mode == Mode.Loading -> {
                callback.onCancelSearchRequested()
                true
            }
            voiceOverMenuOpen -> {
                voiceOverMenuOpen = false
                restoreVoiceOverButtonFocusAfterBack = true
                true
            }
            sortMenuOpen -> {
                sortMenuOpen = false
                restoreSortButtonFocusAfterBack = true
                true
            }
            else -> false
        }
    }

    fun restoreLastFocusedTorrent() {
        if (container != null) {
            composeView?.post {
                composeView?.requestFocus()
                restoreFocusRequest++
            }
        }
    }

    fun showLoading(query: String?) {
        coveredByChallenge = false
        lastResultsAvailable = false
        this.query = query
        selection.reset(null, emptyList(), TorrentSortMode.SEEDS, 0, 1)
        this.error = null
        this.warning = null
        this.pagesDone = 0
        this.pagesTotal = 0
        this.itemsFoundDuringLoading = 0
        mode = Mode.Loading
        attachComposeOverlay()
    }

    /**
     * Обновляет реальный прогресс параллельной загрузки страниц выдачи, пока
     * экран поиска ещё в состоянии Loading. Вызывается из SearchController по
     * мере готовности каждой фоновой страницы (см. RuTrackerFetchPageFetcher).
     * Пока totalPages == 0 (первая страница ещё грузится/проходит Cloudflare),
     * показывается неопределённый спиннер — полоса прогресса появляется только
     * когда известно реальное общее число страниц.
     */
    fun updateLoadingProgress(pagesDone: Int, pagesTotal: Int, itemsFound: Int) {
        if (mode != Mode.Loading) return
        this.pagesDone = pagesDone
        this.pagesTotal = pagesTotal
        this.itemsFoundDuringLoading = itemsFound
    }

    @JvmOverloads
    fun showResults(query: String?, items: List<TorrentItem>, error: String?, sortMode: Int = TorrentSortMode.SEEDS, totalFoundCount: Int = items.size, maxVisibleResults: Int = items.size, warning: String? = null) {
        coveredByChallenge = false
        lastResultsAvailable = true
        savedScrollIndex = 0
        savedScrollOffset = 0
        filtersOpen = false
        this.query = query
        selection.reset(query, items, sortMode, totalFoundCount, maxVisibleResults)
        this.error = error
        this.warning = warning
        this.sortMenuOpen = false
        this.voiceOverMenuOpen = false
        this.restoreSortButtonFocusAfterBack = false
        this.restoreVoiceOverButtonFocusAfterBack = false
        this.lastFocusedTorrentIndex = 0
        this.scrollToTopRequest++
        mode = Mode.Results
        attachComposeOverlay()
    }

    fun canReopenResults(): Boolean = lastResultsAvailable && mode == Mode.Results

    fun reopenResults(): Boolean {
        if (!canReopenResults()) return false
        attachComposeOverlay()
        restoreFocusRequest++
        return true
    }

    private fun attachComposeOverlay() {
        container?.let {
            composeView?.post { composeView?.requestFocus() }
            return
        }
        val c = FrameLayout(activity).also { container = it }
        c.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val cv = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { SearchResultsContent() }
        }.also { composeView = it }
        c.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cv.requestFocus()
    }

    @Composable
    private fun SearchResultsContent() {
        Box(
            modifier = Modifier.tvScreen()
        ) {
            // The site fully covers this panel; dispose its animations until returning.
            if (!coveredByChallenge) when (mode) {
                Mode.Loading -> SearchLoadingContent(query, pagesDone, pagesTotal, itemsFoundDuringLoading, callback::onCancelSearchRequested)
                Mode.Results -> ResultsContent()
            }
        }
    }

    @Composable
    private fun ResultsContent() {
        val inputMode = LocalInputModeManager.current
        val closeButtonFocusRequester = remember { FocusRequester() }
        val retryButtonFocusRequester = remember { FocusRequester() }
        val editButtonFocusRequester = remember { FocusRequester() }
        val filtersButtonFocusRequester = remember { FocusRequester() }
        val showMoreFocusRequester = remember { FocusRequester() }
        val sortButtonFocusRequester = remember { FocusRequester() }
        val voiceOverButtonFocusRequester = remember { FocusRequester() }
        val sortOptionFocusRequesters = remember { List(SORT_OPTIONS.size) { FocusRequester() } }
        val listState = rememberLazyListState(savedScrollIndex, savedScrollOffset)
        DisposableEffect(listState) {
            onDispose { savedScrollIndex = listState.firstVisibleItemIndex; savedScrollOffset = listState.firstVisibleItemScrollOffset }
        }
        val items = selection.items
        val visibleItems = selection.visibleItems
        val matchingCount = selection.matchingCount
        val hasMore = visibleItems.size < matchingCount
        val voiceOverOptions = selection.voiceOverOptions
        val voiceOverFilters = remember(voiceOverOptions) { voiceOverOptions.map { it.first } }
        val currentVoiceOverFilter = selection.voiceOverFilter
        val currentSortMode = selection.sortMode
        val resultFilters = selection.filters
        val voiceOverFocusRequesters = remember(voiceOverFilters) {
            List(voiceOverFilters.size + 1) { FocusRequester() }
        }
        val torrentFocusRequesters = remember(visibleItems.size) { List(visibleItems.size) { FocusRequester() } }
        val firstTorrentFocusRequester = torrentFocusRequesters.firstOrNull()
        val firstBelowHeaderFocusRequester = firstTorrentFocusRequester
        var headerHeightPx by remember { mutableIntStateOf(0) }
        var contentHeightPx by remember { mutableIntStateOf(0) }
        var sortMenuStartPx by remember { mutableIntStateOf(0) }
        val menuTop = with(LocalDensity.current) { headerHeightPx.toDp() } + 4.dp
        val sortMenuStart = with(LocalDensity.current) { sortMenuStartPx.toDp() }
        val menuHeight = minOf(360.dp, (with(LocalDensity.current) { contentHeightPx.toDp() } - menuTop).coerceAtLeast(48.dp))
        // scrollToTopRequest растёт монотонно и никогда не сбрасывается, поэтому нельзя просто
        // проверять "> 0" — иначе список будет прыгать к началу при КАЖДОМ восстановлении фокуса
        // (например, после отмены добавления в TorrServer), а фокус на уже проскроленный
        // элемент промахнётся мимо несмонтированной строки и убежит на кнопку "Закрыть список".
        // Прокручиваем к началу только когда значение реально изменилось с прошлого раза.
        var lastHandledScrollRequest by remember { mutableIntStateOf(handledScrollRequest) }
        fun focusOrFallback(target: FocusRequester, fallback: FocusRequester = closeButtonFocusRequester) {
            fun tryFocus(requester: FocusRequester): Boolean = try {
                requester.requestFocus()
            } catch (error: IllegalStateException) {
                AppErrorLogger.log("SearchResultsView", "Focus target detached", error)
                false
            }
            if (!tryFocus(target) && !tryFocus(fallback) && fallback !== closeButtonFocusRequester) {
                tryFocus(closeButtonFocusRequester)
            }
        }
        // Menu bookkeeping may rerun this effect, but never restores a result row.
        LaunchedEffect(sortMenuOpen, voiceOverMenuOpen, restoreSortButtonFocusAfterBack, restoreVoiceOverButtonFocusAfterBack, pendingSortFocusRequester) {
            withFrameNanos { }
            if (voiceOverMenuOpen) {
                val selectedIndex = currentVoiceOverFilter?.let { voiceOverFilters.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
                focusOrFallback(voiceOverFocusRequesters[selectedIndex.coerceIn(0, voiceOverFocusRequesters.lastIndex)], voiceOverButtonFocusRequester)
                return@LaunchedEffect
            }
            if (sortMenuOpen) {
                val selectedIndex = SORT_OPTIONS.indexOfFirst { it.first == currentSortMode }.coerceAtLeast(0)
                focusOrFallback(sortOptionFocusRequesters[selectedIndex], sortButtonFocusRequester)
                return@LaunchedEffect
            }
            if (restoreSortButtonFocusAfterBack) {
                restoreSortButtonFocusAfterBack = false
                focusOrFallback(sortButtonFocusRequester)
                return@LaunchedEffect
            }
            if (restoreVoiceOverButtonFocusAfterBack) {
                restoreVoiceOverButtonFocusAfterBack = false
                focusOrFallback(voiceOverButtonFocusRequester)
                return@LaunchedEffect
            }
            pendingSortFocusRequester?.let { requester ->
                pendingSortFocusRequester = null
                focusOrFallback(requester)
                return@LaunchedEffect
            }
        }
        LaunchedEffect(visibleItems, error, restoreFocusRequest, scrollToTopRequest) {
            // Capture before the menu effect consumes its one-shot return request.
            val returningToControl = filtersOpen || sortMenuOpen || voiceOverMenuOpen ||
                restoreSortButtonFocusAfterBack || restoreVoiceOverButtonFocusAfterBack ||
                pendingSortFocusRequester != null
            withFrameNanos { }
            if (scrollToTopRequest != lastHandledScrollRequest && visibleItems.isNotEmpty()) {
                listState.scrollToItem(0)
            }
            lastHandledScrollRequest = scrollToTopRequest
            handledScrollRequest = scrollToTopRequest
            if (returningToControl) return@LaunchedEffect
            inputMode.requestInputMode(InputMode.Keyboard)
            when {
                firstTorrentFocusRequester != null -> {
                    val targetIndex = lastFocusedTorrentIndex.coerceIn(0, torrentFocusRequesters.lastIndex)
                    if (listState.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }) {
                        listState.scrollToItem(targetIndex)
                        withFrameNanos { }
                    }
                    focusOrFallback(torrentFocusRequesters[targetIndex])
                }
                error == null && items.isNotEmpty() -> focusOrFallback(sortButtonFocusRequester)
                else -> closeButtonFocusRequester.requestFocus()
            }
        }
        fun applySort(mode: Int) {
            pendingSortFocusRequester = sortButtonFocusRequester
            sortMenuOpen = false
            if (!selection.changeSort(mode)) return
            lastFocusedTorrentIndex = 0
            scrollToTopRequest++
        }
        fun closeSortMenu() {
            if (handleBackPressed()) restoreSortButtonFocusAfterBack = true
        }
        fun closeVoiceOverMenu() {
            if (handleBackPressed()) restoreVoiceOverButtonFocusAfterBack = true
        }
        fun dismissMenusOnContentFocus(requester: FocusRequester) {
            if (voiceOverMenuOpen || sortMenuOpen) {
                pendingSortFocusRequester = requester
                voiceOverMenuOpen = false
                sortMenuOpen = false
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { contentHeightPx = it.height }
                .onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyUp || it.key != Key.Back) return@onPreviewKeyEvent false
                    when {
                        voiceOverMenuOpen -> { closeVoiceOverMenu(); true }
                        sortMenuOpen -> { closeSortMenu(); true }
                        else -> false
                    }
                }
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxWidth().onSizeChanged { headerHeightPx = it.height }
                    .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val foundCount = selection.reportedCount
                        val shownCount = visibleItems.size
                        val shownText = if (foundCount > shownCount) "Показано: $shownCount из $foundCount" else "Найдено: $foundCount"
                        SearchResultsLabel(query?.takeIf { it.isNotBlank() } ?: "Результаты", 26,
                            color(AppColors.TEXT_PRIMARY), Modifier.weight(1f), weight = FontWeight.SemiBold, maxLines = 1)
                        SearchResultsLabel(if (error == null) shownText else "Не удалось выполнить поиск", 15,
                            color(AppColors.TEXT_SECONDARY), maxLines = 1)
                    }
                    Row(Modifier.fillMaxWidth().phoneScroll(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(if (phonePortrait()) Modifier else Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (error == null && items.isNotEmpty()) {
                                SearchResultsButton(
                                    "Озвучка: ${currentVoiceOverFilter ?: "Все"}",
                                    Modifier
                                        .widthIn(max = 216.dp).then(if (phonePortrait()) Modifier else Modifier.weight(1.25f, fill = false))
                                        .height(44.dp)
                                        .focusRequester(voiceOverButtonFocusRequester)
                                        .onFocusChanged { if (it.isFocused) dismissMenusOnContentFocus(voiceOverButtonFocusRequester) }
                                        .focusProperties {
                                            up = FocusRequester.Cancel
                                            right = sortButtonFocusRequester
                                            firstBelowHeaderFocusRequester?.let { down = it }
                                        },
                                    selected = voiceOverMenuOpen || currentVoiceOverFilter != null
                                ) {
                                    sortMenuOpen = false
                                    voiceOverMenuOpen = !voiceOverMenuOpen
                                }
                                SearchResultsButton(
                                    "Сортировка: ${sortModeLabel(currentSortMode)}",
                                    Modifier
                                        .widthIn(max = 214.dp).then(if (phonePortrait()) Modifier else Modifier.weight(1.2f, fill = false))
                                        .height(44.dp)
                                        .onGloballyPositioned { sortMenuStartPx = it.positionInParent().x.toInt() }
                                        .focusRequester(sortButtonFocusRequester)
                                        .onFocusChanged { if (it.isFocused) dismissMenusOnContentFocus(sortButtonFocusRequester) }
                                        .focusProperties {
                                            up = FocusRequester.Cancel
                                            left = voiceOverButtonFocusRequester
                                            right = filtersButtonFocusRequester
                                            firstBelowHeaderFocusRequester?.let { down = it }
                                        },
                                    selected = sortMenuOpen
                                ) { sortMenuOpen = !sortMenuOpen }
                                SearchResultsButton("Фильтры${if (resultFilters.activeCount > 0) ": ${resultFilters.activeCount}" else ""}",
                                    Modifier.widthIn(min = 112.dp).height(44.dp).focusRequester(filtersButtonFocusRequester)
                                        .focusProperties { left = sortButtonFocusRequester; right = closeButtonFocusRequester; up = FocusRequester.Cancel; firstBelowHeaderFocusRequester?.let { down = it } },
                                    selected = resultFilters.activeCount > 0) {
                                    sortMenuOpen = false; voiceOverMenuOpen = false; filtersOpen = true
                                }
                            } else {
                                SearchResultsButton("Повторить поиск", (if (phonePortrait()) Modifier else Modifier.weight(1f, fill = false)).widthIn(max = 180.dp).height(44.dp)
                                    .focusRequester(retryButtonFocusRequester)
                                    .focusProperties { up = FocusRequester.Cancel; right = editButtonFocusRequester }) {
                                    callback.onRetrySearchRequested(query)
                                }
                                SearchResultsButton("Изменить запрос", (if (phonePortrait()) Modifier else Modifier.weight(1f, fill = false)).widthIn(max = 180.dp).height(44.dp)
                                    .focusRequester(editButtonFocusRequester)
                                    .focusProperties { up = FocusRequester.Cancel; left = retryButtonFocusRequester; right = closeButtonFocusRequester },
                                    onClick = callback::onCloseRequested)
                            }
                        }
                        SearchResultsButton("Закрыть список", Modifier.widthIn(min = 150.dp).height(44.dp)
                            .focusRequester(closeButtonFocusRequester)
                            .onFocusChanged { if (it.isFocused) dismissMenusOnContentFocus(closeButtonFocusRequester) }
                            .focusProperties {
                                up = FocusRequester.Cancel
                                left = if (error == null && items.isNotEmpty()) filtersButtonFocusRequester else editButtonFocusRequester
                                firstBelowHeaderFocusRequester?.let { down = it }
                            }, onClick = callback::onCloseRequested)
                    }
                }
                Spacer(Modifier.height(8.dp))
                warning?.let { message ->
                    SearchResultsLabel(message, 15, TvScreenColors.secondaryText,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).tvPanel().padding(12.dp))
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when {
                        error != null -> {
                            item(key = "search_error") { ResultsMessage(error.orEmpty(), TvScreenColors.error) }
                        }
                        items.isEmpty() && error == null -> {
                            item(key = "empty_results") {
                                ResultsMessage("Ничего не найдено. Попробуйте другое название или сократите запрос.")
                            }
                        }
                        visibleItems.isEmpty() -> item(key = "no_filter_matches") {
                            ResultsMessage("Нет раздач с выбранными фильтрами.")
                        }
                    // Some sources repeat URLs. Keep a unique key even for identical rows.
                        else -> itemsIndexed(visibleItems, key = { index, item -> "${searchResultKey(item)}#$index" }) { index, item ->

                            if (index < torrentFocusRequesters.size) {
                                val current = torrentFocusRequesters[index]
                                val previous = torrentFocusRequesters.getOrNull(index - 1) ?: voiceOverButtonFocusRequester
                                val next = torrentFocusRequesters.getOrNull(index + 1)
                                SearchResultRow(
                                    item,
                                    posterLoader,
                                    Modifier
                                        .focusRequester(current)
                                        .onFocusChanged { if (it.isFocused) dismissMenusOnContentFocus(current) }
                                        .focusProperties {
                                            up = previous
                                            if (next != null) down = next
                                            else if (hasMore) down = showMoreFocusRequester
                                        },
                                    onFocus = { lastFocusedTorrentIndex = index },
                                    onOpen = { callback.onTorrentSelected(item.copy(searchQuery = query.orEmpty())) },
                                    onFavorite = { callback.onFavoriteRequested(item.copy(searchQuery = query.orEmpty())) }
                                )
                            }
                        }
                    }
                    if (hasMore && error == null) item(key = "show_more") {
                        SearchResultsButton("Показать ещё · осталось ${matchingCount - visibleItems.size}",
                            Modifier.fillMaxWidth().height(48.dp).focusRequester(showMoreFocusRequester)
                                .focusProperties { torrentFocusRequesters.lastOrNull()?.let { up = it } }) {
                            lastFocusedTorrentIndex = visibleItems.size
                            selection.showMore()
                        }
                    }
                }
                if (error == null && items.isNotEmpty()) {
                    if (!touchDevice()) SearchResultsLabel("Удерживайте OK для избранного", 13, color(AppColors.TEXT_SECONDARY), modifier = Modifier.padding(top = 8.dp))
                }
            }
            if (voiceOverMenuOpen) {
                VoiceOverMenu(
                    Modifier.align(Alignment.TopStart).padding(top = menuTop),
                    menuHeight, items.size, voiceOverOptions, currentVoiceOverFilter,
                    voiceOverButtonFocusRequester, voiceOverFocusRequesters, onClose = ::closeVoiceOverMenu
                ) { filter ->
                    pendingSortFocusRequester = voiceOverButtonFocusRequester
                    voiceOverMenuOpen = false
                    selection.changeVoiceOver(filter)
                    lastFocusedTorrentIndex = 0
                    scrollToTopRequest++
                }
            }
            if (sortMenuOpen) {
                SearchSortMenu(
                    Modifier.align(Alignment.TopStart).padding(top = menuTop, start = if (phonePortrait()) 0.dp else sortMenuStart),
                    currentSortMode, sortButtonFocusRequester, sortOptionFocusRequesters,
                    onClose = ::closeSortMenu, onSelect = ::applySort
                )
            }
        }
        if (filtersOpen) SearchFiltersDialog(resultFilters, matchingCount, items, onChange = { updated ->
            selection.changeFilters(updated)
            lastFocusedTorrentIndex = 0
            scrollToTopRequest++
        }, onDismiss = {
            filtersOpen = false
            pendingSortFocusRequester = filtersButtonFocusRequester
        })
    }

    fun close() = close(true)
    fun dismiss() = close(false)
    private fun close(restoreFocus: Boolean) { container?.let { root.removeView(it); container = null; composeView = null; if (restoreFocus) callback.onCloseRequested() } }
    private fun color(value: Int): Color = Color(value)
}
