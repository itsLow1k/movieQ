package ru.movieq.tv.ui.main

import java.io.IOException
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.source.hdrezka.SavedViewing
import ru.movieq.tv.data.source.rutor.RutorTorrentFileSource
import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

internal suspend fun continueWatchingFeed(
    results: List<TorrentItem>,
    fileOnly: Boolean,
    unfinished: (TorrentItem) -> SavedViewing?,
    playableSavedItems: suspend (List<TorrentItem>) -> Set<TorrentItem>
): List<SavedViewing> {
    val items = results.distinctBy(TorrentHistoryStore::libraryKey)
    val local = items.filterTo(linkedSetOf()) { item ->
        item.source != TorrentSource.HD_REZKA &&
            !(item.source == TorrentSource.RU_TRACKER && RuTrackerTorrentClient.hasTorrentLink(item)) &&
            !RutorTorrentFileSource.hasFileLink(item) &&
            (fileOnly || runCatching { RuTrackerTorrentClient.normalizeMagnet(item.magnetUrl) }.isFailure)
    }
    val playable = if (local.isEmpty()) emptySet() else try {
        playableSavedItems(local.toList())
    } catch (_: IOException) {
        emptySet()
    }
    return items.mapNotNull { item ->
        when {
            item.source == TorrentSource.HD_REZKA -> unfinished(item)
            item in local && item !in playable -> null
            else -> SavedViewing(item, 0, 0)
        }
    }
}
