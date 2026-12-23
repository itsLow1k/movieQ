package ru.movieq.tv.domain.search

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

class TorrentFilterOptionsTest {
    @Test fun htmlDoesNotExposeIndexSpecificFilters() {
        val options = TorrentFilterOptions.from(listOf(TorrentItem(title = "Film 1080p", tracker = "rutracker", releaseYear = 2010, videoFormat = "hdr")))
        assertTrue(options.fields.isEmpty())
    }

    @Test fun eachIndexFilterNeedsItsOwnReturnedMetadata() {
        val row = TorrentItem(source = TorrentSource.JACRED, tracker = "rutracker")
        assertEquals(listOf(TorrentFilterField.TRACKER), TorrentFilterOptions.from(listOf(row)).fields)
        assertEquals(listOf(TorrentFilterField.YEAR), TorrentFilterOptions.from(listOf(row.copy(tracker = "", releaseYear = 2010))).fields)
        assertTrue(TorrentFilterOptions.from(listOf(row.copy(tracker = ""))).fields.isEmpty())
        val options = TorrentFilterOptions.from(listOf(row.copy(releaseYear = 2010, videoFormat = "hdr"),
            row.copy(tracker = "RuTracker", releaseYear = 2020, videoFormat = "HDR")))
        assertEquals(TorrentFilterField.entries, options.fields)
        assertEquals(listOf("rutracker"), options.trackers)
        assertEquals(listOf(2020, 2010), options.years)
        assertEquals(listOf("hdr"), options.formats)
    }
}
