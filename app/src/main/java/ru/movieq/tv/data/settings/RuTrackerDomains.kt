package ru.movieq.tv.data.settings

import ru.movieq.tv.config.RuTrackerSite

/** Domain addresses only. Authentication remains in the existing per-origin storage. */
object RuTrackerDomains {
    const val MAX_SAVED = 12
    val examples = listOf(RuTrackerSite.DEFAULT.host, RuTrackerSite.LEGACY.host)

    fun normalize(input: String): String? = input.takeIf { it.isNotBlank() }?.let(RuTrackerSite::fromInput)?.host

    fun choices(saved: List<String>, current: String, hidden: Set<String>): List<String> =
        (listOf(current) + saved + examples).mapNotNull(::normalize).distinct()
            .filter { it == current || it !in hidden }

    fun upsert(saved: List<String>, input: String): List<String> {
        val host = requireNotNull(normalize(input)) { "Введите корректный домен сайта" }
        val result = (listOf(host) + saved).mapNotNull(::normalize).distinct().filterNot { it in examples }
        require(result.size <= MAX_SAVED) { "Можно сохранить до $MAX_SAVED своих доменов. Сначала удалите один." }
        return result
    }
}
