package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.Composable
import ru.movieq.tv.ui.hdrezka.HdRezkaPosterCaption
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import androidx.compose.ui.platform.LocalContext
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle
import ru.movieq.tv.ui.common.TitleArtwork
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.theme.TvScreenColors

private const val SHELF_WINDOW_SIZE = 12

internal data class HdRezkaShelfWindow(val catalogue: HdRezkaCataloguePage) {
    val titles get() = catalogue.titles.take(SHELF_WINDOW_SIZE)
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
    var lastFocusedCard by mutableStateOf<FocusRequester?>(null)
    val focusTarget get() = lastFocusedCard ?: focus.takeIf { window != null || error != null }

    fun retry() {
        if (pendingPage == null) pendingPage = 1
    }

    suspend fun load(page: Int) {
        try {
            val result = client.catalogue(checkNotNull(feature.catalogueFilter), page)
            if (result.titles.isEmpty()) throw IOException("Подборка HDRezka недоступна")
            window = HdRezkaShelfWindow(result)
            error = null
        } catch (failure: IOException) {
            error = failure.message ?: "Не удалось загрузить подборку"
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
        val posters = PosterServices.get(LocalContext.current).hdRezkaLoader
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
    var expanded by remember { mutableStateOf(false) }
    val direction = Modifier.focusProperties {
        upTarget?.let { up = it }
        downTarget?.let { down = it }
    }
    Column(Modifier.fillMaxWidth().testTag("hdrezka-shelf-$filter").revealHomeRow(),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HomeLabel(shelf.feature.label, 22, TvScreenColors.text, weight = FontWeight.SemiBold)
        if (expanded) ShelfCatalogue(shelf, { expanded = false }, onOpen)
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
            key(window) {
                val restoreFocus = remember { retryFocused }
                val titles = window.titles
                LazyRow(
                    modifier = Modifier.fillMaxWidth().height(rowHeight).testTag("hdrezka-$filter-tiles")
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 3.dp)
                ) {
                    items(titles, key = { it.url.toString() }) { title ->
                        val card = if (title == titles.first()) direction.focusRequester(shelf.focus) else direction
                        HdRezkaShelfCard(title, shelf, artwork, card.height(cardHeight), onOpen)
                    }
                    item(key = "more") {
                        TitleButton("Ещё", direction.height(cardHeight).width(168.dp)
                            .testTag("hdrezka-$filter-more")) { expanded = true }
                    }
                }
                LaunchedEffect(Unit) { if (restoreFocus) shelf.focus.requestFocus() }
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
            ShelfPoster(title, shelf, Modifier.size(64.dp, 96.dp), compact = true)
        }
        Column(Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            HomeLabel(title.title, 16, ink, weight = FontWeight.SemiBold, maxLines = 3)
            val metadata = listOf(title.type, title.metadata).filter(String::isNotBlank).distinct().joinToString(" · ")
            if (metadata.isNotBlank()) HomeLabel(metadata, 14, ink, maxLines = 1)
        }
    }
}

@Composable
private fun ShelfCatalogue(
    home: HdRezkaShelf,
    close: () -> Unit,
    onOpen: (HdRezkaTitle, FocusRequester) -> Unit
) {
    val initial = home.window?.catalogue ?: return
    var titles by remember { mutableStateOf(initial.titles) }
    var nextPage by remember { mutableStateOf(if (initial.hasNext) 2 else null) }
    var error by remember { mutableStateOf<String?>(null) }
    val grid = rememberLazyGridState()
    val first = remember { FocusRequester() }
    val nearEnd by remember {
        derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= titles.size - 7 }
    }
    LaunchedEffect(nearEnd, nextPage, error) {
        val page = nextPage ?: return@LaunchedEffect
        if (!nearEnd || error != null) return@LaunchedEffect
        try {
            val result = home.client.catalogue(checkNotNull(home.feature.catalogueFilter), page)
            val known = titles.mapTo(mutableSetOf()) { it.url }
            val additions = result.titles.filter { known.add(it.url) }
            titles = titles + additions
            nextPage = (page + 1).takeIf { result.hasNext && additions.isNotEmpty() }
        } catch (failure: IOException) {
            error = failure.message ?: "Не удалось загрузить подборку"
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(TvScreenColors.panel).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleButton("Назад", onClick = close)
                HomeLabel(home.feature.label, 22, TvScreenColors.text, Modifier.weight(1f))
            }
            LazyVerticalGrid(GridCells.Fixed(if (phonePortrait()) 2 else 6), Modifier.fillMaxSize().testTag("catalogue-grid"), state = grid,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(titles, key = { _, title -> title.url.toString() }) { index, title ->
                    val focus = remember { if (index == 0) first else FocusRequester() }
                    TvButtonSurface(Modifier.focusRequester(focus), idleSurface = TvScreenColors.panel,
                        padding = PaddingValues(3.dp), onClick = { onOpen(title, focus) }) { ink, _ ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ShelfPoster(title, home, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                            HomeLabel(title.title, 15, ink, maxLines = 2)
                        }
                    }
                }
                if (error != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        TitleButton("Повторить", Modifier.testTag("catalogue-retry")) { error = null }
                    }
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
    }
}

@Composable
private fun ShelfPoster(title: HdRezkaTitle, shelf: HdRezkaShelf, modifier: Modifier, compact: Boolean = false) {
    val image by produceState<Bitmap?>(null, shelf, title) {
        value = shelf.posters.load(title, shelf.client)
    }
    val rating = title.rating
    Box(modifier, contentAlignment = Alignment.TopStart) {
        TitleArtwork(image, Modifier.fillMaxSize(), ContentScale.Crop)
        if (!compact) HdRezkaPosterCaption(title, Modifier.align(Alignment.BottomCenter))
        if (rating.isNotBlank()) {
            HomeLabel("★ $rating", if (compact) 12 else 14, Color.White,
                Modifier.padding(if (compact) 3.dp else 6.dp)
                    .background(Color.Black.copy(alpha = 0.82f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                weight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
