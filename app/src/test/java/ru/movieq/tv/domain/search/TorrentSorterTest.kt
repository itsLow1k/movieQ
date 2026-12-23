package ru.movieq.tv.domain.search

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem

class TorrentSorterTest {
    @Test fun thousandsSeparatorsAndUnknownSeeds() {
        val source = listOf("50", "1\u00a0234", "2\u202f345", "3 456", "", "0").map { TorrentItem(seeds = it) }
        assertEquals(listOf(source[3], source[2], source[1], source[0], source[4], source[5]), TorrentSorter().sort(source, "", TorrentSortMode.SEEDS))
    }

    @Test fun latestTimeWinsWithinDayAcrossDateFormats() {
        val source = listOf("13.11.2026 01:00", "2026-11-13 23:00", "13-Ноя-26 12:00", "12.11.2026 23:59").map { TorrentItem(addedDate = it) }
        assertEquals(listOf(source[1], source[2], source[0], source[3]), TorrentSorter().sort(source, "", TorrentSortMode.DATE))
    }

    @Test fun todayAndYesterdayRetainTime() {
        val source = listOf("Сегодня 01:00", "Вчера 23:59", "Сегодня 12:00").map { TorrentItem(addedDate = it) }
        assertEquals(listOf(source[2], source[0], source[1]), TorrentSorter().sort(source, "", TorrentSortMode.DATE))
    }
}
