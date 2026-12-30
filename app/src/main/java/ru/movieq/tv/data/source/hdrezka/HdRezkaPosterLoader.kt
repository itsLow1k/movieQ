package ru.movieq.tv.data.source.hdrezka

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes
import ru.movieq.tv.data.poster.PosterCache
import ru.movieq.tv.data.poster.PosterImageCodec
import ru.movieq.tv.domain.poster.posterDigest

internal class HdRezkaPosterLoader(
    private val disk: PosterCache? = null,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
    private data class RequestKey(val url: HttpUrl, val referer: HttpUrl?, val session: HdRezkaClient?)
    private class Flight(val result: Deferred<Bitmap?>, var readers: Int = 0)
    private val flights = mutableMapOf<RequestKey, Flight>()

    // Join before reserving a download slot. No individual row owns a shared HTTP call.
    private suspend fun shared(key: RequestKey, cacheKey: HttpUrl, fetch: suspend () -> Bitmap?): Bitmap? {
        currentCoroutineContext().ensureActive()
        val flight = synchronized(flights) {
            cache.get(cacheKey)?.let { return it }
            flights.getOrPut(key) {
                Flight(scope.async(start = CoroutineStart.LAZY) { fetch() })
            }.also { it.readers++ }
        }
        return try {
            // Publish before removing the flight so a late arrival cannot miss both.
            flight.result.await()?.also { if (cache.get(cacheKey) !== it) cache.put(cacheKey, it) }
        } finally {
            val last = synchronized(flights) {
                if (--flight.readers == 0) flights.remove(key) else null
            }
            last?.result?.cancel()
        }
    }

    suspend fun load(title: HdRezkaTitle, client: HdRezkaClient): Bitmap? =
        cache.get(title.url) ?: title.posterUrls.firstNotNullOfOrNull {
            image(title.url, it, title.url, client)
        }

    suspend fun loadForCard(
        title: HdRezkaTitle, client: HdRezkaClient, extraPosters: suspend () -> List<HttpUrl>
    ): Bitmap? {
        load(title, client)?.let { return it }
        // Wait for the existing details request outside the download semaphore.
        val urls = extraPosters()
        return if (urls.isEmpty()) null else load(title.copy(posterUrls = urls), client)
    }

    suspend fun portrait(actor: HdRezkaActor, page: HttpUrl, client: HdRezkaClient): Bitmap? {
        val key = actor.photo ?: actor.profile ?: return null
        cache.get(key)?.let { return it }
        if (actor.photo != null) return image(key, actor.photo, page, client)
        return shared(RequestKey(key, null, client), key) {
            val photo = try {
                downloads.withPermit { client.actorPhoto(key) }
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                null
            } ?: return@shared null
            image(key, photo, key, client)
        }
    }

    private suspend fun image(cacheKey: HttpUrl, url: HttpUrl, page: HttpUrl, client: HdRezkaClient): Bitmap? {
        val referer = client.posterReferer(url, page)
        val key = RequestKey(url, referer, if (url.host == page.host) client else null)
        return shared(key, cacheKey) {
            downloads.withPermit { download(url, page, client) }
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
