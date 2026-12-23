package ru.movieq.tv.domain.search

import ru.movieq.tv.domain.model.TorrentItem
import java.util.Calendar
import java.util.Locale

/**
 * Оптимизации производительности сортировки (актуально для больших списков —
 * до ~500 раздач при 10 страницах поиска RuTracker):
 *
 * 1. Score-once-then-sort: Kotlin'овский `compareByDescending { selector(it) }`
 *    внутри `sortedWith` вызывает `selector()` заново на КАЖДОЕ сравнение двух
 *    элементов (комбинаторно ~O(n log n) вызовов), а не один раз на элемент.
 *    Здесь же счёт (сиды/дата/релевантность) считается один раз на элемент
 *    (O(n)) и кэшируется во временной структуре, а сам sortedWith сравнивает
 *    уже готовые примитивы (Int) — дёшево независимо от числа сравнений.
 * 2. Предкомпилированные Regex: `Regex("...")` компилирует паттерн заново при
 *    каждом вызове (создаёт java.util.regex.Pattern) — вынесены в companion
 *    object как val, компилируются один раз при загрузке класса.
 * 3. Query нормализуется один раз на весь список, а не на каждый элемент.
 */
class TorrentSorter {
    fun sort(source: List<TorrentItem>, query: String?, mode: Int): List<TorrentItem> {
        if (source.isEmpty()) return source
        return when (mode) {
            TorrentSortMode.SEEDS -> sortByScore(source) { parseSeeds(it.seeds).toLong() }
            // "Сегодня"/"Вчера" — очень частые значения в свежей выдаче RuTracker.
            // todayScore/yesterdayScore считаются ОДИН раз на весь список (через
            // Calendar.getInstance(), которая делает нетривиальный TimeZone
            // lookup), а не заново для каждой раздачи с такой датой.
            TorrentSortMode.DATE -> {
                val todayScore = currentDateScore()
                val yesterdayScore = currentDateScore(daysOffset = -1)
                sortByScore(source) { parseAddedDateScore(it.addedDate, todayScore, yesterdayScore) }
            }
            else -> sortByRelevance(source, query)
        }
    }

    /** Считает [score] один раз на элемент, затем сортирует по готовым числам. */
    private inline fun sortByScore(source: List<TorrentItem>, score: (TorrentItem) -> Long): List<TorrentItem> {
        val scored = ArrayList<ScoredItem>(source.size)
        for (item in source) scored.add(ScoredItem(item, score(item), 0, 0L))
        scored.sortByDescending { it.primary }
        return scored.map { it.item }
    }

    private fun sortByRelevance(source: List<TorrentItem>, query: String?): List<TorrentItem> {
        val normalizedQuery = normalizeSearchText(query)
        val terms = if (normalizedQuery.isEmpty()) emptyList() else normalizedQuery.split(WHITESPACE_REGEX)
        // См. комментарий в sort(): считаем один раз на весь список, а не на
        // каждый элемент через значения по умолчанию parseAddedDateScore().
        val todayScore = currentDateScore()
        val yesterdayScore = currentDateScore(daysOffset = -1)

        val scored = ArrayList<ScoredItem>(source.size)
        for (item in source) {
            val relevance = relevanceScore(item.title, normalizedQuery, terms)
            val seeds = parseSeeds(item.seeds)
            val date = parseAddedDateScore(item.addedDate, todayScore, yesterdayScore)
            scored.add(ScoredItem(item, relevance.toLong(), seeds, date))
        }

        scored.sortWith(
            compareByDescending<ScoredItem> { it.primary }
                .thenByDescending { it.seeds }
                .thenByDescending { it.date }
        )
        return scored.map { it.item }
    }

    /** Хранит уже посчитанные для элемента значения — сортировка их больше не пересчитывает. */
    private class ScoredItem(val item: TorrentItem, val primary: Long, val seeds: Int, val date: Long)

    private fun relevanceScore(title: String?, normalizedQuery: String, terms: List<String>): Int {
        if (title.isNullOrEmpty() || normalizedQuery.isEmpty()) return 0

        val normalizedTitle = normalizeSearchText(title)
        if (normalizedTitle.isEmpty()) return 0

        var score = 0
        var matchedTerms = 0
        var firstMatchIndex = Int.MAX_VALUE
        var previousIndex = -1
        var ordered = true

        score += when {
            normalizedTitle == normalizedQuery -> 10000
            normalizedTitle.startsWith("$normalizedQuery ") -> 7000
            normalizedTitle.endsWith(" $normalizedQuery") -> 7000
            normalizedTitle.contains(" $normalizedQuery ") -> 5000
            normalizedTitle.contains(normalizedQuery) -> 3500
            else -> 0
        }

        for (term in terms) {
            if (term.isEmpty()) continue
            val index = normalizedTitle.indexOf(term)
            if (index >= 0) {
                matchedTerms++
                firstMatchIndex = minOf(firstMatchIndex, index)
                score += 450
                if (index == 0 || normalizedTitle[index - 1] == ' ') score += 250
                if (normalizedTitle.startsWith(term)) score += 350
                if (previousIndex > index) ordered = false
                previousIndex = index
            } else {
                ordered = false
            }
        }

        if (matchedTerms == terms.size) {
            score += 1800
            if (ordered) score += 700
        } else if (matchedTerms > 0) {
            score += matchedTerms * 250
        }
        if (firstMatchIndex != Int.MAX_VALUE) score += maxOf(0, 300 - firstMatchIndex)

        // Штраф за длину применяем только к уже релевантным заголовкам (score > 0).
        // Иначе полностью нерелевантные результаты (score == 0, ни один термин не
        // совпал) начинали получать разный отрицательный score из-за длины title и
        // "перебивали" вторичную сортировку по сидам/дате в sort().
        if (score > 0) {
            val lengthPenalty = minOf(300, maxOf(0, normalizedTitle.length - normalizedQuery.length) / 2)
            score = maxOf(1, score - lengthPenalty)
        }
        return score
    }

