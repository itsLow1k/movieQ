package ru.movieq.tv.data.source.rutracker

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.search.TorrentResultFilter
import ru.movieq.tv.domain.search.TorrentSortMode
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.domain.search.TorrentVoiceOverDetector

class RuTrackerAdditionalFixturesTest {
    private fun parse(name: String) = RuTrackerParser().parseTorrentItems(
        requireNotNull(javaClass.getResource("/rutracker/$name-sanitized.html")).readText()
    )

    @Test fun animeKeepsVideoAndRejectsGamesBooksSoundtracksAndStandaloneAudio() {
        val items = parse("anime")
        assertEquals(24, items.size)
        assertTrue(items.all { it.forumId in setOf(2186, 1105, 2491, 1389, 1391) })
        assertTrue(items.any { it.forumId == 2186 })
    }

    @Test fun firstSeriesPreservesMultipleTracksAndGroupsUnknownStudios() {
        val items = parse("series-one")
        assertEquals(34, items.size) // One additional video row has no torrent download link.
        val multi = items.first { it.title.contains("NewComers") }
        val labels = TorrentVoiceOverDetector.detectAll(multi.title)
        assertTrue(labels.containsAll(listOf("LostFilm", "HDRezka", "TVShows", "Многоголосый", "Дубляж", "Оригинал")))
        assertFalse(labels.contains("NewComers"))
        val sorted = TorrentSorter().sort(items, "", TorrentSortMode.SEEDS)
        val filtered = TorrentResultFilter.visibleItems(sorted, TorrentVoiceOverDetector.OTHER, 50)
        assertTrue(filtered.isNotEmpty())
        assertTrue(filtered.any { it.title.contains("MVO (Syncmer)") })
        assertTrue(filtered.all { TorrentVoiceOverDetector.OTHER in TorrentVoiceOverDetector.filterLabels(it.title) })
    }

    @Test fun secondSeriesKeepsFilmsAndRecognizesVoiceStudios() {
        val items = parse("series-two")
        assertEquals(33, items.size)
        val multi = items.first { it.title.contains("Dragon Money Studio") }
        val labels = TorrentVoiceOverDetector.detectAll(multi.title)
        assertTrue(labels.containsAll(listOf("Многоголосый", "HDRezka", "AlexFilm", "TVShows", "LostFilm", "Red Head Sound", "LE-Production")))
        assertFalse(labels.contains("Dragon Money Studio"))
        assertFalse("Дубляж" in labels)
        assertTrue(items.any { it.title.contains("Leff Sound") && TorrentVoiceOverDetector.OTHER in TorrentVoiceOverDetector.filterLabels(it.title) })
    }

    @Test fun tutorialsKeepScreenRecordingsAndExplicitVideoLessonLabels() {
        val items = parse("tutorials")
        assertEquals(50, items.size)
        assertTrue(items.any { it.title.contains("PcRec", ignoreCase = true) })
        assertTrue(items.any { it.title.contains("Декупажный новый год") })
        assertTrue(items.any { it.title.contains("P90X Generation Next") })
        assertEquals(items.size, items.map { it.url }.distinct().size)
    }
}
