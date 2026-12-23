package ru.movieq.tv.domain.search

import ru.movieq.tv.domain.model.TorrentItem
import java.util.Locale

data class TorrentFilters(
    val resolution: Int? = null,
    val maxSizeGiB: Int? = null,
    val hideWithoutSeeds: Boolean = false,
    val tracker: String? = null,
    val releaseYear: Int? = null,
    val videoFormat: String? = null
) {
    val activeCount = listOf(resolution != null, maxSizeGiB != null, hideWithoutSeeds,
        tracker != null, releaseYear != null, videoFormat != null).count { it }


    private val titleResolutionPattern = resolution?.let {
        if (it == 2160) UHD else Regex("(?<!\\d)${it}[pi]?(?!\\d)", RegexOption.IGNORE_CASE)
    }

    fun matches(item: TorrentItem): Boolean {
        if (hideWithoutSeeds && item.seeds.none { it in '1'..'9' }) return false
        if (tracker != null && !tracker.equals(item.tracker, ignoreCase = true)) return false
        if (releaseYear != null && releaseYear != item.releaseYear) return false
        if (videoFormat != null && !videoFormat.equals(item.videoFormat, ignoreCase = true)) return false
        if (resolution != null) {
            if (item.indexedQuality > 0) { if (item.indexedQuality != resolution) return false }
            else if (titleResolutionPattern?.containsMatchIn(item.title) != true) return false
        }
        return maxSizeGiB == null || sizeGiB(item.size)?.let { it <= maxSizeGiB } == true
    }

    companion object {
        private val UHD = Regex("(?<!\\d)(?:2160[pi]?|4k)(?!\\d)", RegexOption.IGNORE_CASE)
        private val SIZE = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*([kmgtкмгт])(?:i?b|б)", RegexOption.IGNORE_CASE)
        fun sizeGiB(text: String): Double? {
            val match = SIZE.find(text.replace('\u00a0', ' ')) ?: return null
            val amount = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            return amount * when (match.groupValues[2].lowercase(Locale.ROOT)) {
                "k", "к" -> 1.0 / (1024 * 1024)
                "m", "м" -> 1.0 / 1024
                "t", "т" -> 1024.0
                else -> 1.0
            }
        }
    }
}
