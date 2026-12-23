package ru.movieq.tv.data

import ru.movieq.tv.domain.model.TorrentItem

enum class TorrentStorageKind(val label: String) {
    FILE("Файл сохранён"), MAGNET("Сохранён magnet"), NONE("Для открытия нужен источник поиска"), ONLINE("")
}

data class TorrentLibraryEntry(
    val id: String,
    val item: TorrentItem,
    val favorite: Boolean,
    val storage: TorrentStorageKind
)
