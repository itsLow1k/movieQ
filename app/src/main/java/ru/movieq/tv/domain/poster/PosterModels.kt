package ru.movieq.tv.domain.poster

import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.search.TorrentVideoClassifier
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

enum class PosterProvider(val label: String) {
    OFF("Выключены"), CINEMETA("Cinemeta · без ключа"), TMDB("TMDB"), KINOPOISK("Кинопоиск · Unofficial API")
}

data class PosterSettings(
    val provider: PosterProvider = PosterProvider.CINEMETA,
    val tmdbToken: String = "",
    val kinopoiskKey: String = "",
    val enabled: Boolean = true
) {
    val isEnabled: Boolean get() = enabled && provider != PosterProvider.OFF
    val requiresCredential: Boolean get() = provider == PosterProvider.TMDB || provider == PosterProvider.KINOPOISK
    val isConfigured: Boolean get() = !requiresCredential || credential.isNotEmpty()
    val credential: String get() = when (provider) {
        PosterProvider.TMDB -> tmdbToken
        PosterProvider.KINOPOISK -> kinopoiskKey
        PosterProvider.OFF, PosterProvider.CINEMETA -> ""
    }
    // Never accidentally expose credentials in diagnostics.
    override fun toString() = "PosterSettings(provider=$provider, enabled=$enabled, configured=$isConfigured)"

    companion object {
        fun validCredential(value: String) = value.length <= 4096 && value.all { it.code in 33..126 }
    }
}

internal fun posterDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal fun posterDigest(value: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(value).joinToString("") { "%02x".format(it) }

data class PosterQuery(val titles: List<String>, val year: Int?, val series: Boolean) {
    val identity: String get() = "${normalize(titles.first())}|${year ?: 0}|$series"

    companion object {
        private val yearPattern = Regex("(?<![\\p{L}\\d])(?:18[89]\\d|19\\d{2}|20\\d{2})(?!\\d)")
        private val season = Regex("(?iu)(?:\\bS\\d{1,2}(?:E\\d+)?\\b|сезон|сезоны|серии|сериал|season)")
        private val release = Regex("(?iu)(?:\\b(?:480|576|720|1080|2160|4320)[pi]\\b|\\b(?:WEB[- .]?DL|WEBRip|BDRip|BDRemux|Blu[- .]?Ray|DVD[- .]?Rip|HDRip|HDTV|x26[45]|HEVC|AVC|DUB|MVO|AVO)\\b|\\bS\\d{1,2}(?:E\\d+)?\\b|(?:сезоны?|серии|season)\\s*[:\\d])")

        fun from(item: TorrentItem): PosterQuery? {
            if (TorrentVideoClassifier.classify(item.title, item.forumName, item.forumId) == TorrentVideoClassifier.Kind.NON_VIDEO) return null
            val raw = item.title.take(1000).replace('_', ' ')
            // Prefer bracketed release years: numeric titles (1917, 2001) are not dates.
            val years = yearPattern.findAll(raw).filter { it.range.first > 0 }.toList()
            val date = years.firstOrNull { raw.substring(0, it.range.first).trimEnd().lastOrNull() in listOf('(', '[') }
                ?: years.firstOrNull { raw.substring(0, it.range.first).any(Char::isLetter) }
            val year = item.releaseYear.takeIf { it in 1880..2099 } ?: date?.value?.toIntOrNull()
            var name = raw.substring(0, date?.range?.first ?: raw.length)
            name = name.replace(Regex("\\((\\d+)\\)"), "$1")
                .replace(Regex("(?iu)\\(([^()]*(?:часть|part|chapter)\\s*\\d+[^()]*)\\)"), "$1")
                .replace(Regex("\\[[^]]*]"), " ").replace(Regex("\\([^)]*\\)"), " ")
                .trim(' ', '(', '[', '-', '–', '—', ',')
            release.find(name)?.let { name = name.substring(0, it.range.first) }
            val titles = name.split(Regex("\\s*/\\s*|\\s+\\|\\s+")).map {
                it.replace(Regex("\\s+"), " ").trim(' ', '.', '-', '–', '—', '[', '(', ',')
            }.filter { normalize(it).isNotEmpty() && it.length <= 180 }.distinctBy(::normalize).take(3)
            return if (titles.isEmpty()) null else PosterQuery(titles, year, season.containsMatchIn("$raw ${item.forumName}"))
        }

        fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}

internal data class PosterCandidate(val id: String, val titles: List<String>, val year: Int?, val series: Boolean, val url: String,
    val description: String = "", val genres: String = "", val rating: String = "", val trailer: String = "")

internal object PosterMatcher {
    fun select(query: PosterQuery, candidates: List<PosterCandidate>): PosterCandidate? {
        val ranked = candidates.mapNotNull { candidate ->
            val laterSeason = query.series && candidate.series && query.year != null && candidate.year != null && candidate.year <= query.year
            if (query.year != null && candidate.year != null && kotlin.math.abs(query.year - candidate.year) > 1 && !laterSeason) return@mapNotNull null
            val match = query.titles.maxOf { title -> candidate.titles.maxOfOrNull { similarity(title, it) } ?: 0.0 }
            if (match < if (query.year == null) 1.0 else 0.86) return@mapNotNull null
            val score = match * 100 + when {
                query.year == null -> 0
                candidate.year == query.year -> 12
                candidate.year == null -> -12
                else -> 2
            } + if (query.series == candidate.series) 3 else 0
            candidate to score
        }.sortedByDescending { it.second }
        val first = ranked.firstOrNull() ?: return null
        // Equal-confidence remakes or unrelated works should keep the placeholder.
        if (ranked.drop(1).any { it.first.id != first.first.id && first.second - it.second < 2 }) return null
        return first.first
    }

    private fun similarity(a: String, b: String): Double {
        val left = PosterQuery.normalize(a)
        val right = PosterQuery.normalize(b)
        if (left == right && left.isNotEmpty()) return 1.0
        val l = left.split(' ').toSet()
        val r = right.split(' ').toSet()
        if (l.filter { it.all(Char::isDigit) }.toSet() != r.filter { it.all(Char::isDigit) }.toSet()) return 0.0
        if (minOf(l.size, r.size) < 3) return 0.0
        return 2.0 * l.intersect(r).size / (l.size + r.size)
    }
}
