package ru.movieq.tv.domain.search

import java.util.Locale
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

enum class TorrentFilterField { TRACKER, YEAR, FORMAT }

data class TorrentFilterOptions(val trackers: List<String>, val years: List<Int>, val formats: List<String>) {
    val fields: List<TorrentFilterField> get() = buildList {
        if (trackers.isNotEmpty()) add(TorrentFilterField.TRACKER)
        if (years.isNotEmpty()) add(TorrentFilterField.YEAR)
        if (formats.isNotEmpty()) add(TorrentFilterField.FORMAT)
    }

    companion object {
        fun from(items: List<TorrentItem>): TorrentFilterOptions {
            val indexed = items.filter { it.source == TorrentSource.JACRED }
            fun values(select: (TorrentItem) -> String) = indexed.map(select).filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }.sortedBy { it.lowercase(Locale.ROOT) }
            return TorrentFilterOptions(values { it.tracker }, indexed.map { it.releaseYear }.filter { it > 0 }
                .distinct().sortedDescending(), values { it.videoFormat })
        }
    }
}
