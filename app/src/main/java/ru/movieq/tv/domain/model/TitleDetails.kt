package ru.movieq.tv.domain.model

import ru.movieq.tv.domain.poster.PosterQuery

data class TitleDetails(
    val item: TorrentItem,
    val name: String,
    val year: Int?,
    val description: String = "",
    val genres: String = "",
    val rating: String = "",
    val trailer: String? = null
) {
    val relatedQuery: String
        get() = item.searchQuery.trim().ifEmpty { name }

    companion object {
        private val unsafe = Regex("""(?iu)(://|magnet:|www\.|(?<![\p{L}\d])(?:сборник|коллекция|антология|collection|anthology)(?![\p{L}\d]))""")
        private val video = Regex("""https://(?:(?:www\.)?youtube\.com/watch\?v=|youtu\.be/)[\w-]{11}""")

        fun trailerUrl(value: String): String? = value.takeIf(video::matches)

        fun from(item: TorrentItem): TitleDetails {
            val query = PosterQuery.from(item)
            val title = when {
                unsafe.containsMatchIn(item.title) -> ""
                item.source == TorrentSource.HD_REZKA -> item.title.trim()
                else -> query?.titles?.firstOrNull().orEmpty()
            }
            return TitleDetails(item, title, query?.year ?: item.releaseYear.takeIf { it > 0 }, genres = item.genres)
        }
    }
}
