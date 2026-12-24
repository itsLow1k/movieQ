package ru.movieq.tv.ui.main

import android.graphics.Bitmap
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.IOException
import ru.movieq.tv.data.settings.HdRezkaContentSettings
import ru.movieq.tv.data.settings.HdRezkaFeature
import ru.movieq.tv.data.source.hdrezka.HdRezkaCataloguePage
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle
import ru.movieq.tv.ui.common.TitleArtwork
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.theme.TvScreenColors

private const val SHELF_WINDOW_SIZE = 12

internal data class HdRezkaShelfWindow(
    val catalogue: HdRezkaCataloguePage,
    val page: Int = 1,
    val start: Int = 0
) {
    val end get() = minOf(start + SHELF_WINDOW_SIZE, catalogue.titles.size)
    val titles get() = catalogue.titles.subList(start, end)
    val hasPrevious get() = start > 0 || page > 1
    val hasNext get() = end < catalogue.titles.size || catalogue.hasNext
}

internal class HdRezkaShelf(
    val feature: HdRezkaFeature,
    val client: HdRezkaClient,
    val posters: HdRezkaPosterLoader
) {
    val focus = FocusRequester()
    var window by mutableStateOf<HdRezkaShelfWindow?>(null)
    var error by mutableStateOf<String?>(null)
        private set
    var pendingPage by mutableStateOf<Int?>(1)
        private set
    var failedPage by mutableStateOf<Int?>(null)
        private set
    var reachedEnd by mutableStateOf(false)
        private set
    var lastFocusedCard by mutableStateOf<FocusRequester?>(null)
    val focusTarget get() = lastFocusedCard ?: focus.takeIf { window != null || error != null }

    fun retry() {
        if (pendingPage == null) pendingPage = failedPage
    }

    fun move(forward: Boolean) {
        if (pendingPage != null) return
        val current = window ?: return
        error = null
        failedPage = null
        reachedEnd = false
        when {
            forward && current.end < current.catalogue.titles.size -> window = current.copy(start = current.end)
            !forward && current.start > 0 -> window = current.copy(start = current.start - SHELF_WINDOW_SIZE)
            forward && current.hasNext -> pendingPage = current.page + 1
            !forward && current.hasPrevious -> pendingPage = current.page - 1
        }
    }

    suspend fun load(page: Int) {
        val current = window
        try {
            val result = client.catalogue(checkNotNull(feature.catalogueFilter), page)
            if (current != null && page > current.page) {
                val previous = current.catalogue.titles.mapTo(mutableSetOf()) { it.url }
                if (result.titles.all { it.url in previous }) {
                    window = current.copy(catalogue = current.catalogue.copy(hasNext = false))
                    reachedEnd = true
                    return
                }
            }
            if (result.titles.isEmpty()) throw IOException("Подборка HDRezka недоступна")
            val start = if (current != null && page < current.page) {
                (result.titles.lastIndex / SHELF_WINDOW_SIZE) * SHELF_WINDOW_SIZE
            } else 0
            window = HdRezkaShelfWindow(result, page, start)
            error = null
            failedPage = null
        } catch (failure: IOException) {
            error = failure.message ?: "Не удалось загрузить подборку"
            failedPage = page
        } finally {
            pendingPage = null
        }
    }
}

@Composable
internal fun hdRezkaShelves(settings: HdRezkaContentSettings): List<HdRezkaShelf> {
    val features = HdRezkaFeature.entries.filter { it in settings.enabled && it.catalogueFilter != null }
    if (features.isEmpty()) return emptyList()
    val origin = remember(settings.origin) { HdRezkaSite.origin(settings.origin) } ?: return emptyList()
    return key(origin) {
        val client = remember { HdRezkaClient(origin) }
        val posters = remember { HdRezkaPosterLoader() }
        features.map { feature ->
            key(feature) {
                val shelf = remember { HdRezkaShelf(feature, client, posters) }
                val page = shelf.pendingPage
                LaunchedEffect(page) { if (page != null) shelf.load(page) }
                shelf
            }
        }
    }
}

