package ru.movieq.tv.domain.search

import org.junit.Assert.*
import org.junit.Test

class TorrentVoiceOverDetectorTest {
    @Test fun firstMatchFollowsFilterPriorityRegardlessOfTitleOrder() {
        val title = "Original / MVO + DUB [HD-Rezka] LOST\t FILM"
        assertEquals("LostFilm", TorrentVoiceOverDetector.detect(title))
        assertEquals(listOf("LostFilm", "HDRezka", "Дубляж", "Многоголосый", "Оригинал"),
            TorrentVoiceOverDetector.detectAll(title))
        for (sample in listOf(title, null, "", "Dubstep", "LE-production", "озвучка Лост  Фильм", "original")) {
            assertEquals(TorrentVoiceOverDetector.detectAll(sample).firstOrNull() ?: TorrentVoiceOverDetector.OTHER,
                TorrentVoiceOverDetector.detect(sample))
        }
    }

    @Test fun multiVoiceIsNotDubbing() {
        assertEquals(listOf("Многоголосый"), TorrentVoiceOverDetector.detectAll("Movie MVO"))
        assertEquals(listOf("Дубляж"), TorrentVoiceOverDetector.detectAll("Movie DUB"))
    }

    @Test fun multipleTracksAndStudioAreRetained() {
        val labels = TorrentVoiceOverDetector.detectAll("Movie LostFilm DUB MVO Original")
        assertTrue(labels.containsAll(listOf("LostFilm", "Дубляж", "Многоголосый", "Оригинал")))
        assertTrue(TorrentVoiceOverDetector.detectAll("Dubstep movie").isEmpty())
    }

    @Test fun unknownStudiosAreGroupedWithoutLosingTranslationType() {
        assertEquals(listOf("Многоголосый", TorrentVoiceOverDetector.OTHER), TorrentVoiceOverDetector.filterLabels("Movie MVO (Syncmer)"))
        assertEquals(listOf("Дубляж", TorrentVoiceOverDetector.OTHER), TorrentVoiceOverDetector.filterLabels("Movie DUB (Leff Sound)"))
        assertEquals(listOf(TorrentVoiceOverDetector.OTHER), TorrentVoiceOverDetector.filterLabels("Movie"))
        assertFalse(TorrentVoiceOverDetector.OTHER in TorrentVoiceOverDetector.filterLabels("Movie MVO LostFilm"))
    }
}
