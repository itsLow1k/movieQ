package ru.movieq.tv.data.poster

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.poster.PosterCandidate
import ru.movieq.tv.domain.poster.PosterQuery

class KinopoiskCatalogTest {
    private val rows = listOf(
        PosterCandidate("1", listOf("Матрица", "The Matrix"), 1999, false, "https://st.kp.yandex.net/1.jpg"),
        PosterCandidate("2", listOf("Матрица", "Matrix remake"), 2020, false, "https://st.kp.yandex.net/2.jpg"))
    private val query = PosterQuery(listOf("Матрица", "The Matrix"), 1999, false)

    @Test fun manyReleasesYearsAndAliasesShareOnePageEvenAfterRestart() = runBlocking {
        val dir = Files.createTempDirectory("kp-catalog").toFile()
        try {
            var calls = 0
            fun catalog() = KinopoiskCatalog(PosterCache(File(dir, "metadata")), KinopoiskBudget(File(dir, "quota")))
            val catalog = catalog()
            val results = (1..30).map { async { catalog.find(query, "fixture") { calls++; rows } } }.awaitAll()
            assertTrue(results.all { it?.id == "1" })
            assertEquals("2", catalog.find(query.copy(year = 2020), "fixture") { calls++; rows }?.id)
            assertEquals("1", catalog().find(query.copy(titles = listOf("The Matrix")), "fixture") { calls++; rows }?.id)
            assertEquals(1, calls)
        } finally { dir.deleteRecursively() }
    }

    @Test fun negativeMetadataSurvivesRestartButExpiresAndKeysStayIsolated() = runBlocking {
        val dir = Files.createTempDirectory("kp-negative").toFile()
        try {
            var time = 1000L
            var calls = 0
            fun catalog() = KinopoiskCatalog(PosterCache(File(dir, "metadata"), now = { time }), KinopoiskBudget(File(dir, "quota"), now = { time }))
            assertNull(catalog().find(query, "one") { calls++; emptyList() })
            assertNull(catalog().find(query, "one") { calls++; rows })
            assertNotNull(catalog().find(query, "two") { calls++; rows })
            assertEquals(2, calls)
            time += 7 * 86_400_000L + 1
            assertNotNull(catalog().find(query, "one") { calls++; rows })
            assertEquals(3, calls)
        } finally { dir.deleteRecursively() }
    }

    @Test fun spentBudgetAndServerExhaustionSurviveRestartWhileCachedResultsStillWork() = runBlocking {
        val dir = Files.createTempDirectory("kp-budget").toFile()
        try {
            var time = 1000L
            fun budget() = KinopoiskBudget(File(dir, "quota"), now = { time }, limit = 2)
            budget().reserve("one"); budget().reserve("one")
            try { budget().reserve("one"); fail("Budget reset on restart") } catch (e: PosterHttpException) { assertEquals(402, e.code) }
            budget().reserve("two")
            time += 86_400_001
            budget().reserve("one")
            val cache = PosterCache(File(dir, "metadata"), now = { time })
            KinopoiskCatalog(cache, budget()).find(query, "two") { rows }
            budget().block("two", 402, null)
            assertNotNull(KinopoiskCatalog(cache, budget()).find(query, "two") { fail("Cached work made an API call"); rows })
            try {
                KinopoiskCatalog(cache, budget()).find(query.copy(titles = listOf("Unknown")), "two") { fail("Blocked key called API"); rows }
                fail("Expected saved quota block")
            } catch (e: PosterHttpException) { assertEquals(402, e.code) }
        } finally { dir.deleteRecursively() }
    }

    @Test fun server402IsPersistedBeforeAnotherTitleCanBeRequested() = runBlocking {
        val dir = Files.createTempDirectory("kp-402").toFile()
        try {
            var calls = 0
            fun catalog() = KinopoiskCatalog(PosterCache(File(dir, "metadata")), KinopoiskBudget(File(dir, "quota")))
            repeat(2) { index ->
                try { catalog().find(query.copy(titles = listOf("Film $index")), "fixture") { calls++; throw PosterHttpException(402, null) } }
                catch (e: PosterHttpException) { assertEquals(402, e.code) }
            }
            assertEquals(1, calls)
        } finally { dir.deleteRecursively() }
    }
}
