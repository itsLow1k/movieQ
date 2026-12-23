package ru.movieq.tv.config

import ru.movieq.tv.domain.search.TorrentSortMode

object SearchDefaults {
    const val SORT_MODE: Int = TorrentSortMode.SEEDS
    const val HISTORY_ENABLED: Boolean = true
    const val CLEAR_HISTORY_ON_EXIT: Boolean = false
    const val MAX_HISTORY_ITEMS: Int = 5
    const val MAX_VISIBLE_RESULTS: Int = 20
    const val SHOW_LAUNCHED_ON_MAIN: Boolean = true
    const val MAX_LAUNCHED_ITEMS: Int = 10
    // RuTracker отдаёт не более 10 страниц выдачи (start=0..450 с шагом 50) —
    // это одновременно и значение по умолчанию, и максимально допустимое.
    const val MAX_SEARCH_PAGES: Int = 10

    const val SAFE_MAX_HISTORY_ITEMS: Int = 50
    const val SAFE_MAX_RESULTS: Int = 1000
    const val SAFE_MAX_LAUNCHED_ITEMS: Int = 50
    const val SAFE_MAX_SEARCH_PAGES: Int = 10
}

