package ru.movieq.tv.data.network

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.movieq.tv.core.logging.AppErrorLogger

/** The VPS is optional. Never propagate its failures or put response bodies in logs. */
internal object MovieQVps {
    val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build()
    }

    fun request(path: String) = Request.Builder()
        .url("https://201.58.134.83:8443/v1/$path").header("User-Agent", "movieQ")

    fun <T> quietly(operation: String, work: () -> T): T? = try {
        work()
    } catch (error: Exception) {
        log(operation, error.javaClass.simpleName)
        null
    }

    fun log(operation: String, reason: String) {
        runCatching { AppErrorLogger.log("MovieQVps", "$operation: $reason") }
    }
}
