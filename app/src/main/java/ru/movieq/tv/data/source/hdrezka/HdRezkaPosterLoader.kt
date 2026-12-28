package ru.movieq.tv.data.source.hdrezka

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes
import ru.movieq.tv.data.poster.PosterCache
import ru.movieq.tv.data.poster.PosterImageCodec
import ru.movieq.tv.domain.poster.posterDigest

internal class HdRezkaPosterLoader(
    private val disk: PosterCache? = null,
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private var failures = 0
    private var retryAt = 0L

    // Reserve one HTTPS probe on the first cache miss after five minutes.
    @Synchronized private fun preferHttp(): Boolean {
        if (failures < 2) return false
        if (now() < retryAt) return true
        retryAt = now() + 300_000L
        return false
    }

    @Synchronized private fun recordFallback() {
        failures++
        retryAt = now() + 300_000L
    }

    @Synchronized private fun httpsAvailable() {
        failures = 0
    }

    private val cache = object : LruCache<HttpUrl, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: HttpUrl, value: Bitmap): Int = value.byteCount
    }
    private val downloads = Semaphore(4)
    suspend fun load(title: HdRezkaTitle, client: HdRezkaClient, allowDetailLookup: Boolean = true): Bitmap? =
        cache.get(title.url) ?: withContext(Dispatchers.IO) {
            downloads.withPermit {
                cache.get(title.url)?.let { return@withPermit it }
                val bitmap = title.posterUrls.firstNotNullOfOrNull { download(it, title.url, client) } ?: try {
                    if (!allowDetailLookup) return@withPermit null
                    client.detailPosters(title).filterNot(title.posterUrls::contains)
                        .firstNotNullOfOrNull { download(it, title.url, client) }
                } catch (_: IOException) {
                    null
                }
                bitmap?.also { cache.put(title.url, it) }
            }
        }

    private suspend fun download(url: HttpUrl, page: HttpUrl, client: HdRezkaClient): Bitmap? {
        val fallback = HdRezkaSite.cleartextPosterFallback(url)
        val key = if (disk != null && (fallback != null || HdRezkaSite.isCleartextPoster(url))) {
            posterDigest(url.encodedPath)
        } else null
        if (key != null) {
            disk?.get(key)?.bytes?.let {
                try {
                    return PosterImageCodec.decode(it)
                } catch (_: IOException) {
                    // Replace a damaged thumbnail after downloading it again.
                }
            }
        }
        val bitmap = fetchWithFallback(url, fallback, page, client) ?: return null
        if (key != null) try {
            disk?.put(key, PosterImageCodec.compactBitmap(bitmap), 7 * 86_400_000L)
        } catch (_: IOException) {
            // Encoding a thumbnail is optional.
        }
        return bitmap
    }

    private suspend fun fetchWithFallback(
        url: HttpUrl, fallback: HttpUrl?, page: HttpUrl, client: HdRezkaClient
    ): Bitmap? {
        val httpFirst = fallback != null && preferHttp()
        if (httpFirst) fetchHttp(checkNotNull(fallback), page, client)?.let { return it }
        return try {
            fetchPoster(url, page, client).also { if (fallback != null) httpsAvailable() }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            Log.d("HdRezkaPoster", "${url.host}: ${error.javaClass.simpleName}")
            if (fallback == null || httpFirst || (error !is InterruptedIOException &&
                error !is ConnectException && error !is NoRouteToHostException)) return null
            fetchHttp(fallback, page, client)?.also { recordFallback() }
        }
    }

    private suspend fun fetchHttp(url: HttpUrl, page: HttpUrl, client: HdRezkaClient): Bitmap? =
        try {
            fetchPoster(url, page, client)
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            Log.d("HdRezkaPoster", "${url.host}: ${error.javaClass.simpleName}")
            null
        }

    private suspend fun fetchPoster(url: HttpUrl, page: HttpUrl, client: HdRezkaClient): Bitmap? {
        val bytes = client.posterCall(url, page).readCancellable { response ->
            if (!response.isSuccessful) {
                Log.d("HdRezkaPoster", "${url.host}: HTTP ${response.code}")
                return@readCancellable null
            }
            response.body.readLimitedBytes(2 * 1024 * 1024) { IOException("Poster response too large") }
        } ?: return null
        return PosterImageCodec.decode(bytes, width = 300, height = 450)
    }
}
