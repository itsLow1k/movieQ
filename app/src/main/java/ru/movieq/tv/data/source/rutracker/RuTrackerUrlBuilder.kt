package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.config.RuTrackerSite
import java.net.URLEncoder
import ru.movieq.tv.domain.search.TorrentSortMode

class RuTrackerUrlBuilder(val site: RuTrackerSite = RuTrackerSite.DEFAULT) {
    @Throws(Exception::class)
    fun buildSearchUrl(query: String, sortMode: Int = TorrentSortMode.SEEDS): String = buildString {
        append(site.searchUrlPrefix)
        append(URLEncoder.encode(query, "windows-1251"))
        // Values verified against the user-provided tracker form: o=1 date, o=10 seeds; s=2 descending.
        append("&o=").append(if (sortMode == TorrentSortMode.DATE) 1 else 10)
        append("&s=2")
        // Reset a remembered forum filter with the form's "all forums" value.
        // Hundreds of f[] values produce fragile multi-kilobyte URLs. Video filtering stays local.
        append("&f%5B%5D=-1")
    }
}
