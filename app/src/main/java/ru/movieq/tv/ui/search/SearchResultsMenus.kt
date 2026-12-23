package ru.movieq.tv.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.movieq.tv.domain.search.TorrentSortMode
import ru.movieq.tv.ui.theme.tvPanel

internal fun sortModeLabel(mode: Int): String =
    SORT_OPTIONS.firstOrNull { it.first == mode }?.second ?: "Релевантность"

internal val SORT_OPTIONS: List<Pair<Int, String>> = listOf(
    TorrentSortMode.RELEVANCE to "Релевантность",
    TorrentSortMode.SEEDS to "По сидам",
    TorrentSortMode.DATE to "По дате"
)

@Composable
internal fun VoiceOverMenu(
    modifier: Modifier,
    menuHeight: Dp,
    totalItems: Int,
    options: List<Pair<String, Int>>,
    currentVoiceOverFilter: String?,
    voiceOverButtonFocusRequester: FocusRequester,
    voiceOverFocusRequesters: List<FocusRequester>,
    onClose: () -> Unit,
    onSelect: (String?) -> Unit
) {
    val voiceOverScrollState = rememberScrollState()
    val voiceOverScrollScope = rememberCoroutineScope()
    val voiceOverOptionStridePx = with(LocalDensity.current) { 52.dp.roundToPx() }
    fun scrollVoiceOverOptionIntoView(index: Int) {
        voiceOverScrollScope.launch {
            // Поднимаем сфокусированный пункт к верхней части viewport.
            // Явные FocusRequester обходят встроенную focus-search логику,
            // поэтому verticalScroll сам не выполняет bring-into-view.
            voiceOverScrollState.animateScrollTo(
                (index * voiceOverOptionStridePx).coerceIn(0, voiceOverScrollState.maxValue)
            )
        }
    }
    // Здесь намеренно обычный Column + verticalScroll, а не LazyColumn:
    // для TV-навигации все FocusRequester должны быть одновременно
    // скомпонованы. LazyColumn создавал только видимые пункты, поэтому
    // фокус не мог перейти к вариантам ниже текущего viewport.
    Column(
        modifier = modifier
            .width(280.dp)
            .heightIn(max = menuHeight)
            .tvPanel()
            .verticalScroll(voiceOverScrollState)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SearchResultsButton(
            "Все (${totalItems})",
            Modifier
                .fillMaxWidth()
                .height(46.dp)
                .focusRequester(voiceOverFocusRequesters[0])
                .onPreviewKeyEvent {
                    if (it.key == Key.DirectionUp) {
                        if (it.type == KeyEventType.KeyDown) onClose()
                        true
                    } else false
                }
                .onFocusChanged { if (it.isFocused) scrollVoiceOverOptionIntoView(0) }
                .focusProperties {
                    up = voiceOverButtonFocusRequester
                    down = voiceOverFocusRequesters.getOrNull(1) ?: voiceOverFocusRequesters[0]
                },
            selected = currentVoiceOverFilter == null
        ) {
            onSelect(null)
        }
        options.forEachIndexed { index, (voiceOver, count) ->
            val requesterIndex = index + 1

            SearchResultsButton(
                "$voiceOver ($count)",
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .focusRequester(voiceOverFocusRequesters[requesterIndex])
                    .onFocusChanged { if (it.isFocused) scrollVoiceOverOptionIntoView(requesterIndex) }
                    .focusProperties {
                        up = voiceOverFocusRequesters[requesterIndex - 1]
                        down = voiceOverFocusRequesters.getOrNull(requesterIndex + 1) ?: voiceOverFocusRequesters[0]
                    },
                selected = currentVoiceOverFilter == voiceOver
            ) {
                onSelect(voiceOver)
            }
        }
    }
}

@Composable
internal fun SearchSortMenu(
    modifier: Modifier,
    currentSortMode: Int,
    sortButtonFocusRequester: FocusRequester,
    sortOptionFocusRequesters: List<FocusRequester>,
    onClose: () -> Unit,
    onSelect: (Int) -> Unit
) {
    Column(
        modifier
            .width(220.dp)
            .tvPanel()
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SORT_OPTIONS.forEachIndexed { index, (mode, label) ->
            SearchResultsButton(
                label,
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .focusRequester(sortOptionFocusRequesters[index])
                    .onPreviewKeyEvent {
                        if (index == 0 && it.key == Key.DirectionUp) {
                            if (it.type == KeyEventType.KeyDown) onClose()
                            true
                        } else false
                    }
                    .focusProperties {
                        up = sortOptionFocusRequesters.getOrNull(index - 1) ?: sortButtonFocusRequester
                        down = sortOptionFocusRequesters.getOrNull(index + 1) ?: sortOptionFocusRequesters.first()
                    },
                selected = currentSortMode == mode
            ) { onSelect(mode) }
        }
    }
}
