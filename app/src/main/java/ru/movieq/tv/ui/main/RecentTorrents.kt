package ru.movieq.tv.ui.main

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.common.TorrentPoster
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun RecentTorrents(
    items: List<TorrentItem>,
    posterLoader: PosterLoader,
    shelfFocusRequester: FocusRequester,
    onOpen: (TorrentItem) -> Unit
) {
    val previewItems = remember(items) { items.take(10) }
    val listState = rememberLazyListState()
    val firstCard = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val settings by posterLoader.settings.collectAsState()
    var shelfFocused by remember { mutableStateOf(false) }
    LaunchedEffect(previewItems.firstOrNull()?.let { TorrentHistoryStore.itemKey(it) }) {
        // Reordering keeps focus on the old key even after scrolling to the new first card.
        val restore = shelfFocused
        listState.scrollToItem(0)
        if (restore && shelfFocused && previewItems.isNotEmpty()) firstCard.requestFocus()
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HomeLabel("Недавно открытые", 22, TvScreenColors.text, weight = FontWeight.SemiBold)
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("main-recent-list")
                .focusRequester(shelfFocusRequester)
                .onFocusChanged { shelfFocused = it.hasFocus }
                .focusProperties {
                    onEnter = {
                        if (listState.firstVisibleItemIndex == 0) {
                            firstCard.requestFocus()
                        } else {
                            // LazyRow may have disposed the first card. Compose it before requesting focus.
                            cancelFocusChange()
                            scope.launch {
                                listState.scrollToItem(0)
                                firstCard.requestFocus()
                            }
                        }
                    }
                }
                .focusGroup(),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(previewItems, key = { _, item -> TorrentHistoryStore.itemKey(item) }) { index, item ->
                TvButtonSurface(
                    modifier = Modifier.width(256.dp).height(98.dp)
                        .then(if (index == 0) Modifier.focusRequester(firstCard) else Modifier),
                    idleSurface = TvScreenColors.panel,
                    padding = PaddingValues(start = if (settings.isEnabled) 4.dp else 16.dp, end = 14.dp),
                    arrangement = Arrangement.spacedBy(12.dp),
                    onClick = { onOpen(item) }
                ) { foreground, focused ->
                    if (settings.isEnabled) {
                        TorrentPoster(item, posterLoader, settings, Modifier.size(60.dp, 90.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TvScreenLabel(item.title, 17, foreground, weight = FontWeight.SemiBold,
                            maxLines = 2)
                        val metadata = item.episode?.label ?: listOfNotNull(
                            item.releaseYear.takeIf { it > 0 }?.toString(),
                            item.source.label
                        ).joinToString(" · ")
                        HomeLabel(metadata, 13,
                            if (focused) foreground.copy(alpha = .8f) else TvScreenColors.secondaryText,
                            maxLines = 1)
                    }
                }
            }
        }
    }
}
