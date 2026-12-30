package ru.movieq.tv.data.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

// Keep failed addresses as a last resort if all other candidates fail.
internal class ServerHealth(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val deadlines = ConcurrentHashMap<String, Long>()

    fun record(address: String, available: Boolean) {
        if (available) deadlines.remove(address) else deadlines[address] = now() + 60_000
    }

    fun <T> ordered(addresses: List<T>, key: (T) -> String): List<T> {
        val time = now()
        val (ready, deferred) = addresses.partition { (deadlines[key(it)] ?: Long.MIN_VALUE) <= time }
        return ready + deferred
    }

    companion object {
        val jacRed = ServerHealth()
        val rutor = ServerHealth()
        val rezka = ServerHealth()
        val tracker = ServerHealth()
    }
}

internal fun IOException.canTryAnotherServer() = when (this) {
    is ApiHttpException -> statusCode in listOf(403, 408, 429) || statusCode in 500..599
    is SocketException, is InterruptedIOException, is UnknownHostException, is EOFException, is SSLException -> true
    else -> false
}

internal suspend fun <A, T : Any> requestWithFallback(
    candidates: List<A>, health: ServerHealth, key: (A) -> String,
    budgetMs: Long, attemptMs: Long, request: suspend (A) -> T
): Pair<A, T> {
    var first: IOException? = null
    val timeout = SocketTimeoutException("Сервер не ответил вовремя")
    return withTimeoutOrNull(budgetMs) {
        for (address in health.ordered(candidates, key)) {
            currentCoroutineContext().ensureActive()
            try {
                val result = withTimeoutOrNull(attemptMs) { request(address) } ?: throw timeout
                currentCoroutineContext().ensureActive()
                health.record(key(address), true)
                return@withTimeoutOrNull address to result
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (!error.canTryAnotherServer()) throw error
                health.record(key(address), false)
                if (first == null) first = error
            }
        }
        throw first ?: IOException("Нет доступных серверов")
    } ?: throw first ?: timeout
}
