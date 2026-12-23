package ru.movieq.tv.ui.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.search.TorrentFilters
import ru.movieq.tv.domain.search.TorrentResultFilter
import ru.movieq.tv.domain.search.TorrentSortMode
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.domain.search.TorrentVoiceOverDetector

/** Keeps the loaded result set, ordering, filters and display limit together. */
internal class SearchResultSelection(private val sorter: TorrentSorter) {
    var items by mutableStateOf<List<TorrentItem>>(emptyList())
        private set
    var visibleItems by mutableStateOf<List<TorrentItem>>(emptyList())
        private set
    var voiceOverOptions by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var sortMode by mutableIntStateOf(TorrentSortMode.SEEDS)
        private set
    var voiceOverFilter by mutableStateOf<String?>(null)
        private set
    var filters by mutableStateOf(TorrentFilters())
        private set

    private var matchingItems by mutableStateOf<List<TorrentItem>>(emptyList())
    val matchingCount: Int get() = matchingItems.size
    val reportedCount: Int get() = if (voiceOverFilter == null && filters.activeCount == 0) totalFoundCount else matchingCount

    private var query: String? = null
    private var totalFoundCount by mutableIntStateOf(0)
    private var pageSize = 1
    private var visibleLimit = 1
    private var sortedItems = emptyList<TorrentItem>()
    private var voiceOverLabelsCache = emptyMap<String, List<String>>()

    fun reset(query: String?, items: List<TorrentItem>, sortMode: Int, totalFoundCount: Int, maxVisibleResults: Int) {
        this.query = query
        this.items = items
        this.totalFoundCount = totalFoundCount.coerceAtLeast(items.size)
        this.sortMode = sortMode
        pageSize = maxVisibleResults.coerceAtLeast(1)
        visibleLimit = pageSize
        voiceOverFilter = null
        filters = TorrentFilters()
        sortedItems = if (items.isEmpty()) items else sorter.sort(items, query, sortMode)
        voiceOverLabelsCache = buildVoiceOverLabelsCache(items)
        voiceOverOptions = voiceOverOptions(items)
        updateMatches()
    }

    fun changeSort(mode: Int): Boolean {
        if (sortMode == mode) return false
        sortMode = mode
        sortedItems = sorter.sort(items, query, mode)
        updateMatches()
        return true
    }

    fun changeVoiceOver(filter: String?) {
        voiceOverFilter = filter
        updateMatches()
    }

    fun changeFilters(updated: TorrentFilters) {
        filters = updated
        visibleLimit = pageSize
        updateMatches()
    }

    fun showMore() {
        visibleLimit += minOf(pageSize, matchingItems.size - visibleLimit)
        visibleItems = matchingItems.take(visibleLimit)
    }

    private fun updateMatches() {
        matchingItems = TorrentResultFilter.visibleItems(sortedItems, voiceOverFilter, Int.MAX_VALUE, ::voiceOverLabels, filters)
        visibleItems = matchingItems.take(visibleLimit)
    }

    private fun buildVoiceOverLabelsCache(source: List<TorrentItem>): Map<String, List<String>> =
        source.associate { item -> searchResultKey(item) to detectVoiceOverLabels(item) }

    private fun voiceOverOptions(source: List<TorrentItem>): List<Pair<String, Int>> {
        val counts = source
            .flatMap(::voiceOverLabels)
            .groupingBy { it }
            .eachCount()
        val priority = TorrentVoiceOverDetector.POPULAR_LABELS.withIndex().associate { it.value to it.index }
        val recognized = counts.keys
            .filter { it != TorrentVoiceOverDetector.OTHER && (counts[it] ?: 0) > 0 }
            .sortedWith(
                compareBy<String> { priority[it] ?: Int.MAX_VALUE }
                    .thenByDescending { counts[it] ?: 0 }
                    .thenBy { it }
            )
        val others = if ((counts[TorrentVoiceOverDetector.OTHER] ?: 0) > 0) listOf(TorrentVoiceOverDetector.OTHER) else emptyList()
        return (recognized + others).map { label -> label to counts.getValue(label) }
    }

    private fun voiceOverLabels(item: TorrentItem): List<String> =
        voiceOverLabelsCache[searchResultKey(item)] ?: detectVoiceOverLabels(item)

    private fun detectVoiceOverLabels(item: TorrentItem): List<String> {
        return TorrentVoiceOverDetector.filterLabels(if (item.source == TorrentSource.JACRED)
            "${item.title} ${item.voiceOver}" else item.title)
    }
}

internal fun searchResultKey(item: TorrentItem): String = if (item.source == TorrentSource.JACRED || item.source == TorrentSource.RUTOR)
    TorrentHistoryStore.itemKey(item) else item.url.ifBlank { item.downloadUrl.ifBlank { item.title } }
