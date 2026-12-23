package ru.movieq.tv.domain.torrserver

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.domain.model.TorrentSource

class TorrServerUseCaseTest {
    private val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40) + "&tr=https%3A%2F%2Ftracker.example%2Fannounce"
    private var htmlCalls = 0
    private val html = object : TorrentFileSource {
        override fun canResolveTorrent(item: TorrentItem?) = item?.url?.isNotEmpty() == true
        override suspend fun prepareTorrent(item: TorrentItem): TorrentPayload {
            htmlCalls++
            return TorrentPayload("42", byteArrayOf(1, 2))
        }
        override suspend fun getMagnet(item: TorrentItem): String { htmlCalls++; return magnet }
    }

    @Test fun savedMagnetPreservesTrackerHintsWithoutCallingAnyProvider() = runBlocking {
        val result = TorrServerUseCase(html).prepareMagnet(TorrentItem(magnetUrl = magnet))
        assertTrue(result.contains("A".repeat(40)))
        assertTrue(result.endsWith("&tr=https%3A%2F%2Ftracker.example%2Fannounce"))
        assertEquals(0, htmlCalls)
    }

    @Test fun jacRedWithoutMagnetCannotFallBackToHtml() = runBlocking {
        val item = TorrentItem(url = "https://fixture.example/42", source = TorrentSource.JACRED)
        val useCase = TorrServerUseCase(html)
        assertFalse(useCase.supportsTorrentFile(item))
        try { useCase.prepareMagnet(item); fail("Missing JacRed magnet must be reported") }
        catch (_: IllegalStateException) { }
        assertEquals(0, htmlCalls)
    }

    @Test fun htmlCanPrepareTorrentBytesThroughTheProviderContract() = runBlocking {
        val useCase = TorrServerUseCase(html)
        val item = TorrentItem(url = "topic:42")
        assertTrue(useCase.canOpen(item))
        assertTrue(useCase.supportsTorrentFile(item))
        assertArrayEquals(byteArrayOf(1, 2), useCase.prepareTorrentPayload(item).bytes)
        assertEquals(1, htmlCalls)
    }
}
