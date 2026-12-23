package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.poster.PosterQuery
import ru.movieq.tv.domain.poster.posterDigest

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

/** One shared request per work/provider/key. The last departing row cancels its HTTP call. */
internal class PosterRepository(
    private val scope: CoroutineScope,
    private val cache: PosterCache,
    private val fetch: suspend (PosterQuery, PosterSettings) -> ByteArray?,
    private val now: () -> Long = System::currentTimeMillis
) {
    private class Flight(val job: Deferred<ByteArray?>, var readers: Int = 0)
    private data class Cooldown(val until: Long, val message: String)
    private val mutex = Mutex()
    private val permits = Semaphore(3)
    private val flights = mutableMapOf<String, Flight>()
    private val cooldowns = mutableMapOf<String, Cooldown>()
    private val mutableProblem = MutableStateFlow<String?>(null)
    val problem = mutableProblem.asStateFlow()

    suspend fun load(query: PosterQuery, settings: PosterSettings, cachedOnly: Boolean = false): ByteArray? {
        if (!settings.isEnabled || !settings.isConfigured) return null
        require(PosterSettings.validCredential(settings.credential))
        val account = posterDigest("${settings.provider}|${settings.credential}")
        // A localized title can refer to different originals. Discard old year-only matches.
        val aliases = query.titles.drop(1).joinToString("|") { PosterQuery.normalize(it) }
        val key = posterDigest("v3|$account|${query.identity}|$aliases")
        if (cachedOnly) return cache.get(key)?.bytes
        val flight = mutex.withLock {
            flights.getOrPut(key) {
                Flight(scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    permits.withPermit {
                        cache.get(key)?.let { return@withPermit it.bytes }
                        val blocked = mutex.withLock { cooldowns[account]?.takeIf { it.until > now() } }
                        if (blocked != null) { mutableProblem.value = blocked.message; return@withPermit null }
                        try {
                            val bytes = fetch(query, settings)
                            cache.put(key, bytes, if (bytes == null) DAY else 30 * DAY)
                            mutableProblem.value = null
                            bytes
                        } catch (error: IOException) {
                            val status = error as? PosterHttpException
                            val message = when (status?.code) {
                                401, 403 -> if (settings.requiresCredential) "Проверьте ключ и доступ к API постеров" else "Сервис постеров временно ограничил доступ"
                                402, 429 -> "Лимит запросов постеров исчерпан; повторим позже"
                                else -> "Постеры временно недоступны; поиск работает"
                            }
                            val seconds = when (status?.code) {
                                401, 403 -> 300L
                                402 -> if (settings.provider == ru.movieq.tv.domain.poster.PosterProvider.KINOPOISK) 86_400L else 3600L
                                429 -> (status.retrySeconds ?: 60L).coerceIn(30, 3600)
                                else -> 30L
                            }
                            mutex.withLock {
                                cooldowns.entries.removeAll { it.value.until <= now() }
                                if (cooldowns.size >= 16) cooldowns.clear()
                                cooldowns[account] = Cooldown(now() + seconds * 1000, message)
                            }
                            mutableProblem.value = message
                            cache.put(key, null, 30_000, persistent = false)
                            null
                        }
                    }
                })
            }.also { it.readers++ }
        }
        return try { flight.job.await() }
        finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    flight.readers--
                    if (flight.readers == 0) {
                        if (flights[key] === flight) flights.remove(key)
                        flight.job.cancel()
                    }
                }
            }
        }
    }

    companion object { private const val DAY = 24L * 60 * 60 * 1000 }
}
