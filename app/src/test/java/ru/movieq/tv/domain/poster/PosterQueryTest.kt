package ru.movieq.tv.domain.poster

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.model.TitleDetails
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

class PosterQueryTest {
    @Test fun relatedSearchReusesTheActualQueryAndFallsBackToTheCleanTitle() {
        val result = TorrentItem(title = "Пацаны / The Boys [Сезон 2] WEB-DL 1080p", searchQuery = "  The Boys S02  ")
        assertEquals("The Boys S02", TitleDetails.from(result).relatedQuery)
        assertEquals("Пацаны", TitleDetails.from(result.copy(searchQuery = " ")).relatedQuery)
        assertEquals("", TitleDetails.from(TorrentItem(title = "magnet:?xt=test")).relatedQuery)
    }

    @Test fun cardQueryAndTrailer() {
        fun title(raw: String) = TitleDetails.from(TorrentItem(title = raw)).name
        assertEquals("Дюна", title("Дюна / Dune (2021) WEB-DL 1080p DUB"))
        assertEquals("1917", title("1917 (2019)"))
        assertEquals("Пацаны", title("Пацаны [Сезон 1]"))
        listOf("Сборник фильмов", "magnet:?xt=test", "https://example.org").forEach { assertEquals("", title(it)) }
        val link = "https://youtu.be/abcdef12345"
        assertEquals(link, TitleDetails.trailerUrl(link))
        listOf("$link?token=abc", "javascript:test", "https://evil.org/abcdef12345").forEach {
            assertNull(TitleDetails.trailerUrl(it))
        }
    }

    @Test fun htmlAndIndexedReleasesShareIdentityWithoutTrackerMetadata() {
        val html = query("Матрица / The Matrix (Лана и Лилли Вачовски) [1999, США, фантастика] BDRip 1080p [DUB]")
        val indexed = PosterQuery.from(TorrentItem(title = "Матрица (1999) WEB-DL 2160p", source = TorrentSource.JACRED, releaseYear = 1999))!!
        assertEquals(listOf("Матрица", "The Matrix"), html.titles)
        assertEquals(1999, html.year)
        assertEquals(html.identity, indexed.identity)
    }

    @Test fun numericTitlesAndSeasonRangesArePreserved() {
        assertEquals(listOf("1917"), query("1917 (2019) BDRip 1080p").titles)
        assertEquals(1968, query("2001: A Space Odyssey (1968) 1080p").year)
        assertEquals(listOf("500 дней лета"), query("(500) дней лета (2009) BDRip").titles)
        val series = query("Пацаны / The Boys [Сезон: 1 / Серии: 1-8 из 8] [2019-2024, WEB-DL]")
        assertEquals(listOf("Пацаны", "The Boys"), series.titles)
        assertEquals(2019, series.year)
        assertTrue(series.series)
        assertTrue(PosterQuery.from(TorrentItem(title = "The Boys (2019)", forumName = "Сериалы"))!!.series)
    }

    @Test fun plainAndDotSeparatedTitlesWorkWhileSoftwareIsSkipped() {
        assertEquals(listOf("Дюна"), query("Дюна 1080p [DUB]").titles)
        assertEquals("the matrix", PosterQuery.normalize(query("The.Matrix.1999.1080p").titles.first()))
        assertNull(PosterQuery.from(TorrentItem(title = "JetBrains IntelliJ IDEA Ultimate 2026.1 Repack")))
        assertNull(PosterQuery.from(TorrentItem(title = "[1080p]")))
    }

    @Test fun exactYearWinsAndWrongYearOrSequelIsRejected() {
        val query = query("Дюна (2021) WEB-DL")
        assertEquals("new", PosterMatcher.select(query, listOf(candidate("old", "Дюна", 1984), candidate("new", "Дюна", 2021)))?.id)
        assertNull(PosterMatcher.select(query, listOf(candidate("old", "Дюна", 1984))))
        assertNull(PosterMatcher.select(query("Дюна 2 (2024)"), listOf(candidate("one", "Дюна", 2024))))
    }

    @Test fun originalAliasAndLocalizedYearDifferenceCanMatch() {
        val query = query("Необычный перевод / The Matrix (2000)")
        assertEquals("matrix", PosterMatcher.select(query, listOf(candidate("matrix", "The Matrix", 1999)))?.id)
        assertEquals("еще один фильм", PosterQuery.normalize("Ещё: один фильм!"))
    }

    @Test fun ambiguousRemakesWithoutYearStayUnknownAndDoNotUsePopularity() {
        assertNull(PosterMatcher.select(query("Дюна"), listOf(candidate("old", "Дюна", 1984), candidate("new", "Дюна", 2021))))
        assertNull(PosterMatcher.select(query("Фильм (2020)"), listOf(candidate("a", "Фильм", 2020), candidate("b", "Фильм", 2020))))
    }

    @Test fun laterSeasonsCanUseSeriesPosterButAmbiguousSeriesStayUnknown() {
        val query = query("The Boys S04 (2024) WEB-DL")
        val series = PosterCandidate("boys", listOf("The Boys"), 2019, true, "https://image.tmdb.org/a.jpg")
        assertEquals("boys", PosterMatcher.select(query, listOf(series))?.id)
        assertNull(PosterMatcher.select(query, listOf(series, series.copy(id = "remake", year = 2020))))
    }

    @Test fun credentialsAreRedactedAndValidated() {
        assertFalse(PosterSettings(tmdbToken = "personal-secret").toString().contains("personal-secret"))
        assertFalse(PosterSettings.validCredential("bad\nheader"))
        assertFalse(PosterSettings.validCredential("ключ"))
        assertTrue(PosterSettings.validCredential(""))
    }

    private fun query(title: String) = requireNotNull(PosterQuery.from(TorrentItem(title = title)))
    private fun candidate(id: String, title: String, year: Int) = PosterCandidate(id, listOf(title), year, false, "https://image.tmdb.org/poster.jpg")
}
