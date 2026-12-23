package ru.torrent.tv.search

import org.junit.Assert.*
import org.junit.Test
import ru.torrent.tv.model.TorrentItem
import ru.torrent.tv.rutracker.RuTrackerParser

/** Characterization probes for the review, NOT desired regression-test expectations. */
class SearchFilteringReviewProbe {
    private fun accepted(title: String, forum: String): Boolean {
        val method = RuTrackerParser::class.java.getDeclaredMethod(
            "isWantedVideoTorrent", String::class.java, String::class.java, String::class.java
        ).apply { isAccessible = true }
        return method.invoke(RuTrackerParser(), title, "", forum) as Boolean
    }

    @Test fun unknownNonVideoIsAccepted() {
        assertTrue(accepted("Набор текстур 2026", "Материалы для дизайна"))
    }

    @Test fun unlistedAudioForumIsAccepted() {
        assertTrue(accepted("Радиоспектакль — сборник", "Аудиоспектакли"))
    }

    @Test fun videoWithFlacTrackIsRejected() {
        assertFalse(accepted("Аниме / Anime (2024) BDRip 1080p FLAC", "Аниме"))
    }

    @Test fun filmNamedWindowsIsRejected() {
        assertFalse(accepted("Windows (1980) BDRip 1080p", "Зарубежное кино"))
    }

    @Test fun multiVoiceOverIsMislabeledAsDubbing() {
        assertEquals(listOf("Дубляж"), TorrentVoiceOverDetector.detectAll("Фильм (2024) MVO WEB-DL 1080p"))
    }

    @Test fun nonBreakingSpaceSeedCountIsSortedAsOne() {
        val high = TorrentItem(title = "1234 seeds", seeds = "1\u00a0234")
        val low = TorrentItem(title = "50 seeds", seeds = "50")
        assertEquals(listOf(low, high), TorrentSorter().sort(listOf(high, low), "", TorrentSortMode.SEEDS))
    }

    @Test fun sameDayDateSortIgnoresTime() {
        val early = TorrentItem(title = "early", addedDate = "13.11.2026 01:00")
        val late = TorrentItem(title = "late", addedDate = "13.11.2026 23:00")
        assertEquals(listOf(early, late), TorrentSorter().sort(listOf(early, late), "", TorrentSortMode.DATE))
    }

    @Test fun normalSeedSortWorks() {
        val low = TorrentItem(seeds = "2")
        val high = TorrentItem(seeds = "150")
        assertEquals(listOf(high, low), TorrentSorter().sort(listOf(low, high), "", TorrentSortMode.SEEDS))
    }
}
