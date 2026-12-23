package ru.movieq.tv.data.source.hdrezka

import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes
import ru.movieq.tv.data.poster.PosterImageCodec

internal class HdRezkaPosterLoader {
    private val cache = object : LruCache<HttpUrl, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: HttpUrl, value: Bitmap): Int = value.byteCount
    }
    private val downloads = Semaphore(4)
    suspend fun load(title: HdRezkaTitle, client: HdRezkaClient): Bitmap? =
        cache.get(title.url) ?: withContext(Dispatchers.IO) {
            downloads.withPermit {
                cache.get(title.url)?.let { return@withPermit it }
                val bitmap = title.posterUrls.firstNotNullOfOrNull { download(it, title.url, client) } ?: try {
                    client.detailPosters(title).filterNot(title.posterUrls::contains)
                        .firstNotNullOfOrNull { download(it, title.url, client) }
                } catch (_: IOException) {
                    null
                }
                bitmap?.also { cache.put(title.url, it) }
            }
        }

    private suspend fun download(url: HttpUrl, page: HttpUrl, client: HdRezkaClient): Bitmap? {
        return try {
            val bytes = client.posterCall(url, page).readCancellable { response ->
                if (!response.isSuccessful) {
                    Log.d("HdRezkaPoster", "${url.host}: HTTP ${response.code}")
                    return@readCancellable null
                }
                response.body.readLimitedBytes(2 * 1024 * 1024) { IOException("Poster response too large") }
            } ?: return null
            PosterImageCodec.decode(bytes, width = 300, height = 450)
        } catch (error: IOException) {
            Log.d("HdRezkaPoster", "${url.host}: ${error.javaClass.simpleName}")
            null
        }
    }
}
