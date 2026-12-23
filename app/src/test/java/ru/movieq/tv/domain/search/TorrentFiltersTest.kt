package ru.movieq.tv.domain.search

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem

class TorrentFiltersTest {
    @Test fun jacRedFiltersUseReturnedMetadataAndCombineWithExistingFilters() {
        val item = TorrentItem(title = "Movie 720p", tracker = "rutracker", releaseYear = 2010,
            videoFormat = "hdr", indexedQuality = 1080, seeds = "7", size = "1.19 GB")
        val filters = TorrentFilters(resolution = 1080, maxSizeGiB = 20, hideWithoutSeeds = true,
            tracker = "RuTracker", releaseYear = 2010, videoFormat = "HDR")
        assertTrue(filters.matches(item))
        assertEquals(6, filters.activeCount)
        assertFalse(filters.matches(item.copy(tracker = "kinozal")))
        assertFalse(filters.matches(item.copy(releaseYear = 0)))
        assertFalse(filters.matches(item.copy(videoFormat = "")))
        assertFalse(filters.matches(item.copy(indexedQuality = 720)))
        assertTrue(TorrentFilters().matches(item.copy(releaseYear = 0, videoFormat = "")))
    }
    @Test fun qualitySizeAndSeedsAreAppliedBeforeTheDisplayLimit() {
        val items = listOf(
            TorrentItem(title = "Movie 720p", size = "1 GB", seeds = "100"),
            TorrentItem(title = "Movie 1080p", size = "21 GB", seeds = "20"),
            TorrentItem(title = "Movie 1080p", size = "19,5 GiB ↓", seeds = "0"),
            TorrentItem(title = "Movie 1080p", size = "19,5 GiB ↓", seeds = "1 234"),
            TorrentItem(title = "Movie 1080p", size = "2 GB", seeds = "5"))
        assertEquals(listOf(items[3]), TorrentResultFilter.visibleItems(items, null, 1,
            filters = TorrentFilters(resolution = 1080, maxSizeGiB = 20, hideWithoutSeeds = true)))
        assertEquals(items.drop(3), TorrentResultFilter.visibleItems(items, null, 20,
            filters = TorrentFilters(resolution = 1080, maxSizeGiB = 20, hideWithoutSeeds = true)))
    }

    @Test fun unknownMetadataDoesNotPretendToMatchAFilter() {
        val unknown = TorrentItem(title = "Movie", seeds = "—")
        assertTrue(TorrentFilters().matches(unknown))
        assertFalse(TorrentFilters(resolution = 1080).matches(unknown))
        assertFalse(TorrentFilters(maxSizeGiB = 20).matches(unknown))
        assertFalse(TorrentFilters(hideWithoutSeeds = true).matches(unknown))
        assertTrue(TorrentFilters(resolution = 2160).matches(TorrentItem(title = "Movie 4K HDR")))
        assertFalse(TorrentFilters(resolution = 1080).matches(TorrentItem(title = "Movie id11080")))
    }

    @Test fun commonSizeFormatsAndUnitsAreRecognized() {
        assertEquals(1.5, TorrentFilters.sizeGiB("1,5 ГБ" )!!, .0001)
        assertEquals(1.0, TorrentFilters.sizeGiB("1024 MiB")!!, .0001)
        assertEquals(512.0, TorrentFilters.sizeGiB("0.5 TB")!!, .0001)
        assertEquals(28.24, TorrentFilters.sizeGiB("28.24\u00a0GB ↓")!!, .0001)
        assertNull(TorrentFilters.sizeGiB("unknown"))
    }
}