    private fun normalizeSearchText(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        return value.lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(NON_ALPHANUMERIC_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    private fun parseSeeds(seeds: String?): Int {
        if (seeds.isNullOrEmpty()) return 0
        val matcher = DIGITS_REGEX.find(seeds.filterNot { it.isWhitespace() || it == '\u00a0' || it == '\u202f' })
        return matcher?.value?.toIntOrNull() ?: 0
    }

    // todayScore/yesterdayScore передаются снаружи (см. sort()), чтобы не
    // вызывать Calendar.getInstance() заново для каждой раздачи со значением
    // "Сегодня"/"Вчера" — при сортировке по дате это самые частые значения.
    private fun parseAddedDateScore(
        date: String?,
        todayScore: Int = currentDateScore(),
        yesterdayScore: Int = currentDateScore(daysOffset = -1)
    ): Long {
        if (date.isNullOrEmpty()) return 0

        val normalized = date.trim().lowercase(Locale.ROOT)

        if (normalized.startsWith("сегодня")) return withTime(todayScore, date)
        if (normalized.startsWith("вчера")) return withTime(yesterdayScore, date)

        ISO_DATE_REGEX.find(date)?.let { match ->

            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val day = match.groupValues[3].toInt()
            return withTime(year * 10000 + month * 100 + day, date)
        }

        DOTTED_DATE_REGEX.find(date)?.let { match ->
            val day = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            var year = match.groupValues[3].toInt()
            if (year < 100) year += 2000
            return withTime(year * 10000 + month * 100 + day, date)
        }

        NAMED_MONTH_DATE_REGEX.find(date)?.let { match ->
            val day = match.groupValues[1].toInt()
            val month = monthNumber(match.groupValues[2])
            val year = 2000 + match.groupValues[3].toInt()
            return withTime(year * 10000 + month * 100 + day, date)
        }

        return 0
    }

    private fun withTime(dayScore: Int, text: String): Long {
        val time = TIME_REGEX.find(text)
        val hour = time?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..23 } ?: 0
        val minute = time?.groupValues?.get(2)?.toIntOrNull()?.takeIf { it in 0..59 } ?: 0
        return dayScore.toLong() * 10000 + hour * 100 + minute
    }

    private fun currentDateScore(daysOffset: Int = 0): Int {
        val calendar = Calendar.getInstance()
        if (daysOffset != 0) calendar.add(Calendar.DAY_OF_MONTH, daysOffset)
        return calendar.get(Calendar.YEAR) * 10000 +
            (calendar.get(Calendar.MONTH) + 1) * 100 +
            calendar.get(Calendar.DAY_OF_MONTH)
    }

    private fun monthNumber(month: String): Int {
        val lower = month.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("янв") || lower.startsWith("jan") -> 1
            lower.startsWith("фев") || lower.startsWith("feb") -> 2
            lower.startsWith("мар") || lower.startsWith("mar") -> 3
            lower.startsWith("апр") || lower.startsWith("apr") -> 4
            lower.startsWith("май") || lower.startsWith("may") -> 5
            lower.startsWith("июн") || lower.startsWith("jun") -> 6
            lower.startsWith("июл") || lower.startsWith("jul") -> 7
            lower.startsWith("авг") || lower.startsWith("aug") -> 8
            lower.startsWith("сен") || lower.startsWith("sep") -> 9
            lower.startsWith("окт") || lower.startsWith("oct") -> 10
            lower.startsWith("ноя") || lower.startsWith("nov") -> 11
            lower.startsWith("дек") || lower.startsWith("dec") -> 12
            else -> 0
        }
    }

    private companion object {
        // Предкомпилированные regex-паттерны: компилируются один раз при загрузке
        // класса, а не заново на каждый вызов parse*/normalize* для каждого элемента.
        val WHITESPACE_REGEX = Regex("\\s+")
        val NON_ALPHANUMERIC_REGEX = Regex("[^0-9a-zа-я]+")
        val DIGITS_REGEX = Regex("\\d+")
        val TIME_REGEX = Regex("(?:^|\\s)(\\d{1,2}):(\\d{2})")
        val ISO_DATE_REGEX = Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})")
        val DOTTED_DATE_REGEX = Regex("(\\d{1,2})\\.(\\d{1,2})\\.(\\d{2,4})")
        val NAMED_MONTH_DATE_REGEX = Regex("(\\d{1,2})-([А-Яа-яA-Za-z]{3})-(\\d{2})")
    }
}
