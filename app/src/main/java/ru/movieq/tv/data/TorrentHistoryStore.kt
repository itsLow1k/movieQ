package ru.movieq.tv.data

import ru.movieq.tv.config.AppConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient
import ru.movieq.tv.data.source.rutor.RutorSite
import java.io.File
import java.io.IOException
import java.security.MessageDigest

sealed class SavedTorrent {
    class Torrent(val payload: TorrentPayload) : SavedTorrent()
    class Magnet(val value: String) : SavedTorrent()
}

/** Files belong exclusively to the retained history entries, never to the search results. */
class TorrentHistoryStore(private val directory: File) {
    fun torrentFile(item: TorrentItem): File? = File(directory, key(item) + ".torrent").takeIf { it.isFile }

    fun key(item: TorrentItem): String = itemKey(item)

    companion object {
        private val legacyBase32Key = Regex("magnet-([A-Z2-7]{32})")

        fun libraryKey(item: TorrentItem): String =
            itemKey(if (item.source == TorrentSource.HD_REZKA) item.copy(episode = null) else item)

        fun itemKey(item: TorrentItem): String {
            if (item.source == TorrentSource.RUTOR) {
                val id = item.releaseId.ifBlank { RutorSite.releaseId(item.url).orEmpty() }
                return "rutor-" + (id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: sha256(item.url))
            }
            if (item.source == TorrentSource.HD_REZKA) {
                val path = item.url.toHttpUrlOrNull()?.encodedPath ?: item.url
                val episode = item.episode?.let { ":${it.season}:${it.number}" }.orEmpty()
                return "hdrezka-" + sha256(path + episode)
            }
            if (item.source == TorrentSource.JACRED) {
                // Tracker-local numeric IDs are not globally unique. Keep foreign trackers
                // separate even when their topic URL happens to use RuTracker's ?t= spelling.
                val magnet = runCatching { RuTrackerTorrentClient.magnetIdentity(item.magnetUrl) }.getOrNull()
                if (magnet != null) return "magnet-" + magnet.substringAfter("urn:btih:")
                return "jacred-" + sha256("${item.tracker}:${item.url}")
            }
            val topic = RuTrackerTorrentClient.extractTopicId(item.url)
                .ifEmpty { RuTrackerTorrentClient.extractTopicId(item.downloadUrl) }
            if (topic.isNotEmpty()) return "topic-$topic"
            val source = item.downloadUrl.ifBlank { item.url }
            return sha256(source)
        }

        private fun sha256(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun storageKind(item: TorrentItem): TorrentStorageKind = when {
        item.source == TorrentSource.HD_REZKA -> TorrentStorageKind.ONLINE
        torrentFile(item) != null -> TorrentStorageKind.FILE
        File(directory, key(item) + ".magnet").isFile -> TorrentStorageKind.MAGNET
        embeddedMagnet(item) != null -> TorrentStorageKind.MAGNET
        else -> TorrentStorageKind.NONE
    }

    fun read(item: TorrentItem, fileOnly: Boolean = false): SavedTorrent? {
        val key = key(item)
        val torrent = File(directory, "$key.torrent")
        if (torrent.isFile && torrent.length() in 1L..AppConfig.MAX_TORRENT_SIZE_BYTES.toLong()) {
            val bytes = torrent.readBytes()
            if (RuTrackerTorrentClient.looksLikeTorrent(bytes)) {
                return SavedTorrent.Torrent(TorrentPayload(key, bytes))
            }
        }
        if (fileOnly) return null
        val magnet = File(directory, "$key.magnet")
        val embedded = embeddedMagnet(item)
        val cached = if (magnet.isFile) {
            try {
                RuTrackerTorrentClient.normalizeMagnet(magnet.readText())
            } catch (_: IllegalStateException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        } else null
        if (cached == null) return embedded?.takeUnless { item.source == TorrentSource.RUTOR }?.let(SavedTorrent::Magnet)
        // Old versions saved only BTIH. A fresh search can supply the lost tracker hints.
        val upgraded = embedded?.takeIf {
            '&' !in cached && RuTrackerTorrentClient.magnetIdentity(it) == RuTrackerTorrentClient.magnetIdentity(cached)
        }
        return SavedTorrent.Magnet(upgraded ?: cached)
    }

    private fun embeddedMagnet(item: TorrentItem): String? =
        runCatching { RuTrackerTorrentClient.normalizeMagnet(item.magnetUrl) }.getOrNull()

    fun save(item: TorrentItem, content: SavedTorrent) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Не удалось создать папку истории")
        val extension = if (content is SavedTorrent.Torrent) ".torrent" else ".magnet"
        val target = File(directory, key(item) + extension)
        val temporary = File(directory, target.name + ".tmp")
        try {
            val bytes = when (content) {
                is SavedTorrent.Torrent -> content.payload.bytes.also {
                    require(RuTrackerTorrentClient.looksLikeTorrent(it)) { "Некорректный .torrent" }
                }
                is SavedTorrent.Magnet -> RuTrackerTorrentClient.normalizeMagnet(content.value).toByteArray()
            }
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(target)) {
                // File.renameTo replaces on Android; Windows needs the old target removed first.
                if (!target.isFile || !target.delete() || !temporary.renameTo(target)) {
                    throw IOException("Не удалось сохранить торрент в истории")
                }
            }
            // Retain only the preferred representation for this entry.
            val other = File(directory, key(item) + if (extension == ".torrent") ".magnet" else ".torrent")
            if (other.exists() && !other.delete()) throw IOException("Не удалось удалить старый файл истории")
        } finally {
            temporary.delete()
        }
    }

    fun retain(items: List<TorrentItem>) {
        val keys = items.map(::key).toSet()
        directory.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val knownType = file.extension == "torrent" || file.extension == "magnet"
            if (knownType && file.nameWithoutExtension in keys) return@forEach
            // Migrate old Base32 cache names before removing entries outside the current library.
            val oldHash = legacyBase32Key.matchEntire(file.nameWithoutExtension)?.groupValues?.get(1)
            if (knownType && oldHash != null) {
                val hex = RuTrackerTorrentClient.magnetIdentity("magnet:?xt=urn:btih:$oldHash").substringAfter("urn:btih:")
                val newKey = "magnet-$hex"
                val target = File(directory, "$newKey.${file.extension}")
                if (newKey in keys && !target.exists()) {
                    if (!file.renameTo(target)) throw IOException("Не удалось обновить файл истории ${file.name}")
                    return@forEach
                }
            }
            if (!file.delete()) throw IOException("Не удалось удалить файл истории ${file.name}")
        }
    }
}
