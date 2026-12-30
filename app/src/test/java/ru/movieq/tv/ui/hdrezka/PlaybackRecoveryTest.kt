package ru.movieq.tv.ui.hdrezka

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.source.hdrezka.HdRezkaHttpException

class PlaybackRecoveryTest {
    @Test fun respectsSecondsDatesAndLargeDelays() {
        assertEquals(1_000L, streamRetryDelay(null))
        assertEquals(2_000L, streamRetryDelay("2"))
        assertEquals(2_000L, streamRetryDelay("Thu, 01 Jan 1970 00:00:02 GMT", 0))
        assertNull(streamRetryDelay("6"))
        assertNull(streamRetryDelay("999999999999999999999"))
    }

    @Test fun retries503OnlyOnce() = runBlocking {
        for (code in listOf(401, 403, 503)) {
            var calls = 0
            val events = mutableListOf<String>()
            val error = runCatching {
                streamLookup("lookup", { _, event -> events.add(event) }) {
                    calls++
                    throw HdRezkaHttpException(code, "unavailable", "0")
                }
            }.exceptionOrNull()
            assertTrue(error is HdRezkaHttpException)
            assertEquals(if (code == 503) 2 else 1, calls)
            assertEquals("failed", events.last())
        }
    }

    @Test fun recoveredAndCancelledLookupsHaveOneOutcome() = runBlocking {
        val events = mutableListOf<String>()
        val record: (String, String) -> Unit = { _, e -> events.add(e) }
        var calls = 0
        assertEquals("ok", streamLookup("voiceurl", record) {
            if (++calls == 1) throw HdRezkaHttpException(503, "busy", "0")
            "ok"
        })
        assertEquals(listOf("start", "retry", "attempt", "recovered"), events)
        events.clear()
        withTimeoutOrNull(100) {
            streamLookup<Unit>("episodeurl", record) { throw HdRezkaHttpException(503, "busy", "2") }
        }
        assertEquals(listOf("start", "failed"), events)
        events.clear()
        runCatching { streamLookup<Unit>("episodeurl", record) { throw kotlinx.coroutines.CancellationException() } }
        assertEquals(listOf("start", "cancel"), events)
    }

    @Test fun multipleRetriesAndRollbackStillHaveASingleOutcome() {
        val events = mutableListOf<String>()
        val operation = PlaybackOperation("episode") { _, e -> events.add(e) }
        operation.retry()
        operation.retry()
        operation.exhaust()
        operation.ready()
        operation.ready()
        operation.cancel()
        assertEquals(listOf("start", "retry", "attempt", "attempt", "exhausted", "rollback"), events)
    }
}
