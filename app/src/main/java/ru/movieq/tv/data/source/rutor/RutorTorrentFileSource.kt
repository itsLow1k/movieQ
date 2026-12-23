package ru.movieq.tv.data.source.rutor

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import ru.movieq.tv.data.source.rutracker.TorrentMetainfo
import ru.movieq.tv.domain.model.MagnetLink
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.torrserver.TorrentFileSource

internal class RutorTorrentFileSource(private val http: OkHttpClient? = null) : TorrentFileSource {
    override fun canResolveTorrent(item: TorrentItem?): Boolean = item?.let(::hasFileLink) == true

    override suspend fun prepareTorrent(item: TorrentItem): TorrentPayload {
        val mirror = item.url.toHttpUrlOrNull()?.takeIf { it.isHttps }
        val file = item.downloadUrl.toHttpUrlOrNull()
        if (mirror == null || file == null || !hasFileLink(item)) {
            throw IOException("Rutor: для этой раздачи нет пригодной ссылки на файл .torrent.")
        }
        val bytes = RutorClient(mirror.toString(), http).download(file)
        if (!TorrentMetainfo.isValid(bytes)) throw IOException("Rutor: получен повреждённый файл .torrent.")
        return TorrentPayload("rutor-" + RutorSite.releaseId(item.url), bytes)
    }

    override suspend fun getMagnet(item: TorrentItem): String =
        if (item.magnetUrl.isNotBlank()) MagnetLink.normalize(item.magnetUrl)
        else throw IOException("Rutor: у этой раздачи нет magnet-ссылки.")

    companion object {
        fun hasFileLink(item: TorrentItem): Boolean {
            if (item.source != TorrentSource.RUTOR || RutorSite.releaseId(item.url) == null) return false
            val mirror = item.url.toHttpUrlOrNull() ?: return false
            val file = item.downloadUrl.toHttpUrlOrNull() ?: return false
            return mirror.isHttps && mirror.username.isEmpty() && mirror.password.isEmpty() &&
                RutorSite.allowsDownload(mirror, file)
        }
    }
}
