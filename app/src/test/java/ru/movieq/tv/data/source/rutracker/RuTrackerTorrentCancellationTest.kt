package ru.movieq.tv.data.source.rutracker

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem

class RuTrackerTorrentCancellationTest {
    @Test fun stalledDownloadIsCancelledAndMagnetCanBeFetchedAfterwards() = runBlocking {
        val cancelled = CountDownLatch(1)
        val started = CountDownLatch(1)
        val hash = "A".repeat(40)
        val http = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            })
            .addInterceptor { chain ->
                if (chain.request().url.encodedPath.endsWith("dl.php")) {
                    started.countDown()
                    assertTrue("The HTTP request was not cancelled", cancelled.await(3, TimeUnit.SECONDS))
                    throw IOException("cancelled")
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("<a href='magnet:?xt=urn:btih:$hash'>Magnet</a>".toResponseBody()).build()
            }.build()
        val client = RuTrackerTorrentClient(RuTrackerParser(), object : RuTrackerTorrentClient.SessionProvider {
            override fun getCookies() = ""
            override fun getUserAgent() = "test"
        }, http)
        val item = TorrentItem(title = "test", url = "https://rutracker.org/forum/viewtopic.php?t=123")
        try {
            assertNull(withTimeoutOrNull(1000) { client.prepareTorrent(item) })
            assertEquals(0L, started.count)
            assertTrue(cancelled.await(1, TimeUnit.SECONDS))
            assertEquals("magnet:?xt=urn:btih:$hash", client.getMagnet(item))
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }
}
