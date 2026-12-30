package ru.movieq.tv.domain.search

import java.util.Locale

/** The first match supplies the row label. The filter keeps every matching label in priority order. */
object TorrentVoiceOverDetector {
    const val OTHER = "Остальные"

    /**
     * Канонический порядок меток для фильтра. Список формируется из
     * [POPULAR_ALIASES], поэтому он всегда содержит все реально распознаваемые
     * варианты и не требует ручной синхронизации с таблицей алиасов.
     */
    val POPULAR_LABELS: List<String> by lazy {
        POPULAR_ALIASES.map { it.label }.distinct()
    }

    fun detect(title: String?): String {
        val text = normalize(title)
        if (text.isEmpty()) return OTHER
        val padded = " $text "
        return POPULAR_ALIASES.firstOrNull { it.matches(padded) }?.label ?: OTHER
    }

    fun detectAll(title: String?): List<String> {
        val normalized = normalize(title)
        if (normalized.isEmpty()) return emptyList()
        val paddedNormalized = " $normalized "

        return POPULAR_ALIASES
            .filter { it.matches(paddedNormalized) }
            .map { it.label }
            .distinct()
    }

    /** "Other" groups releases without a recognized studio, even when MVO/DUB is known. */
    fun filterLabels(title: String?): List<String> {
        val detected = detectAll(title)
        return if (detected.any { it !in TRANSLATION_LABELS }) detected else detected + OTHER
    }

    private val TRANSLATION_LABELS = setOf("Дубляж", "Многоголосый", "Двухголосый", "Одноголосый", "Оригинал")

    private fun normalize(value: String?): String = value.orEmpty()
        .lowercase(Locale.ROOT)
        .replace('ё', 'е')
        .replace(NON_ALPHANUMERIC_REGEX, " ")
        .trim()

    private class Alias(val label: String, needles: Array<String>) {
        // Match whole words so that e.g. "dubstep" never counts as "dub".
        private val words = needles.map { " ${normalize(it)} " }.distinct()
        fun matches(padded: String) = words.any { padded.contains(it) }
    }

    private val NON_ALPHANUMERIC_REGEX = Regex("[^0-9a-zа-я]+")

    private val POPULAR_ALIASES = arrayListOf<Alias>(
        Alias("Red Head Sound", arrayOf("red head sound", "redheadsound", "rhs")),
        Alias("LostFilm", arrayOf("lostfilm", "lost film", "лостфильм", "лост фильм", "lf")),
        Alias("HDRezka", arrayOf("hdrezka", "hd rezka")),
        Alias("Кубик в Кубе", arrayOf("кубик в кубе", "kubik v kube", "kubikvkube", "kvk")),
        Alias("TVShows", arrayOf("tvshows", "tv shows")),
        Alias("Дубляж", arrayOf("dub", "dubbed", "дубляж", "дублированный", "дублированное", "дублированная", "дублированная дорожка")),
        Alias("Многоголосый", arrayOf("mvo", "многоголосый", "многоголосая", "многоголосое")),
        Alias("NewStudio", arrayOf("newstudio", "new studio", "ньюстудио", "нью студио")),
        Alias("AlexFilm", arrayOf("alexfilm", "alex film", "алексфильм", "алекс фильм")),
        Alias("ColdFilm", arrayOf("coldfilm", "cold film", "колдфильм", "колд фильм")),
        Alias("IdeaFilm", arrayOf("ideafilm", "idea film", "идеафильм", "идея фильм")),
        Alias("НеваФильм", arrayOf("невафильм", "neva film", "nevafilm")),
        Alias("Jaskier", arrayOf("jaskier", "джаскер", "яскер")),
        Alias("Пифагор", arrayOf("пифагор", "pifagor")),
        Alias("Кравец", arrayOf("кравец", "kravec")),
        Alias("LE-Production", arrayOf("le production", "leproduction", "le-production", "le prod")),
        Alias("Двухголосый", arrayOf("dvo")),
        Alias("Одноголосый", arrayOf("svo", "avo", "vo")),
        Alias("Оригинал", arrayOf("original", "orig", "оригинал", "оригинальная дорожка", "оригинальный звук", "звук оригинал")),
    )
}
