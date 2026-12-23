package ru.movieq.tv.domain.torrserver

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.domain.model.MagnetLink

/**
 * Prepares .torrent files and magnet links so they can be
 * handed off to an external TorrServe app via Intent (see
 * [ru.movieq.tv.ui.torrserver.TorrServerController]).
 */
class TorrServerUseCase(
    private val ruTrackerTorrentClient: TorrentFileSource,
    private val rutorTorrentClient: TorrentFileSource? = null
) {
    private fun fileSource(item: TorrentItem): TorrentFileSource? = when (item.source) {
        TorrentSource.RU_TRACKER -> ruTrackerTorrentClient
        TorrentSource.RUTOR -> rutorTorrentClient
        else -> null
    }

    fun supportsTorrentFile(item: TorrentItem): Boolean =
        item.source == TorrentSource.RU_TRACKER || (fileSource(item)?.canResolveTorrent(item) == true)
    fun canOpen(item: TorrentItem?): Boolean = item != null && item.source != TorrentSource.HD_REZKA &&
        (item.magnetUrl.isNotBlank() || fileSource(item)?.canResolveTorrent(item) == true)

    @Throws(Exception::class)
    suspend fun prepareTorrentPayload(item: TorrentItem): TorrentPayload = withContext(Dispatchers.IO) {
        check(supportsTorrentFile(item)) { "Для этой раздачи доступна ссылка magnet." }
        checkNotNull(fileSource(item)).prepareTorrent(item)
    }

    @Throws(Exception::class)
    suspend fun prepareMagnet(item: TorrentItem): String = withContext(Dispatchers.IO) {
        if (item.magnetUrl.isNotBlank()) return@withContext MagnetLink.normalize(item.magnetUrl)
        when (item.source) {
            TorrentSource.RU_TRACKER -> ruTrackerTorrentClient.getMagnet(item)
            TorrentSource.RUTOR -> checkNotNull(rutorTorrentClient).getMagnet(item)
            TorrentSource.JACRED -> error("JacRed: у этой записи нет сохранённого magnet. Найдите раздачу через JacRed заново.")
            TorrentSource.HD_REZKA -> error("Откройте видео во встроенном плеере HDRezka.")
        }
    }
}
