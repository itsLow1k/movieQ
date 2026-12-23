package ru.movieq.tv.ui.hdrezka

import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle

/** The last catalogue view, retained in memory while the app process is alive. */
internal data class HdRezkaResults(
    val query: String,
    val titles: List<HdRezkaTitle>,
    val client: HdRezkaClient?,
    val status: String?,
    val focusedIndex: Int,
    val firstVisibleIndex: Int,
    val scrollOffset: Int,
    val posters: HdRezkaPosterLoader
)
