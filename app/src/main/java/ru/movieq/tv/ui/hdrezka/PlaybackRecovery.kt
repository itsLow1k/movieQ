package ru.movieq.tv.ui.hdrezka

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import ru.movieq.tv.Metrics
import ru.movieq.tv.FailureAt
import ru.movieq.tv.data.source.hdrezka.HdRezkaHttpException
import ru.movieq.tv.data.source.hdrezka.HdRezkaPremiumRequiredException

// A long Retry-After belongs to the manual retry UI, never shorten it.
internal fun streamRetryDelay(header: String?, now: Long = System.currentTimeMillis()): Long? {
    val value = header?.trim() ?: return 1_000L
    if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
        return value.toLongOrNull()?.takeIf { it <= 5 }?.times(1_000L)
    }
    val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("GMT")
        isLenient = false
    }
    val at = runCatching { date.parse(value)?.time }.getOrNull() ?: return 1_000L
    return (at - now).coerceAtLeast(0L).takeIf { it <= 5_000L }
}

// A recovery may involve several URLs, but has one outcome per operation.
internal class PlaybackOperation(
    val stage: String,
    private val emit: (String, String) -> Unit = Metrics::playback
) {
    var attempts = 0
        private set
    private var retried = false
    private var exhausted = false
    var finished = false
        private set

    init { emit(stage, "start") }

    fun retry() {
        if (finished) return
        if (!retried) emit(stage, "retry")
        retried = true
        attempts++
        emit(stage, "attempt")
    }

    fun exhaust() {
        if (!finished && !exhausted) emit(stage, "exhausted")
        exhausted = true
    }

    fun ready() = finish(when {
        exhausted -> "rollback"
        retried -> "recovered"
        else -> "ready"
    })

    fun fail() = finish("failed")
    fun cancel() = finish("cancel")

    private fun finish(result: String) {
        if (finished) return
        finished = true
        emit(stage, result)
    }
}

// Format shared with tools/analytics/diagnostics.py. Counts saturate at 3.
internal fun playbackContext(
    stage: String, phase: Char, format: Char, action: Char,
    retryAfter: Char, remaining: Int, attempts: Int, elapsedMs: Long
): String {
    val time = when {
        elapsedMs < 1_000 -> 'f'
        elapsedMs < 3_000 -> 'm'
        elapsedMs < 10_000 -> 's'
        else -> 'o'
    }
    return ".p$stage.$phase$format$action$retryAfter" +
        "${remaining.coerceIn(0, 3)}${attempts.coerceIn(0, 3)}$time"
}

// Only foreground stream lookups can be replayed. Never retry login or bulk subscription probes.
internal suspend fun <T> streamLookup(
    stage: String, emit: (String, String) -> Unit = Metrics::playback, load: suspend () -> T
): T {
    val operation = PlaybackOperation(stage, emit)
    val started = System.nanoTime()
    var retryAfter = 'x'
    fun report(error: Exception, action: Char) {
        Metrics.failure(FailureAt.STREAM, error, playback = playbackContext(
            stage, 'q', 'u', action, retryAfter, 0, operation.attempts, (System.nanoTime() - started) / 1_000_000))
    }
    try {
        val result = try {
            load()
        } catch (error: HdRezkaHttpException) {
            if (error.code != 503) throw error
            val wait = streamRetryDelay(error.retryAfter)
            retryAfter = when {
                error.retryAfter == null -> 'a'
                wait == null -> 'l'
                else -> 'd'
            }
            if (wait == null) throw error
            delay(wait)
            currentCoroutineContext().ensureActive()
            report(error, 'n')
            operation.retry()
            load()
        }
        operation.ready()
        return result
    } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
        operation.fail()
        throw error
    } catch (error: CancellationException) {
        operation.cancel()
        throw error
    } catch (error: HdRezkaPremiumRequiredException) {
        operation.cancel()
        throw error
    } catch (error: Exception) {
        report(error, 'f')
        operation.fail()
        throw error
    }
}
