package ru.movieq.tv.data.source.jacred

import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient

import java.io.IOException
import java.util.Locale
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.search.TorrentVideoClassifier
import ru.movieq.tv.domain.search.TorrentVoiceOverDetector
import ru.movieq.tv.data.network.JsonApiTransport
import ru.movieq.tv.data.network.ApiHttpException

data class JacRedTrackerCatalog(val names: List<String>, val detailed: Boolean = true)
internal data class JacRedSearchResult(val items: List<TorrentItem>, val skippedMagnets: Int)

/** JacRed Jackett JSON API. Searches the server's index, without HTML or direct tracker downloads. */
class JacRedClient(baseUrl: String, apiKey: String = "", httpClient: OkHttpClient? = null) {
    private val transport = JsonApiTransport(baseUrl, "JacRed", apiKey, httpClient)

    private suspend fun results(query: String): JSONArray {
        val root = transport.get("api/v2.0/indexers/all/results", mapOf("query" to query)) as? JSONObject
            ?: throw IOException("JacRed: ожидается объект с Results")
        if (!root.isNull("Error") || (!root.isNull("Errors") && root.optJSONArray("Errors")?.length() != 0))
            throw IOException("JacRed: сервер сообщил об ошибке поиска")
        return root.optJSONArray("Results") ?: throw IOException("JacRed: ответ не содержит массив Results")
    }

    suspend fun checkAvailability(): Boolean {
        // Empty query exercises the authenticated search endpoint, not a public health page.
        // It confirms access to the API, not freshness or completeness of the server's index.
        results("")
        return true
    }

    /** Discovery only: never infer a server's complete tracker set from a search sample. */
    suspend fun getTrackers(): JacRedTrackerCatalog {
        val first = try {
            transport.get("api/v1.0/trackers")
        } catch (error: ApiHttpException) {
            if (error.statusCode !in listOf(403, 404, 405, 501)) throw error
            null
        }
        if (first is JSONArray) return JacRedTrackerCatalog(trackerNames(first))
        val rows = transport.get("api/v2.0/indexers") as? JSONArray
            ?: throw IOException("JacRed: сервер не предоставил список трекеров")
        if (rows.length() > 500) throw IOException("JacRed: слишком большой список трекеров")
        val names = JSONArray()
        var aggregate = false
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: throw IOException("JacRed: некорректный список трекеров")
            val id = row.opt("id") as? String ?: throw IOException("JacRed: трекер без идентификатора")
            if (id.equals("all", true)) { aggregate = true; continue }
            if (row.opt("configured") == false) continue
            names.put(id)
        }
        val trackers = trackerNames(names)
        return JacRedTrackerCatalog(trackers, detailed = trackers.isNotEmpty() || !aggregate)
    }

    private fun trackerNames(rows: JSONArray): List<String> {
        if (rows.length() > 500) throw IOException("JacRed: слишком большой список трекеров")
        return (0 until rows.length()).map { index ->
            val value = (rows.opt(index) as? String)?.trim()
            if (value.isNullOrEmpty() || value.length > 100 || value.any { it.code < 32 })
                throw IOException("JacRed: некорректное название трекера")
            value
        }.distinctBy { it.lowercase(Locale.ROOT) }.sortedBy { it.lowercase(Locale.ROOT) }
    }

    suspend fun search(query: String): List<TorrentItem> = searchWithDiagnostics(query).items

    internal suspend fun searchWithDiagnostics(query: String): JacRedSearchResult {
        val rows = results(query)
        val items = linkedMapOf<String, TorrentItem>()
        var skippedMagnets = 0
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: throw IOException("JacRed: некорректная запись результата")
            val title = string(row, "Title").takeIf { it.isNotBlank() }
                ?: throw IOException("JacRed: результат без названия")
            val category = string(row, "CategoryDesc")
            val categories = row.optJSONArray("Category")
            if (!row.isNull("Category") && categories == null) throw IOException("JacRed: некорректный список категорий")
            val ids = (0 until (categories?.length() ?: 0)).map {
                categories!!.optInt(it, -1).takeIf { id -> id >= 0 }
                    ?: throw IOException("JacRed: некорректный ID категории")
            }
            val hasVideoCategory = ids.any { it in 2000..2999 || it in 5000..5999 }
            if (TorrentVideoClassifier.classify(title, "") == TorrentVideoClassifier.Kind.NON_VIDEO) continue
            if (!hasVideoCategory && (ids.isNotEmpty() ||
                    !(category.startsWith("Movies", true) || category.startsWith("TV", true) ||
                        TorrentVideoClassifier.classify(title, category) == TorrentVideoClassifier.Kind.VIDEO))) continue
            val magnet = try { RuTrackerTorrentClient.normalizeMagnet(string(row, "MagnetUri")) }
            catch (_: RuntimeException) {
                skippedMagnets++
                continue
            }
            val url = listOf("Details", "InfoUrl", "Guid").asSequence().map { string(row, it) }
                .firstOrNull { it.toHttpUrlOrNull()?.let { url -> url.username.isEmpty() && url.password.isEmpty() } == true }
                ?: magnet
            val info = row.optJSONObject("info")
            val size = string(info, "sizeName").ifBlank { formatSize(row.optDouble("Size", Double.NaN)) }
            val voices = info?.optJSONArray("voices")?.let { values ->
                (0 until values.length()).mapNotNull { values.opt(it) as? String }.joinToString(" / ")
            } ?: string(info, "voices")
            val date = string(row, "PublishDate").let {
                val match = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(it)
                if (match == null) "" else "${match.groupValues[3]}.${match.groupValues[2]}.${match.groupValues[1]}"
            }
            val item = TorrentItem(title = title, url = url, source = TorrentSource.JACRED, magnetUrl = magnet,
                size = size, seeds = count(row, "Seeders"), peers = count(row, "Peers"), addedDate = date,
                voiceOver = voices.ifBlank { TorrentVoiceOverDetector.detect(title) },
                forumName = category, tracker = string(row, "Tracker"),
                releaseYear = info?.optInt("relased", 0)?.takeIf { it in 1888..2200 } ?: 0,
                videoFormat = string(info, "videotype").trim().lowercase(Locale.ROOT).take(40),
                indexedQuality = info?.optInt("quality", 0)?.takeIf { it in listOf(480, 576, 720, 1080, 1440, 2160, 4320) } ?: 0)
            val identity = RuTrackerTorrentClient.magnetIdentity(magnet)
            if (!items.containsKey(identity)) items[identity] = item
        }
        if (items.isEmpty() && skippedMagnets > 0) {
            throw IOException("JacRed: нет раздач с поддерживаемым magnet (BTIH)")
        }
        return JacRedSearchResult(items.values.toList(), skippedMagnets)
    }

    private fun count(row: JSONObject, key: String): String = if (row.has(key) && !row.isNull(key))
        row.optLong(key, -1).takeIf { it >= 0 }?.toString().orEmpty() else ""

    private fun string(row: JSONObject?, key: String): String = row?.opt(key) as? String ?: ""

    private fun formatSize(bytes: Double): String {
        if (!bytes.isFinite() || bytes < 0) return ""
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = bytes
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
        return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
    }
}
