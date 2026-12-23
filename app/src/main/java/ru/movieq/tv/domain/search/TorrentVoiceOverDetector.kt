package ru.movieq.tv.domain.search

import java.util.Locale

/**
 * Оптимизации производительности (см. также doc-комментарий [ru.movieq.tv.domain.search.TorrentSorter]):
 * detectAll() вызывается для КАЖДОГО найденного результата поиска (до нескольких
 * сотен раздач за один поиск по 10 страницам RuTracker), поэтому:
 *  1. Регулярные выражения нормализации текста компилируются один раз при
 *     загрузке класса (companion val), а не заново на каждый вызов normalize().
 *  2. Ключевые слова алиасов (needles) нормализуются один раз при загрузке
 *     класса, а не на каждый вызов containsAny() для каждого элемента —
 *     раньше normalize(needle) пересчитывался заново для ~50 статических
 *     строк на каждую раздачу.
 */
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
        return detectAll(title).firstOrNull() ?: OTHER
    }

    // БАГ: раньше сопоставление шло через обычный normalized.contains(needle) —
    // обычную проверку подстроки БЕЗ учёта границ слов. Часть needle-ов короткие
    // и неоднозначные ("dub", "rhs", "orig", "mvo") — например, "dub" является
    // подстрокой слова "dubstep" (музыкальный жанр, встречается в названиях
    // концертных/музыкальных раздач), поэтому такая раздача ошибочно получала бы
    // тег озвучки "Дубляж", хотя к дубляжу отношения не имеет. Та же самая
    // категория ошибки уже была найдена и исправлена в
    // RuTrackerParser.containsAny() (см. комментарий там про "тв"/"nf"/"rip") —
    // здесь используется тот же приём: и текст, и needle обрамляются пробелами,
    // поэтому короткие needle сопоставляются только как отдельные слова, а не
    // как подстрока внутри произвольного слова.
    fun detectAll(title: String?): List<String> {
        val normalized = normalize(title)
        if (normalized.isEmpty()) return emptyList()
        val paddedNormalized = " $normalized "

        return POPULAR_ALIASES
            .filter { alias -> alias.normalizedNeedles.any { needle -> paddedNormalized.contains(" $needle ") } }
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
        .replace(WHITESPACE_REGEX, " ")
        .trim()

    private class Alias(val label: String, needles: Array<String>) {
        // Вычисляется один раз при инициализации companion object, а не на
        // каждый вызов detectAll() для каждой раздачи.
        val normalizedNeedles: List<String> = needles.map(::normalize)
    }

    private val NON_ALPHANUMERIC_REGEX = Regex("[^0-9a-zа-я]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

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
