package ru.movieq.tv.data.poster

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PosterCacheTest {
    @Test fun diskHitProtectsTheEntryWhenCountLimitIsReached() = runBlocking {
        val dir = Files.createTempDirectory("poster-lru").toFile()
        try {
            val cache = PosterCache(dir, memoryLimit = 0, maxEntries = 2)
            cache.put("hot", byteArrayOf(1), 60_000)
            cache.put("cold", byteArrayOf(2), 60_000)
            assertTrue(File(dir, "hot").setLastModified(1_000_000))
            assertTrue(File(dir, "cold").setLastModified(2_000_000))
            assertNotNull(cache.get("hot"))
            cache.put("new", byteArrayOf(3), 60_000)
            assertEquals(setOf("hot", "new"), dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun diskBudgetEvictsOldEntriesAndLegacyImagesAreCompactedOnceWithoutRefetching() = runBlocking {
        val directory = Files.createTempDirectory("poster-size").toFile()
        try {
            val cache = PosterCache(directory, memoryLimit = 80, diskLimit = 250, maxEntries = 3)
            repeat(10) { cache.put("entry-$it", ByteArray(100), 10000) }
            assertTrue(directory.listFiles()!!.sumOf { it.length() } <= 250)
            assertTrue(directory.listFiles()!!.size <= 3)
            val legacy = File(directory, "legacy")
            DataOutputStream(legacy.outputStream()).use { it.writeInt(1); it.writeLong(System.currentTimeMillis() + 10000); it.writeInt(100); it.write(ByteArray(100)) }
            val migrated = PosterCache(directory, legacyTransform = { byteArrayOf(9) })
            assertArrayEquals(byteArrayOf(9), migrated.get("legacy")!!.bytes)
            DataInputStream(legacy.inputStream()).use { assertEquals(2, it.readInt()) }
            assertEquals(17L, legacy.length())
            assertArrayEquals(byteArrayOf(9), PosterCache(directory, legacyTransform = { error("Already compacted") }).get("legacy")!!.bytes)
        } finally { directory.deleteRecursively() }
    }
}
