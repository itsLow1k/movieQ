package ru.movieq.tv.domain.search

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem

class TorrentResultFilterTest {
    @Test fun voiceBeyondFirstTwentyIsStillAvailable() {
        val source = (1..50).map { TorrentItem(title = if (it > 20) "Movie LostFilm $it" else "Movie DUB $it") }
        val results = TorrentResultFilter.visibleItems(source, "LostFilm", 20)
        assertEquals(20, results.size)
        assertEquals(source[20], results.first())
        assertEquals(source[39], results.last())
    }

    @Test fun filteringPreservesSortAndHonorsLimit() {
        val source = listOf(TorrentItem(title = "LostFilm", seeds = "2"), TorrentItem(title = "LostFilm DUB", seeds = "150"))
        val sorted = TorrentSorter().sort(source, "", TorrentSortMode.SEEDS)
        assertEquals(listOf(source[1]), TorrentResultFilter.visibleItems(sorted, "LostFilm", 1))
        assertEquals(sorted, TorrentResultFilter.visibleItems(sorted, null, 20))
        assertTrue(TorrentResultFilter.visibleItems(sorted, "HDRezka", 20).isEmpty())
    }
}
