package ru.movieq.tv.data

import ru.movieq.tv.domain.model.TorrentItem

enum class TorrentStorageKind(val label: String) {
    FILE("Файл сохранён"), MAGNET("Сохранён magnet"), NONE("Для открытия нужен источник поиска"), ONLINE("")
}

enum class WatchStatus(val label: String) {
    WATCHING("Смотрю"), WATCHED("Просмотрено")
}

data class LibraryFolder(val id: String, val name: String)

internal data class TorrentLibrary(
    val entries: List<TorrentLibraryEntry>,
    val folders: List<LibraryFolder>,
    val incomplete: Boolean = false
)

data class TorrentLibraryEntry(
    val id: String,
    val item: TorrentItem,
    val favorite: Boolean,
    val storage: TorrentStorageKind,
    val watchStatus: WatchStatus? = null,
    val folderIds: Set<String> = emptySet()
)
