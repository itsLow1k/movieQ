package ru.movieq.tv.ui.main

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.movieq.tv.data.source.hdrezka.SavedViewing
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

class ContinueWatchingFeedTest {
    private val saved = TorrentItem(title = "saved", url = "https://example.test/1", source = TorrentSource.JACRED)
    private val missing = saved.copy(title = "missing", url = "https://example.test/2")
    private val online = saved.copy(title = "online", source = TorrentSource.HD_REZKA)
    private val magnet = saved.copy(title = "magnet", magnetUrl = "magnet:?xt=urn:btih:" + "A".repeat(40))
    private val tracker = TorrentItem(title = "tracker", url = "https://example.test/viewtopic.php?t=1")

    @Test fun preservesOrderAndChecksOnlyLocalCandidatesOnce() = runBlocking {
        var calls = 0
        val feed = continueWatchingFeed(listOf(missing, online, saved, magnet, saved, tracker), false,
            { SavedViewing(it, 45, 100) }) {
            calls++
            assertEquals(listOf(missing, saved), it)
            setOf(saved)
        }
        assertEquals(1, calls)
        assertEquals(listOf(online, saved, magnet, tracker), feed.map { it.item })
        assertEquals(45L, feed.first().position)
    }

    @Test fun fileOnlyRejectsMagnetAndIoFailureKeepsRemoteEntries() = runBlocking {
        val feed = continueWatchingFeed(listOf(magnet, tracker, online), true, { null }) {
            assertEquals(listOf(magnet), it)
            throw IOException("offline")
        }
        assertEquals(listOf(tracker), feed.map { it.item })
    }

    @Test fun directEntriesNeedNoLibraryRead() = runBlocking {
        val feed = continueWatchingFeed(listOf(tracker, magnet), false, { null }) { error("unexpected read") }
        assertEquals(listOf(tracker, magnet), feed.map { it.item })
    }
}
