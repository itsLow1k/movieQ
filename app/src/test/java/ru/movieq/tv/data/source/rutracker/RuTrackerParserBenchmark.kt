package ru.movieq.tv.data.source.rutracker

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.security.MessageDigest

/** Opt-in desktop JVM benchmark; timings deliberately are not pass/fail thresholds. */
class RuTrackerParserBenchmark {
    @Test fun benchmarkSavedPages() {
        assumeTrue(System.getenv("RUTORRENT_PARSER_BENCHMARK") == "1")
        val parser = RuTrackerParser()
        val before = RuTrackerParserBeforeOptimization()
        for ((name, expected) in listOf("harry-potter-results" to 30, "anime" to 24, "series-one" to 34, "series-two" to 33, "tutorials" to 50)) {
            val html = requireNotNull(javaClass.getResource("/rutracker/$name-sanitized.html")).readText()
            val reference = parser.parseTorrentItems(html)
            assertEquals(expected, reference.size)
            assertEquals(before.parseTorrentItems(html), reference)
            val digest = MessageDigest.getInstance("SHA-256").digest(reference.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
            repeat(100) {
                assertEquals(reference, before.parseTorrentItems(html))
                assertEquals(reference, parser.parseTorrentItems(html))
            }
            fun measure(parse: () -> Any): Double {
                val start = System.nanoTime()
                repeat(20) { assertEquals(reference, parse()) }
                return (System.nanoTime() - start) / 20_000.0
            }
            val oldSamples = mutableListOf<Double>()
            val newSamples = mutableListOf<Double>()
            repeat(11) { round ->
                if (round % 2 == 0) {
                    oldSamples += measure { before.parseTorrentItems(html) }
                    newSamples += measure { parser.parseTorrentItems(html) }
                } else {
                    newSamples += measure { parser.parseTorrentItems(html) }
                    oldSamples += measure { before.parseTorrentItems(html) }
                }
            }
            println("PARSER_AB|$name|${reference.size}|${oldSamples.sorted()[5]}|${newSamples.sorted()[5]}|$digest")
        }
    }
}
