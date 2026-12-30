package ru.movieq.tv

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import ru.movieq.tv.data.source.hdrezka.HdRezkaActor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.poster.PosterCache
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle

class HdRezkaPosterLoaderTest {
    private val origin = "https://poster-fixture.invalid/".toHttpUrl()
    private val image = ByteArrayOutputStream().use {
        Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        it.toByteArray()
    }
    private var httpsWorks = false
    private var httpWorks = true
    private val schemes = mutableListOf<String>()
    private val client = HdRezkaClient(origin, OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        schemes.add(request.url.scheme)
        if (request.url.isHttps && !httpsWorks) throw SocketTimeoutException()
        if (!request.url.isHttps) {
            assertNull(request.url.query)
            assertNull(request.header("Cookie"))
            assertNull(request.header("Referer"))
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (request.url.isHttps || httpWorks) 200 else 503)
            .message("Fixture").body(image.toResponseBody()).build()
    }.build())

    private fun title(id: Int, suffix: String = "") = HdRezkaTitle(
        origin.resolve("/films/$id")!!, "Film", "", "",
        listOf("https://images.rzk.ist/uploads/$id.png$suffix".toHttpUrl())
    )

    @Test fun concurrentCardsAndPortraitShareOneDownloadWhenFirstReaderLeaves() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val source = HdRezkaClient(origin, OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(image.toResponseBody()).build()
        }.build())
        val loader = HdRezkaPosterLoader()
        val first = title(1)
        val second = title(2).copy(posterUrls = first.posterUrls)
        val actor = HdRezkaActor("Test", photo = first.posterUrls.single())
        val original = async(start = CoroutineStart.UNDISPATCHED) { loader.load(first, source) }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val cards = List(8) { async(start = CoroutineStart.UNDISPATCHED) { loader.load(second, source) } }
            val portrait = async(start = CoroutineStart.UNDISPATCHED) { loader.portrait(actor, first.url, source) }
            original.cancelAndJoin()
            release.countDown()
            val bitmap = portrait.await()
            assertNotNull(bitmap)
            cards.forEach { assertSame(bitmap, it.await()) }
            assertSame(bitmap, loader.load(second, source))
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun lastReaderCancelsHttpAndNextRequestCanRetry() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val calls = AtomicInteger()
        val source = HdRezkaClient(origin, OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) {
                started.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                if (chain.call().isCanceled()) cancelled.countDown()
                throw java.io.IOException("cancelled")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(image.toResponseBody()).build()
        }.build())
        val loader = HdRezkaPosterLoader()
        val row = async(start = CoroutineStart.UNDISPATCHED) { loader.load(title(1), source) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        row.cancelAndJoin()
        assertTrue(cancelled.await(5, TimeUnit.SECONDS))
        assertNotNull(loader.load(title(1), source))
        assertEquals(2, calls.get())
    }

    @Test fun failedSharedImageKeepsEachCardsOwnFallback() = runBlocking {
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val release = CountDownLatch(1)
        val source = HdRezkaClient(origin, OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            calls.add(path)
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (path == "/uploads/1.png") 404 else 200).message("Fixture").body(image.toResponseBody()).build()
        }.build())
        val loader = HdRezkaPosterLoader()
        val rows = listOf(2, 3).map { id ->
            val card = title(id).copy(posterUrls = title(1).posterUrls + title(id).posterUrls)
            async(start = CoroutineStart.UNDISPATCHED) { loader.load(card, source) }
        }
        release.countDown()
        rows.forEach { assertNotNull(it.await()) }
        assertEquals(listOf("/uploads/1.png", "/uploads/2.png", "/uploads/3.png"), calls.sorted())
    }

    @Test fun differentReferersAndSignedUrlsStaySeparate() = runBlocking {
        val calls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
        val release = CountDownLatch(1)
        val source = HdRezkaClient(origin, OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls.add(request.url.toString() to request.header("Referer"))
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(image.toResponseBody()).build()
        }.build())
        val loader = HdRezkaPosterLoader()
        val local = origin.resolve("/poster.jpg")!!
        val cards = listOf(
            title(1).copy(posterUrls = listOf(local)),
            title(2).copy(posterUrls = listOf(local)),
            title(3, "?v=1"),
            title(4).copy(posterUrls = title(3, "?v=2").posterUrls)
        )
        val rows = cards.map { async(start = CoroutineStart.UNDISPATCHED) { loader.load(it, source) } }
        release.countDown()
        rows.forEach { assertNotNull(it.await()) }
        assertEquals(4, calls.size)
        assertEquals(cards.map { it.posterUrls.single().toString() to
            (if (it.posterUrls.single() == local) it.url else origin).toString() }.toSet(), calls.toSet())
    }

    @Test fun cooldownAndRecovery() = runBlocking {
        var clock = 0L
        val loader = HdRezkaPosterLoader(now = { clock })
        for (i in 1..20) assertNotNull(loader.load(title(i), client))
        assertEquals(2, schemes.count { it == "https" })
        assertEquals(20, schemes.count { it == "http" })
        assertNull(loader.load(title(21, "?token=test"), client))
        assertEquals("https", schemes.last())
        schemes.clear()
        clock += 300_000
        httpsWorks = true
        for (i in 22..24) assertNotNull(loader.load(title(i), client))
        assertEquals(listOf("https", "https", "https"), schemes)
    }

    @Test fun failedHttpRetriesHttpsImmediately() = runBlocking {
        val loader = HdRezkaPosterLoader()
        for (i in 1..2) assertNotNull(loader.load(title(i), client))
        schemes.clear()
        httpWorks = false
        httpsWorks = true
        for (i in 3..4) assertNotNull(loader.load(title(i), client))
        assertEquals(listOf("http", "https", "https"), schemes)
    }

    @Test fun thumbnailSurvivesNewLoaderAndCache() = runBlocking {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "poster-test-" + System.nanoTime())
        try {
            fun loader() = HdRezkaPosterLoader(PosterCache(dir))
            assertNotNull(loader().load(title(1), client))
            schemes.clear()
            assertEquals(32, loader().load(title(1), client)?.width)
            assertTrue(schemes.isEmpty())
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }
}
