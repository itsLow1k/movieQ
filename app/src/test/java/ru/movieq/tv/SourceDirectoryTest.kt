package ru.movieq.tv

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.settings.SourceDirectory
import ru.movieq.tv.data.settings.SourceSearchMode

class SourceDirectoryTest {
    private val sample = """{"rutracker":[],"hdrezka":[],"jacred":[],"rutor":["https://one.example","https://two.example"]}"""

    @Test fun preservesOrderAndAllowsRemoval() {
        val lists = SourceDirectory.parse(sample)
        assertEquals(listOf("https://one.example", "https://two.example"), lists[SourceSearchMode.RUTOR])
        assertEquals(emptyList<String>(), lists[SourceSearchMode.HTML])
    }

    @Test fun rejectsWholeInvalidResponse() {
        for (invalid in listOf("http://x.test", "https://127.0.0.1", "https://router.local", "https://user:pass@x.test",
            "https://x.test/?key=abc", "https://x.test/path", "https://x.test#frag", "https://x.test:8888")) {
            assertTrue(runCatching { SourceDirectory.parse(sample.replace("https://two.example", invalid)) }.isFailure)
        }
        for (invalid in listOf("{}", sample + "oops", sample.replace("jacred", "bad"), "[".repeat(5000))) {
            assertTrue(runCatching { SourceDirectory.parse(invalid) }.isFailure)
        }
    }
}
