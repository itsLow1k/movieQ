package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.domain.model.TorrentItem

class RuTrackerSearchService(
    private val parser: RuTrackerParser
) {
    data class SearchPageResult(
        val items: List<TorrentItem>,
        val sessionProblem: String,
        val normalTrackerPage: Boolean
    )

    fun parseHtml(html: String?): SearchPageResult {
        val problem = parser.detectSessionProblem(html)
        return SearchPageResult(if (problem.isEmpty()) parser.parseTorrentItems(html) else emptyList(),
            problem, parser.isNormalTrackerPage(html))
    }
}
