package ru.movieq.tv.data.network

import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody
import kotlin.coroutines.resumeWithException

/** Reading happens on OkHttp's worker; cancellation also interrupts body streaming. */
internal suspend fun <T> Call.readCancellable(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching { response.use(read) })
        }
    })
}

/** Enforce the limit even for chunked bodies or a wrong Content-Length. The caller owns the response. */
internal inline fun ResponseBody.readLimitedBytes(limit: Int, tooLarge: () -> Exception): ByteArray {
    if (contentLength() > limit) throw tooLarge()
    val input = source()
    if (input.request(limit.toLong() + 1)) throw tooLarge()
    return input.readByteArray()
}
