package ru.movieq.tv.data.poster

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/** Bounded encoded-image/negative cache; filenames contain hashes, never queries or credentials. */
internal class PosterCache(private val directory: File,
    private val memoryLimit: Int = 1024 * 1024, private val diskLimit: Long = 12L * 1024 * 1024,
    private val maxEntries: Int = 384, private val legacyTransform: ((ByteArray) -> ByteArray)? = null,
    private val now: () -> Long = System::currentTimeMillis) {
    internal data class Entry(val bytes: ByteArray?, val expires: Long)
    private val mutex = Mutex()
    private val memory = LinkedHashMap<String, Entry>(16, .75f, true)
    private var memoryBytes = 0
    private var initialized = false

    suspend fun get(key: String): Entry? = mutex.withLock {
        initialize()
        memory[key]?.let {
            if (it.expires > now()) return@withLock it
            removeMemory(key)
        }
        val file = File(directory, key)
        try {
            if (!file.isFile) return@withLock null
            if (file.length() > 4 * 1024 * 1024 + 16) throw IOException("Invalid poster cache")
            var legacy = false
            val entry = DataInputStream(file.inputStream().buffered()).use { input ->
                val version = input.readInt()
                if (version !in 1..2) throw IOException("Invalid poster cache")
                legacy = version == 1 && legacyTransform != null
                val expires = input.readLong()
                val count = input.readInt()
                if (count !in -1..(4 * 1024 * 1024) || expires <= now()) throw IOException("Expired poster cache")
                val raw = if (count < 0) null else ByteArray(count).also(input::readFully)
                Entry(if (legacy && raw != null) legacyTransform!!.invoke(raw) else raw, expires)
            }
            if (legacy) writeFile(key, entry)
            file.setLastModified(now())
            putMemory(key, entry)
            entry
        } catch (_: IOException) { file.delete(); null }
    }

    suspend fun put(key: String, bytes: ByteArray?, ttl: Long, persistent: Boolean = true) = mutex.withLock {
        initialize()
        val entry = Entry(bytes, now() + ttl)
        putMemory(key, entry)
        if (persistent) writeFile(key, entry)
    }

    private fun writeFile(key: String, entry: Entry) {
        val file = File(directory, key)
        val temp = File(directory, "$key.tmp")
        try {
            DataOutputStream(temp.outputStream().buffered()).use {
                it.writeInt(2); it.writeLong(entry.expires); it.writeInt(entry.bytes?.size ?: -1)
                if (entry.bytes != null) it.write(entry.bytes)
            }
            if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
            trimDisk()
        } catch (_: IOException) { /* Cache failures must never break search. */ }
        finally { temp.delete() }
    }

    private fun initialize() {
        if (initialized) return
        directory.mkdirs()
        directory.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
        trimDisk()
        initialized = true
    }

    private fun putMemory(key: String, entry: Entry) {
        removeMemory(key)
        memory[key] = entry
        memoryBytes += entry.bytes?.size ?: 0
        while (memory.size > maxEntries || memoryBytes > memoryLimit) removeMemory(memory.keys.first())
    }

    private fun removeMemory(key: String) { memoryBytes -= memory.remove(key)?.bytes?.size ?: 0 }

    private fun trimDisk() {
        val files = directory.listFiles()?.filter { it.isFile } ?: return
        var bytes = files.sumOf { it.length() }
        var count = files.size
        if (bytes <= diskLimit && count <= maxEntries) return
        // Read each timestamp once, only when eviction is needed.
        for ((file, _) in files.map { it to it.lastModified() }.sortedBy { it.second }) {
            if (bytes <= diskLimit && count <= maxEntries) break
            val length = file.length()
            if (file.delete()) { bytes -= length; count-- }
        }
    }
}
