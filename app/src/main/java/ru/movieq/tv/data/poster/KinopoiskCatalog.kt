package ru.movieq.tv.data.poster

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import ru.movieq.tv.domain.poster.PosterCandidate
import ru.movieq.tv.domain.poster.PosterMatcher
import ru.movieq.tv.domain.poster.PosterQuery
import ru.movieq.tv.domain.poster.posterDigest

/** Reuses a whole search page for all releases, years and language aliases of its films. */
internal class KinopoiskCatalog(private val cache: PosterCache, private val budget: KinopoiskBudget) {
    private val mutex = Mutex()

    suspend fun find(query: PosterQuery, credential: String, fetch: suspend (String) -> List<PosterCandidate>): PosterCandidate? = mutex.withLock {
        val account = posterDigest(credential)
        fun key(title: String) = posterDigest("kp-catalog-v2|$account|${PosterQuery.normalize(title)}")
        val title = query.titles.firstOrNull { it.any { char -> char in 'А'..'я' || char == 'ё' || char == 'Ё' } } ?: query.titles.first()
        var known = false
        val cached = mutableListOf<PosterCandidate>()
        for (alias in query.titles) cache.get(key(alias))?.let { entry ->
            if (PosterQuery.normalize(alias) == PosterQuery.normalize(title)) known = true
            cached += decode(entry.bytes)
        }
        PosterMatcher.select(query, cached.distinctBy { it.id })?.let { return@withLock it }
        if (known) return@withLock null

        // A single metadata call per unknown title. No per-release/season/detail requests.
        budget.reserve(credential)
        val candidates = try { fetch(title).take(20) }
        catch (error: PosterHttpException) {
            budget.block(credential, error.code, error.retrySeconds)
            throw error
        }
        cache.put(key(title), encode(candidates), if (candidates.isEmpty()) 7 * DAY else 90 * DAY)
        val aliases = candidates.flatMap { candidate -> candidate.titles.map { PosterQuery.normalize(it) to candidate } }
            .groupBy({ it.first }, { it.second })
        for ((alias, rows) in aliases) {
            if (alias == PosterQuery.normalize(title)) continue
            val previous = cache.get(key(alias))?.let { decode(it.bytes) }.orEmpty()
            cache.put(key(alias), encode((previous + rows).distinctBy { it.id }.take(20)), 90 * DAY)
        }
        PosterMatcher.select(query, candidates)
    }

    private fun encode(rows: List<PosterCandidate>): ByteArray? = if (rows.isEmpty()) null else JSONArray().apply {
        rows.forEach { row -> put(JSONObject().put("id", row.id).put("names", JSONArray(row.titles))
            .put("year", row.year).put("series", row.series).put("url", row.url).put("description", row.description)
            .put("genres", row.genres).put("rating", row.rating).put("trailer", row.trailer)) }
    }.toString().toByteArray(Charsets.UTF_8)

    private fun decode(bytes: ByteArray?): List<PosterCandidate> = try {
        if (bytes == null) emptyList() else {
            val rows = JSONArray(bytes.toString(Charsets.UTF_8))
            (0 until minOf(rows.length(), 20)).map { i ->
                val row = rows.getJSONObject(i)
                val names = row.getJSONArray("names")
                PosterCandidate(row.getString("id"), (0 until minOf(names.length(), 3)).map(names::getString),
                    if (row.isNull("year")) null else row.getInt("year"), row.getBoolean("series"), row.getString("url"),
                    row.optString("description"), row.optString("genres"), row.optString("rating"), row.optString("trailer"))
            }
        }
    } catch (_: org.json.JSONException) { emptyList() }

    companion object { private const val DAY = 86_400_000L }
}

/** Persistent, per-key local budget. Shared quotas on other devices are enforced by HTTP 402. */
internal class KinopoiskBudget(private val directory: File, private val now: () -> Long = System::currentTimeMillis,
    private val limit: Int = 500) {
    private data class State(val start: Long, val used: Int, val until: Long = 0, val code: Int = 402)
    private val mutex = Mutex()
    private fun file(credential: String) = File(directory, posterDigest(credential) + ".quota")
    private fun read(file: File): State {
        val backup = File(file.path + ".bak")
        if (!file.exists() && backup.exists()) backup.renameTo(file)
        if (!file.exists()) return State(now(), 0)
        return try { DataInputStream(file.inputStream()).use {
            if (it.readInt() != 1) throw IOException("Invalid poster quota state")
            State(it.readLong(), it.readInt(), it.readLong(), it.readInt())
        } } catch (error: IOException) { throw IOException("Cannot read poster quota state", error) }
    }
    private fun write(file: File, state: State) {
        directory.mkdirs()
        val temp = File(file.path + ".tmp")
        val backup = File(file.path + ".bak")
        try {
            DataOutputStream(temp.outputStream()).use {
                it.writeInt(1); it.writeLong(state.start); it.writeInt(state.used); it.writeLong(state.until); it.writeInt(state.code)
            }
            if (file.exists()) {
                backup.delete()
                if (!file.renameTo(backup)) throw IOException("Cannot preserve poster quota state")
            }
            if (!temp.renameTo(file)) { backup.renameTo(file); throw IOException("Cannot save poster quota state") }
            backup.delete()
        } finally { temp.delete() }
    }
    suspend fun reserve(credential: String) = mutex.withLock {
        val file = file(credential)
        val saved = read(file)
        val state = if (now() - saved.start >= DAY) saved.copy(start = now(), used = 0) else saved
        if (state.until > now()) throw PosterHttpException(state.code, (state.until - now() + 999) / 1000)
        if (state.used >= limit) throw PosterHttpException(402, (state.start + DAY - now() + 999) / 1000)
        // Persist before sending: cancellation or process death must not reset the spent call.
        write(file, state.copy(used = state.used + 1))
    }
    suspend fun block(credential: String, code: Int, retry: Long?) = mutex.withLock {
        val duration = when (code) { 402 -> DAY; 429 -> (retry ?: 60).coerceIn(30, 86400) * 1000; 401, 403 -> 300_000; else -> return@withLock }
        val file = file(credential)
        write(file, read(file).copy(until = now() + duration, code = code))
    }
    companion object { private const val DAY = 86_400_000L }
}
