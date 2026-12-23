package ru.movieq.tv.data.source.hdrezka

import android.graphics.Bitmap
import android.util.LruCache
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes
import ru.movieq.tv.data.poster.PosterImageCodec

internal class HdRezkaPosterLoader {
    private val cache = object : LruCache<HttpUrl, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: HttpUrl, value: Bitmap): Int = value.byteCount
    }
    private val downloads = Semaphore(4)
    private val http = ExternalNetwork.calls {
        followSslRedirects(false)
        connectTimeout(4, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
    }

    suspend fun load(title: HdRezkaTitle, client: HdRezkaClient): Bitmap? =
        cache.get(title.url) ?: withContext(Dispatchers.IO) {
            downloads.withPermit {
                cache.get(title.url)?.let { return@withPermit it }
                val bitmap = title.posterUrl?.let { download(it, title.url) } ?: try {
                    client.detailPoster(title)?.takeUnless { it == title.posterUrl }?.let { download(it, title.url) }
                } catch (_: IOException) {
                    null
                }
                bitmap?.also { cache.put(title.url, it) }
            }
        }

    private suspend fun download(url: HttpUrl, page: HttpUrl): Bitmap? {
        val referer = page.newBuilder().encodedPath("/").query(null).fragment(null).build()
        val request = Request.Builder().url(url).header("Accept", "image/*").header("Referer", referer.toString()).build()
        return try {
            val bytes = http.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) throw IOException("Poster HTTP " + response.code)
                response.body.readLimitedBytes(2 * 1024 * 1024) { IOException("Poster response too large") }
            }
            PosterImageCodec.decode(bytes, width = 300, height = 450)
        } catch (_: IOException) {
            null
        }
    }
}
