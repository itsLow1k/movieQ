package ru.movieq.tv.data.torrserver

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.movieq.tv.data.SavedTorrent
import ru.movieq.tv.data.settings.TorrServerAddMode
import ru.movieq.tv.data.settings.TorrServerSettings
import ru.movieq.tv.data.source.rutor.RutorTorrentFileSource
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.torrserver.TorrServerUseCase
import ru.movieq.tv.domain.torrserver.TorrentFileSource

class TorrentOpenPreparationTest {
    private val offlineSource = object : TorrentFileSource {
        override fun canResolveTorrent(item: TorrentItem?): Boolean = false
        override suspend fun prepareTorrent(item: TorrentItem): TorrentPayload = error("Unexpected torrent request")
        override suspend fun getMagnet(item: TorrentItem): String = error("Unexpected magnet request")
    }

    @Test
    fun localFileCanBeOpenedAsMagnetWithoutRewritingIt() = runBlocking {
        val saved = SavedTorrent.Torrent(TorrentPayload("7", "d4:infod4:name4:testee".toByteArray()))
        val item = TorrentItem(title = "Cached file")
        val settings = TorrServerSettings(addMode = TorrServerAddMode.MAGNET_ONLY)
        val preparation = TorrentOpenPreparation(TorrServerUseCase(offlineSource))

        val (opened, retained) = preparation.prepare(item, settings, saved)

        assertTrue((opened as SavedTorrent.Magnet).value.startsWith("magnet:?xt=urn:btih:"))
        assertSame(saved, retained)
    }

    @Test
    fun jacRedRequiresCompatibleMode() = runBlocking {
        val magnet = "magnet:?xt=urn:btih:0123456789012345678901234567890123456789"
        val item = TorrentItem(title = "JacRed result", source = TorrentSource.JACRED, magnetUrl = magnet)
        val settings = TorrServerSettings(addMode = TorrServerAddMode.TORRENT_ONLY)
        val preparation = TorrentOpenPreparation(TorrServerUseCase(offlineSource))

        val failure = runCatching { preparation.prepare(item, settings, saved = null) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        val (opened, retained) = preparation.prepare(item, TorrServerSettings(), saved = null)

        assertEquals(magnet, (opened as SavedTorrent.Magnet).value)
        assertSame(opened, retained)
    }

    @Test
    fun rutorFileModesValidateThePublicFileAndUseTheSavedMagnetAsFallback() = runBlocking {
        val magnet = "magnet:?xt=urn:btih:0123456789012345678901234567890123456789"
        val item = TorrentItem(title = "Rutor result", source = TorrentSource.RUTOR, releaseId = "42",
            url = "https://rutor.info/torrent/42/fixture", downloadUrl = "https://d.rutor.info/download/42",
            magnetUrl = magnet)
        var requests = 0
        var status = 200
        var body = "d4:infod4:name4:testee"
        val http = OkHttpClient.Builder().addInterceptor {
            requests++
            assertEquals("d.rutor.info", it.request().url.host)
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(status)
                .message("fixture").body(body.toResponseBody()).build()
        }.build()
        val preparation = TorrentOpenPreparation(TorrServerUseCase(offlineSource, RutorTorrentFileSource(http)))
        val auto = TorrServerSettings()
        val fileOnly = auto.copy(addMode = TorrServerAddMode.TORRENT_ONLY)
        val magnetOnly = auto.copy(addMode = TorrServerAddMode.MAGNET_ONLY)
        val file = preparation.prepare(item, auto, null).payloadToOpen
        assertTrue(file is SavedTorrent.Torrent)
        assertEquals(1, requests)
        assertSame(file, preparation.prepare(item, fileOnly, file).payloadToOpen)
        assertEquals(magnet, (preparation.prepare(item, magnetOnly, null).payloadToOpen as SavedTorrent.Magnet).value)
        val magnetFromCachedRelease = preparation.prepare(item, magnetOnly, file)
        assertEquals(magnet, (magnetFromCachedRelease.payloadToOpen as SavedTorrent.Magnet).value)
        assertSame(file, magnetFromCachedRelease.payloadToKeep)
        assertEquals(1, requests)

        status = 503
        val fallback = withTimeout(auto.addTimeoutMs) { preparation.prepare(item, auto, null).payloadToOpen }
        assertEquals(magnet, (fallback as SavedTorrent.Magnet).value)
        assertTrue(runCatching { preparation.prepare(item, fileOnly, null) }.isFailure)
        status = 200
        body = "<html>error</html>"
        assertTrue(runCatching { preparation.prepare(item, fileOnly, null) }.isFailure)
        body = "d4:infod4:name4:testee"
        assertTrue(preparation.prepare(item, fileOnly, null).payloadToOpen is SavedTorrent.Torrent)
    }

    @Test
    fun rutorFileTimeoutReservesTimeForMagnetAndCancelsTheCall() = runBlocking {
        val magnet = "magnet:?xt=urn:btih:0123456789012345678901234567890123456789"
        val item = TorrentItem(source = TorrentSource.RUTOR, releaseId = "42",
            url = "https://rutor.info/torrent/42/fixture", downloadUrl = "https://d.rutor.info/download/42",
            magnetUrl = magnet)
        repeat(2) { attempt ->
            val cancelled = CountDownLatch(1)
            val started = CountDownLatch(1)
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            }).addInterceptor {
                started.countDown()
                check(cancelled.await(5, TimeUnit.SECONDS))
                throw IOException("cancelled")
            }.build()
            val preparation = TorrentOpenPreparation(TorrServerUseCase(offlineSource, RutorTorrentFileSource(http)))
            if (attempt == 0) {
                val settings = TorrServerSettings(addTimeoutMs = 3_000)
                val result = withTimeout(settings.addTimeoutMs) { preparation.prepare(item, settings, null) }
                assertEquals(magnet, (result.payloadToOpen as SavedTorrent.Magnet).value)
            } else {
                val settings = TorrServerSettings(addMode = TorrServerAddMode.TORRENT_ONLY)
                assertNull(withTimeoutOrNull(750) { preparation.prepare(item, settings, null) })
            }
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(cancelled.await(1, TimeUnit.SECONDS))
        }
    }
}
