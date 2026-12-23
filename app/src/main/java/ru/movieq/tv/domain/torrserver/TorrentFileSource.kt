package ru.movieq.tv.domain.torrserver

import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload

/** Provider capabilities needed to prepare a torrent for an external player. */
interface TorrentFileSource {
    suspend fun getMagnet(item: TorrentItem): String
    fun canResolveTorrent(item: TorrentItem?): Boolean
    suspend fun prepareTorrent(item: TorrentItem): TorrentPayload
}
