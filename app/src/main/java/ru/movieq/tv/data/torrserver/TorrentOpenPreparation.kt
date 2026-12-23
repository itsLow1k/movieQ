package ru.movieq.tv.data.torrserver

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ru.movieq.tv.data.SavedTorrent
import ru.movieq.tv.data.settings.TorrServerAddMode
import ru.movieq.tv.data.settings.TorrServerSettings
import ru.movieq.tv.data.source.rutracker.TorrentMetainfo
import ru.movieq.tv.domain.model.MagnetLink
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.torrserver.TorrServerUseCase

internal data class PreparedTorrentOpen(val payloadToOpen: SavedTorrent, val payloadToKeep: SavedTorrent)

/** Selects the best local or remote representation before handing it to the player. */
internal class TorrentOpenPreparation(
    private val useCase: TorrServerUseCase,
    private val onFileFailure: (TorrentItem, Exception) -> Unit = { _, _ -> }
) {
    suspend fun prepare(
        torrent: TorrentItem,
        settings: TorrServerSettings,
        saved: SavedTorrent?,
        onMagnetRequested: () -> Unit = {}
    ): PreparedTorrentOpen {
        val mode = settings.addMode
        check(mode != TorrServerAddMode.TORRENT_ONLY || useCase.supportsTorrentFile(torrent) || saved is SavedTorrent.Torrent) {
            if (torrent.source == TorrentSource.RUTOR) "Rutor: для этой раздачи недоступен файл .torrent."
            else "JacRed предоставляет только magnet. Измените режим открытия в настройках TorrServe."
        }
        if (mode == TorrServerAddMode.MAGNET_ONLY && torrent.source == TorrentSource.RUTOR) {
            val magnet = runCatching { MagnetLink.normalize(torrent.magnetUrl) }.getOrNull()
            if (magnet != null) {
                val request = SavedTorrent.Magnet(magnet)
                return PreparedTorrentOpen(request, (saved as? SavedTorrent.Torrent) ?: request)
            }
        }
        when (saved) {
            is SavedTorrent.Torrent -> {
                val request = if (mode == TorrServerAddMode.MAGNET_ONLY) {
                    SavedTorrent.Magnet(withContext(Dispatchers.Default) {
                        TorrentMetainfo.toMagnet(saved.payload.bytes, torrent.title)
                    })
                } else saved
                // Keep the full file: switching modes must not lose offline metainfo.
                return PreparedTorrentOpen(request, saved)
            }
            is SavedTorrent.Magnet -> if (mode != TorrServerAddMode.TORRENT_ONLY) return PreparedTorrentOpen(saved, saved)
            null -> Unit
        }
        if (mode == TorrServerAddMode.MAGNET_ONLY || (!useCase.supportsTorrentFile(torrent) && mode == TorrServerAddMode.TORRENT_THEN_MAGNET)) {
            return prepareMagnet(torrent, onMagnetRequested)
        }
        val payload = try {
            if (mode == TorrServerAddMode.TORRENT_THEN_MAGNET) {
                // Reserve time for the fallback within the user's total opening timeout.
                val attemptMs = (settings.addTimeoutMs / 2).coerceAtLeast(1L)
                withTimeoutOrNull(attemptMs) { useCase.prepareTorrentPayload(torrent) }
            } else {
                useCase.prepareTorrentPayload(torrent)
            }
        } catch (error: Exception) {
            if (error is CancellationException || mode == TorrServerAddMode.TORRENT_ONLY) throw error
            onFileFailure(torrent, error)
            null
        }
        if (payload != null) {
            val file = SavedTorrent.Torrent(payload)
            return PreparedTorrentOpen(file, file)
        }
        return prepareMagnet(torrent, onMagnetRequested)
    }

    private suspend fun prepareMagnet(torrent: TorrentItem, onMagnetRequested: () -> Unit): PreparedTorrentOpen {
        onMagnetRequested()
        val magnet = SavedTorrent.Magnet(useCase.prepareMagnet(torrent))
        return PreparedTorrentOpen(magnet, magnet)
    }
}
