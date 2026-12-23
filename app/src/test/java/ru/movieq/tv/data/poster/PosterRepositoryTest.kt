package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.poster.PosterQuery
import ru.movieq.tv.domain.poster.posterDigest

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class PosterRepositoryTest {
    private val query = PosterQuery(listOf("Матрица"), 1999, false)
    private val settings = PosterSettings(PosterProvider.TMDB, tmdbToken = "personal")

    @Test fun homeReadsOnlyMatchingCachedArtworkWithoutStartingSearches() = runBlocking {
        val fixture = Fixture()
        try {
            val calls = AtomicInteger()
            val repo = fixture.repository { _, _ -> calls.incrementAndGet(); byteArrayOf(7) }
            val film = query.copy(titles = listOf("Матрица", "The Matrix"))
            assertNull(repo.load(film, settings, cachedOnly = true))
            assertEquals(0, calls.get())
            repo.load(film, settings)
            assertArrayEquals(byteArrayOf(7), repo.load(film, settings, cachedOnly = true))
            val other = film.copy(titles = listOf("Матрица", "Another original"))
            assertNull(repo.load(other, settings, cachedOnly = true))
            assertNull(repo.load(film, settings.copy(enabled = false), cachedOnly = true))
            assertEquals(1, calls.get())
        } finally { fixture.close() }
    }

    @Test fun identicalVisibleRowsShareFlightAndOneReaderCanLeave() = runBlocking {
        val fixture = Fixture()
        try {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val repo = fixture.repository { _, _ -> calls.incrementAndGet(); started.complete(Unit); release.await(); byteArrayOf(1) }
            val first = async(start = CoroutineStart.UNDISPATCHED) { repo.load(query, settings) }
            withTimeout(2000) { started.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { repo.load(query, settings) }
            first.cancelAndJoin()
            release.complete(Unit)
            assertArrayEquals(byteArrayOf(1), withTimeout(2000) { second.await() })
            assertEquals(1, calls.get())
        } finally { fixture.close() }
    }

    @Test fun lastReaderCancelsWorkAndNewReaderCanRetry() = runBlocking {
        val fixture = Fixture()
        try {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val repo = fixture.repository { _, _ ->
                if (calls.incrementAndGet() == 1) {
                    try { started.complete(Unit); awaitCancellation() } finally { cancelled.complete(Unit) }
                } else byteArrayOf(2)
            }
            val first = async { repo.load(query, settings) }
            withTimeout(2000) { started.await() }
            first.cancelAndJoin()
            withTimeout(2000) { cancelled.await() }
            assertArrayEquals(byteArrayOf(2), repo.load(query, settings))
            assertEquals(2, calls.get())
        } finally { fixture.close() }
    }

    @Test fun persistentPositiveAndNegativeResultsExpireAndSurviveRepositoryRestart() = runBlocking {
        val fixture = Fixture()
        try {
            var time = 1_000_000L
            val calls = AtomicInteger()
            fun repository() = PosterRepository(fixture.scope, PosterCache(fixture.directory) { time }, { q, _ ->
                calls.incrementAndGet()
                if (q.year == 1999) byteArrayOf(3) else null
            }, { time })
            val absent = query.copy(year = 2020)
            val repo = repository()
            assertNotNull(repo.load(query, settings)); assertNull(repo.load(absent, settings))
            assertNotNull(repository().load(query, settings)); assertNull(repository().load(absent, settings))
            assertEquals(2, calls.get())
            time += 24L * 60 * 60 * 1000 + 1
            assertNull(repository().load(absent, settings)); assertEquals(3, calls.get())
            assertNotNull(repository().load(query, settings)); assertEquals(3, calls.get())
            time += 30L * 24 * 60 * 60 * 1000
            assertNotNull(repository().load(query, settings)); assertEquals(4, calls.get())
        } finally { fixture.close() }
    }

    @Test fun providerAndCredentialChangesAreIsolatedAndDisabledNeedsNoRequests() = runBlocking {
        val fixture = Fixture()
        try {
            val calls = AtomicInteger()
            val repo = fixture.repository { _, _ -> calls.incrementAndGet(); byteArrayOf(4) }
            repo.load(query, settings)
            repo.load(query, settings.copy(tmdbToken = "other"))
            repo.load(query, PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "kp"))
            repo.load(query, settings.copy(provider = PosterProvider.OFF))
            repo.load(query, PosterSettings(PosterProvider.TMDB))
            repo.load(query, settings)
            assertEquals(3, calls.get())
            assertTrue(fixture.directory.listFiles()!!.all { it.name.matches(Regex("[0-9a-f]{64}")) })
        } finally { fixture.close() }
    }

    @Test fun keylessCinemetaLoadsButItsSeparateSwitchSkipsRequestsAndRetainsCache() = runBlocking {
        val fixture = Fixture()
        try {
            val calls = AtomicInteger()
            val repo = fixture.repository { _, _ -> calls.incrementAndGet(); byteArrayOf(9) }
            val cinemeta = PosterSettings()
            assertEquals(PosterProvider.CINEMETA, cinemeta.provider)
            assertNotNull(repo.load(query, cinemeta))
            assertNull(repo.load(query, cinemeta.copy(enabled = false)))
            assertNotNull(repo.load(query, cinemeta.copy(tmdbToken = "unused")))
            assertEquals(1, calls.get())
        } finally { fixture.close() }
    }

    @Test fun transientFailureDoesNotPoisonDiskAndQuotaPausesOtherWorks() = runBlocking {
        val fixture = Fixture()
        try {
            var time = 1000L
            val calls = AtomicInteger()
            val repo = PosterRepository(fixture.scope, PosterCache(fixture.directory) { time }, { _, _ ->
                if (calls.incrementAndGet() == 1) throw PosterHttpException(429, 120)
                byteArrayOf(5)
            }, { time })
            assertNull(repo.load(query, settings))
            assertNull(repo.load(query.copy(titles = listOf("Другой фильм")), settings))
            assertEquals(1, calls.get())
            assertEquals(0, fixture.directory.listFiles()!!.size)
            assertTrue(repo.problem.value!!.contains("Лимит"))
            time += 120_001
            assertNotNull(repo.load(query, settings))
            assertEquals(2, calls.get()); assertNull(repo.problem.value)
        } finally { fixture.close() }
    }

    @Test fun simultaneousJobsAreBoundedEvenForManyDifferentTitles() = runBlocking {
        val fixture = Fixture()
        try {
            val active = AtomicInteger()
            val maximum = AtomicInteger()
            val full = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val repo = fixture.repository { _, _ ->
                val count = active.incrementAndGet()
                maximum.updateAndGet { maxOf(it, count) }
                if (count == 3) full.complete(Unit)
                try { release.await(); byteArrayOf(6) } finally { active.decrementAndGet() }
            }
            val jobs = (1..20).map { index -> async { repo.load(query.copy(titles = listOf("Фильм $index")), settings) } }
            withTimeout(2000) { full.await() }
            assertEquals(3, maximum.get())
            release.complete(Unit)
            withTimeout(5000) { jobs.awaitAll() }
            assertEquals(3, maximum.get())
        } finally { fixture.close() }
    }

    @Test fun cacheCorruptionAndUnavailableDiskFallBackToFetching() = runBlocking {
        val fixture = Fixture()
        try {
            val key = posterDigest("v3|${posterDigest("${settings.provider}|${settings.credential}")}|${query.identity}|")
            java.io.File(fixture.directory, key).writeText("broken")
            val repo = fixture.repository { _, _ -> byteArrayOf(7) }
            assertArrayEquals(byteArrayOf(7), repo.load(query, settings))
            val unusable = java.io.File(fixture.directory, "is-file").apply { writeText("file") }
            val fallback = PosterRepository(fixture.scope, PosterCache(unusable), { _, _ -> byteArrayOf(8) })
            assertArrayEquals(byteArrayOf(8), fallback.load(query, settings))
        } finally { fixture.close() }
    }

    private class Fixture {
        val directory = Files.createTempDirectory("posters-test-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        fun repository(fetch: suspend (PosterQuery, PosterSettings) -> ByteArray?) = PosterRepository(scope, PosterCache(directory), fetch)
        fun close() { scope.cancel(); directory.deleteRecursively() }
    }
}