@Composable
internal fun HdRezkaShelfRow(
    shelf: HdRezkaShelf,
    artwork: Boolean,
    upTarget: FocusRequester?,
    downTarget: FocusRequester?,
    onOpen: (HdRezkaTitle, FocusRequester) -> Unit
) {
    val filter = shelf.feature.catalogueFilter
    val cardHeight = if (artwork) 112.dp else 82.dp
    val rowHeight = cardHeight + 6.dp
    var retryFocused by remember { mutableStateOf(false) }
    var previousFocused by remember { mutableStateOf(false) }
    var nextFocused by remember { mutableStateOf(false) }
    val direction = Modifier.focusProperties {
        upTarget?.let { up = it }
        downTarget?.let { down = it }
    }
    Column(Modifier.fillMaxWidth().testTag("hdrezka-shelf-$filter").revealHomeRow(),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HomeLabel(shelf.feature.label, 22, TvScreenColors.text, weight = FontWeight.SemiBold)
        val window = shelf.window
        val error = shelf.error
        if (window == null) {
            Box(Modifier.fillMaxWidth().height(rowHeight), contentAlignment = Alignment.CenterStart) {
                if (error == null) {
                    HomeLabel("Загрузка…", 15, TvScreenColors.secondaryText)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TitleButton(if (shelf.pendingPage != null) "Загрузка…" else "Повторить",
                            direction.focusRequester(shelf.focus).onFocusChanged { retryFocused = it.isFocused },
                            onClick = shelf::retry)
                        HomeLabel(error, 15, TvScreenColors.secondaryText, Modifier.weight(1f), maxLines = 2)
                    }
                }
            }
        } else {
            key(window.page, window.start) {
                val firstCard = remember { FocusRequester() }
                val lastCard = remember { FocusRequester() }
                val listState = rememberLazyListState()
                val restoreFocus = remember { retryFocused || previousFocused || nextFocused }
                val restoreLast = remember(shelf.reachedEnd) { shelf.reachedEnd && nextFocused }
                val titles = window.titles
                LazyRow(
                    modifier = Modifier.fillMaxWidth().height(rowHeight).testTag("hdrezka-$filter-tiles")
                        .focusRequester(shelf.focus).focusGroup(),
                    state = listState,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 3.dp)
                ) {
                    if (window.hasPrevious) item(key = "previous") {
                        ShelfPageButton("Предыдущие", window.page - 1, shelf,
                            direction.height(cardHeight).testTag("hdrezka-$filter-previous")
                                .onFocusChanged { previousFocused = it.isFocused }) { shelf.move(forward = false) }
                    }
                    items(titles, key = { it.url.toString() }) { title ->
                        HdRezkaShelfCard(title, shelf, artwork, direction.height(cardHeight)
                            .then(if (title == titles.first()) Modifier.focusRequester(firstCard) else Modifier)
                            .then(if (title == titles.last()) Modifier.focusRequester(lastCard) else Modifier), onOpen)
                    }
                    if (window.hasNext) item(key = "next") {
                        ShelfPageButton("Ещё", window.page + 1, shelf,
                            direction.height(cardHeight).testTag("hdrezka-$filter-next")
                                .onFocusChanged { nextFocused = it.isFocused }) { shelf.move(forward = true) }
                    }
                }
                LaunchedEffect(Unit) { if (restoreFocus) firstCard.requestFocus() }
                LaunchedEffect(shelf.reachedEnd) {
                    if (restoreLast) {
                        listState.scrollToItem(titles.lastIndex + if (window.hasPrevious) 1 else 0)
                        withFrameNanos { }
                        lastCard.requestFocus()
                    }
                }
            }
        }
    }
}

@Composable
private fun HdRezkaShelfCard(
    title: HdRezkaTitle,
    shelf: HdRezkaShelf,
    artwork: Boolean,
    modifier: Modifier,
    onOpen: (HdRezkaTitle, FocusRequester) -> Unit
) {
    val cardFocus = remember { FocusRequester() }
    DisposableEffect(cardFocus) {
        onDispose { if (shelf.lastFocusedCard === cardFocus) shelf.lastFocusedCard = null }
    }
    TvButtonSurface(
        modifier = modifier.width(236.dp).focusRequester(cardFocus).onFocusChanged {
            if (it.isFocused) shelf.lastFocusedCard = cardFocus
        },
        idleSurface = TvScreenColors.panel,
        titleAction = true,
        padding = PaddingValues(horizontal = if (artwork) 8.dp else 14.dp),
        arrangement = Arrangement.spacedBy(10.dp),
        onClick = { onOpen(title, cardFocus) }
    ) { ink, _ ->
        if (artwork) {
            val image by produceState<Bitmap?>(null, title) {
                value = shelf.posters.load(title, shelf.client, allowDetailLookup = false)
            }
            TitleArtwork(image, Modifier.size(64.dp, 96.dp))
        }
        Column(Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            HomeLabel(title.title, 16, ink, weight = FontWeight.SemiBold, maxLines = 3)
            val metadata = listOf(title.type, title.metadata).filter(String::isNotBlank).distinct().joinToString(" · ")
            if (metadata.isNotBlank()) HomeLabel(metadata, 14, ink, maxLines = 1)
        }
    }
}

@Composable
private fun ShelfPageButton(label: String, target: Int, shelf: HdRezkaShelf, modifier: Modifier, onClick: () -> Unit) {
    val problem = shelf.error.takeIf { shelf.failedPage == target }
    TvButtonSurface(modifier.width(168.dp), idleSurface = TvScreenColors.panel, onClick = onClick) { ink, _ ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            HomeLabel(when {
                shelf.pendingPage == target -> "Загрузка…"
                problem != null -> "Повторить"
                else -> label
            }, 17, ink, weight = FontWeight.SemiBold)
            if (problem != null) HomeLabel(problem, 13, ink, maxLines = 2)
        }
    }
}
