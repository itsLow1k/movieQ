package ru.movieq.tv.data.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import ru.movieq.tv.data.settings.RuTrackerInteraction

internal class ApiHttpException(val statusCode: Int, message: String) : IOException(message)

/** Isolated JSON requests: no WebView cookies and no redirects carrying API credentials. */
internal class JsonApiTransport(
    private val baseUrl: String,
    private val name: String,
    private val apiKey: String = "",
    httpClient: OkHttpClient? = null
) {
    private val http = ExternalNetwork.calls(httpClient) {
        followRedirects(false).followSslRedirects(false)
        connectTimeout(10, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
    }

    suspend fun get(path: String, params: Map<String, String> = emptyMap()): Any {
        val base = RuTrackerInteraction.normalizeApiUrl(baseUrl)
            ?: throw IOException("$name: задайте адрес сервера в настройках")
        val url = "$base/${path.trimStart('/')}".toHttpUrlOrNull()!!.newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            // These public JacRed servers reject OkHttp's default User-Agent.
            if (url.host == "jac.red" || url.host == "jacred.su") {
                header("User-Agent", "Mozilla/5.0 (Linux; Android TV) movieQ")
            }
            if (apiKey.isNotEmpty()) {
                require(RuTrackerInteraction.isValidApiKey(apiKey)) { "$name: недопустимые символы в API-ключе" }
                header("X-Api-Key", apiKey)
            }
        }.build()
        return http.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw ApiHttpException(response.code, "$name: HTTP ${response.code}" +
                if (name == "JacRed" && response.code in listOf(401, 403)) " · проверьте API-ключ и доступ к серверу" else "")
            val bytes = response.body.readLimitedBytes(MAX_BYTES) { IOException("$name: слишком большой ответ") }
            try {
                val tokener = JSONTokener(bytes.toString(Charsets.UTF_8))
                val result = tokener.nextValue()
                if ((result !is JSONArray && result !is JSONObject) || tokener.nextClean() != '\u0000')
                    throw IOException("$name: неожиданный формат JSON-ответа")
                result
            } catch (error: org.json.JSONException) { throw IOException("$name: некорректный JSON", error) }
        }
    }

    companion object { private const val MAX_BYTES = 8 * 1024 * 1024 }
}
