package ru.movieq.tv.data.settings

import ru.movieq.tv.config.SearchDefaults
import ru.movieq.tv.domain.search.TorrentSortMode

data class SearchSettings(
    val sortMode: Int = SearchDefaults.SORT_MODE,
    val historyEnabled: Boolean = SearchDefaults.HISTORY_ENABLED,
    val clearHistoryOnExit: Boolean = SearchDefaults.CLEAR_HISTORY_ON_EXIT,
    val maxHistoryItems: Int = SearchDefaults.MAX_HISTORY_ITEMS,
    val maxVisibleResults: Int = SearchDefaults.MAX_VISIBLE_RESULTS,
    val showLaunchedOnMain: Boolean = SearchDefaults.SHOW_LAUNCHED_ON_MAIN,
    val maxLaunchedItems: Int = SearchDefaults.MAX_LAUNCHED_ITEMS,
    val maxSearchPages: Int = SearchDefaults.MAX_SEARCH_PAGES
) {
    fun normalized(): SearchSettings = copy(
        sortMode = when (sortMode) {
            TorrentSortMode.RELEVANCE, TorrentSortMode.SEEDS, TorrentSortMode.DATE -> sortMode
            else -> SearchDefaults.SORT_MODE
        },
        maxHistoryItems = maxHistoryItems.coerceIn(1, SearchDefaults.SAFE_MAX_HISTORY_ITEMS),
        maxVisibleResults = maxVisibleResults.coerceIn(1, SearchDefaults.SAFE_MAX_RESULTS),
        maxLaunchedItems = maxLaunchedItems.coerceIn(1, SearchDefaults.SAFE_MAX_LAUNCHED_ITEMS),
        maxSearchPages = maxSearchPages.coerceIn(1, SearchDefaults.SAFE_MAX_SEARCH_PAGES)
    )
}

