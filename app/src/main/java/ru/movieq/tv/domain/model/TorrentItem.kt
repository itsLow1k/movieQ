package ru.movieq.tv.domain.model

enum class TorrentSource(val label: String) {
    RU_TRACKER("RuTracker"), JACRED("JacRed"), HD_REZKA("HDRezka"),
    RUTOR("Rutor")
}

data class LibraryEpisode(val season: Int, val number: Int) {
    val label: String get() = "Сезон $season · Серия $number"
}

data class TorrentItem(
    val title: String = "",
    val url: String = "",
    val downloadUrl: String = "",
    val size: String = "",
    val seeds: String = "",
    val peers: String = "",
    val addedDate: String = "",
    val voiceOver: String = "",
    val forumId: Int = 0,
    val forumName: String = "",
    val source: TorrentSource = TorrentSource.RU_TRACKER,
    val magnetUrl: String = "",
    val tracker: String = "",
    val releaseYear: Int = 0,
    val videoFormat: String = "",
    val indexedQuality: Int = 0,
    val episode: LibraryEpisode? = null,
    val searchQuery: String = "",
    val releaseId: String = "",
    val genres: String = ""
)
