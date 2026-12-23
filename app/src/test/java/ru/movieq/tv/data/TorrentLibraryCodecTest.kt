package ru.movieq.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

class TorrentLibraryCodecTest {
    @Test
    fun unrecognizedSourceFallsBackToRuTracker() {
        val url = "https://rutracker.net/forum/viewtopic.php?t=7"
        val saved = """[{"title":"Film","url":"$url","source":"UNKNOWN"}]"""
        val item = TorrentLibraryCodec.decode(saved, 1).single()
        assertEquals(TorrentItem(title = "Film", url = url), item)
        assertEquals("topic-7", TorrentHistoryStore.itemKey(item))
    }

    @Test
    fun readsLegacyRowsWithoutSourceMetadata() {
        val saved = """
            [
              {"title":"No link"},
              {"title":"Film","url":"https://rutracker.org/forum/viewtopic.php?t=7","size":"2 GB"},
              {"title":"Another film","downloadUrl":"https://rutracker.org/forum/dl.php?t=8"}
            ]
        """.trimIndent()

        val entry = TorrentLibraryCodec.decode(saved, maxItems = 1).single()

        assertEquals("Film", entry.title)
        assertEquals(TorrentSource.RU_TRACKER, entry.source)
        assertEquals("2 GB", entry.size)
        assertTrue(entry.magnetUrl.isEmpty())
    }

    @Test
    fun retainsMagnetAndSourceMetadataAcrossRoundTrip() {
        val entry = TorrentItem(
            title = "Film",
            source = TorrentSource.JACRED,
            magnetUrl = "magnet:?xt=urn:btih:0123456789012345678901234567890123456789",
            tracker = "Example",
            releaseYear = 2024,
            videoFormat = "WEB-DL",
            indexedQuality = 1080
        )

        assertEquals(listOf(entry), TorrentLibraryCodec.decode(TorrentLibraryCodec.encode(listOf(entry)), 20))
    }
}
