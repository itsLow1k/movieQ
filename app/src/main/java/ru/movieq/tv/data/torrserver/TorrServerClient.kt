package ru.movieq.tv.data.torrserver

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import ru.movieq.tv.config.TorrServerApiConstants
import ru.movieq.tv.config.TorrServerDefaults
import java.util.concurrent.TimeUnit
import ru.movieq.tv.data.network.readCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Client used to check TorrServer availability.
 * Actual torrent opening is delegated to the external TorrServe app via Intent
 * (see [ru.movieq.tv.ui.torrserver.TorrServerController]), TorrServer's own
 * HTTP add-torrent API is intentionally not used by this app.
 */
class TorrServerClient(
    private val baseUrlProvider: BaseUrlProvider,
    private val timeoutProvider: TimeoutProvider,
    private val httpClientFactory: (Long, Long) -> OkHttpClient = ::defaultHttpClient
) {
    private var cachedClient: OkHttpClient? = null
    private var cachedTimeouts: Pair<Long, Long>? = null
    interface BaseUrlProvider {
        fun getTorrServerUrl(): String?
    }

    interface TimeoutProvider {
        fun getConnectTimeoutMs(): Long
        fun getReadTimeoutMs(): Long
    }

    @Throws(Exception::class)
    suspend fun testConnection(baseUrl: String?): String = withContext(Dispatchers.IO) {
        val url = TorrServerDefaults.normalizeUrl(baseUrl?.takeIf { it.isNotBlank() } ?: baseUrlProvider.getTorrServerUrl())
        val http = client()
        val echo = Request.Builder().url("$url/echo").get().build()
        val version = http.newCall(echo).readCancellable { response ->
            when {
                response.isSuccessful -> response.peekBody(64).string().trim().takeIf(SERVER_VERSION::matches)
                response.code == 404 || response.code == 405 -> null
                else -> throw ru.movieq.tv.data.network.ApiHttpException(response.code, "HTTP ${response.code}")
            }
        }
        if (version != null) return@withContext version
        val silo = Request.Builder().url("$url/api/system/version").get().build()
        val siloVersion = http.newCall(silo).readCancellable { response ->
            if (response.isSuccessful) {
                val body = response.peekBody(1024).string()
                runCatching { JSONObject(body).optString("version") }.getOrNull()?.takeIf(SILO_VERSION::matches)
            } else null
        }
        if (siloVersion != null) return@withContext siloVersion

        val request = Request.Builder()
            .url(url + TorrServerApiConstants.TORRENTS_ENDPOINT)
            .post(LIST_REQUEST.toRequestBody(TorrServerApiConstants.JSON_MEDIA_TYPE.toMediaType()))
            .build()
        http.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw ru.movieq.tv.data.network.ApiHttpException(response.code, "HTTP ${response.code}")
            // Availability needs no full torrent list or potentially large error page.
            val preview = response.peekBody(64).string().trimStart()
            check(!preview.startsWith("<")) { "Вместо TorrServer получена HTML-страница" }
            check(preview.startsWith("[")) { "Неожиданный ответ TorrServer" }
            " (ответ получен)"
        }
    }

    @Synchronized
    private fun client(): OkHttpClient {
        val timeouts = timeoutProvider.getConnectTimeoutMs() to timeoutProvider.getReadTimeoutMs()
        if (cachedTimeouts != timeouts || cachedClient == null) {
            cachedClient = cachedClient?.newBuilder()
                ?.connectTimeout(timeouts.first, TimeUnit.MILLISECONDS)
                ?.readTimeout(timeouts.second, TimeUnit.MILLISECONDS)
                ?.build() ?: httpClientFactory(timeouts.first, timeouts.second)
            cachedTimeouts = timeouts
        }
        return requireNotNull(cachedClient)
    }

    private companion object {
        private val SERVER_VERSION = Regex("""(?:TorrServer[ -]+)?MatriX\.\d[\w.-]*""", RegexOption.IGNORE_CASE)
        private val SILO_VERSION = Regex("""Silo\.\d[\w.-]*""", RegexOption.IGNORE_CASE)
        private const val LIST_REQUEST = """{"action":"list"}"""

        fun defaultHttpClient(connectTimeoutMs: Long, readTimeoutMs: Long): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
    }
}
