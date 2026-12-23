package ru.movieq.tv.ui.search

import ru.movieq.tv.data.source.rutracker.RuTrackerResourcePolicy

/** A challenge keeps its existing document/session; full loading stays enabled until a new search. */
internal class SearchWebLoadingPolicy {
    @Volatile var blockNetworkImages: Boolean = false
        private set

    fun beginHiddenSearch() { blockNetworkImages = true }
    fun requireFullPage() { blockNetworkImages = false }

    // Search results come from server HTML. Blocking this optional asset host keeps
    // its unreachable parser-blocking scripts from hiding already received rows.
    fun skipStaticResource(url: String): Boolean = blockNetworkImages &&
        RuTrackerResourcePolicy.isOptionalStaticAsset(url)
}
