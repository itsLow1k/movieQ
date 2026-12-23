package ru.movieq.tv.domain.search

import ru.movieq.tv.domain.model.TorrentItem

object TorrentResultFilter {
    /** The input is already sorted; the display limit must follow the voice filter. */
    fun visibleItems(
        sortedItems: List<TorrentItem>, voiceOver: String?, limit: Int,
        labels: (TorrentItem) -> List<String> = { TorrentVoiceOverDetector.filterLabels(it.title) },
        filters: TorrentFilters = TorrentFilters()
    ): List<TorrentItem> = sortedItems.asSequence()
        .filter { voiceOver == null || voiceOver in labels(it) }
        .filter(filters::matches)
        .take(limit.coerceAtLeast(0))
        .toList()
}
