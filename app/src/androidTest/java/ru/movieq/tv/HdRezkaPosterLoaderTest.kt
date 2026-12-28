package ru.movieq.tv

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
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

    @Test fun cooldownAndRecovery() = runBlocking {
        var clock = 0L
        val loader = HdRezkaPosterLoader(now = { clock })
        for (i in 1..20) assertNotNull(loader.load(title(i), client, false))
        assertEquals(2, schemes.count { it == "https" })
        assertEquals(20, schemes.count { it == "http" })
        assertNull(loader.load(title(21, "?token=test"), client, false))
        assertEquals("https", schemes.last())
        schemes.clear()
        clock += 300_000
        httpsWorks = true
        for (i in 22..24) assertNotNull(loader.load(title(i), client, false))
        assertEquals(listOf("https", "https", "https"), schemes)
    }

    @Test fun failedHttpRetriesHttpsImmediately() = runBlocking {
        val loader = HdRezkaPosterLoader()
        for (i in 1..2) assertNotNull(loader.load(title(i), client, false))
        schemes.clear()
        httpWorks = false
        httpsWorks = true
        for (i in 3..4) assertNotNull(loader.load(title(i), client, false))
        assertEquals(listOf("http", "https", "https"), schemes)
    }

    @Test fun thumbnailSurvivesNewLoaderAndCache() = runBlocking {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "poster-test-" + System.nanoTime())
        try {
            fun loader() = HdRezkaPosterLoader(PosterCache(dir))
            assertNotNull(loader().load(title(1), client, false))
            schemes.clear()
            assertEquals(32, loader().load(title(1), client, false)?.width)
            assertTrue(schemes.isEmpty())
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }
}
