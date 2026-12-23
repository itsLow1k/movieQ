package ru.movieq.tv.domain.model

/**
 * Не data class: содержит поле ByteArray, для которого сгенерированные data
 * class equals()/hashCode() сравнивали бы содержимое массива побайтово (или,
 * что ещё хуже, IDE предупреждает именно потому, что стандартная реализация
 * ByteArray.equals()/hashCode() в JVM сравнивает identity, а не содержимое —
 * значит автогенерированные data class equals()/hashCode() были бы
 * семантически некорректны для этого поля). Экземпляры TorrentPayload нигде
 * не сравниваются на равенство и не используются как ключи map/set — обычный
 * class с val-полями полностью покрывает реальное использование без риска
 * скрытых багов от автогенерированного equals/hashCode.
 */
class TorrentPayload(
    val topicId: String = "unknown",
    val bytes: ByteArray
)
