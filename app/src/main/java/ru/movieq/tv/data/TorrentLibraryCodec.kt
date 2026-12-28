package ru.movieq.tv.data

import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

internal object TorrentLibraryCodec {
    private const val JSON_TITLE = "title"
    private const val JSON_URL = "url"
    private const val JSON_DOWNLOAD_URL = "downloadUrl"
    private const val JSON_SIZE = "size"
    private const val JSON_SEEDS = "seeds"
    private const val JSON_PEERS = "peers"
    private const val JSON_ADDED_DATE = "addedDate"
    private const val JSON_VOICE_OVER = "voiceOver"

    fun encode(items: List<TorrentItem>): String {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put(JSON_TITLE, item.title)
                    .put(JSON_URL, item.url)
                    .put(JSON_DOWNLOAD_URL, item.downloadUrl)
                    .put(JSON_SIZE, item.size)
                    .put(JSON_SEEDS, item.seeds)
                    .put(JSON_PEERS, item.peers)
                    .put(JSON_ADDED_DATE, item.addedDate)
                    .put(JSON_VOICE_OVER, item.voiceOver)
                    .put("forumId", item.forumId)
                    .put("forumName", item.forumName)
                    .put("source", item.source.name)
                    .put("magnetUrl", item.magnetUrl)
                    .put("tracker", item.tracker)
                    .put("releaseYear", item.releaseYear)
                    .put("videoFormat", item.videoFormat)
                    .put("indexedQuality", item.indexedQuality)
                    .apply {
                        if (item.searchQuery.isNotBlank()) put("searchQuery", item.searchQuery)
                        if (item.releaseId.isNotBlank()) put("releaseId", item.releaseId)
                        if (item.genres.isNotBlank()) put("genres", item.genres)
                        item.episode?.let {
                            put("season", it.season)
                            put("episode", it.number)
                        }
                    }
            )
        }
        return array.toString()
    }

    // A partial read must never become the authoritative list for rewriting or pruning files.
    fun decodeStored(value: String?): List<TorrentItem> =
        if (value == null) emptyList() else decode(value, Int.MAX_VALUE, strict = true)

    private val identityFields = listOf(JSON_TITLE, JSON_URL, JSON_DOWNLOAD_URL, "magnetUrl", "releaseId", "tracker")

    private fun validStoredRow(row: JSONObject): Boolean =
        identityFields.none { row.has(it) && row.opt(it) !is String } &&
            (!row.has("source") || TorrentSource.entries.any { it.name == row.opt("source") })

    // Only for display after strict decoding failed. Never use for retention or updates.
    fun recoverForDisplay(value: String): List<TorrentItem> = try {
        decode(value, Int.MAX_VALUE, strict = true, partial = true)
    } catch (_: IOException) {
        emptyList()
    }

    fun decode(serializedResults: String, maxItems: Int): List<TorrentItem> =
        decode(serializedResults, maxItems, strict = false)

    private fun decode(
        serializedResults: String, maxItems: Int, strict: Boolean, partial: Boolean = false
    ): List<TorrentItem> {
        if (!strict && serializedResults.isEmpty()) return emptyList()
        return try {
            val input = JSONTokener(serializedResults)
            val array = JSONArray(input)
            if (strict && input.nextClean() != '\u0000') throw IOException("Некорректный конец индекса медиатеки")
            val items = ArrayList<TorrentItem>()
            var i = 0
            while (i < array.length() && items.size < maxItems) {
                val jsonObject = array.optJSONObject(i)
                if (jsonObject != null && (!strict || validStoredRow(jsonObject))) {
                    val title = jsonObject.optString(JSON_TITLE)
                    val downloadUrl = jsonObject.optString(JSON_DOWNLOAD_URL)
                    val url = jsonObject.optString(JSON_URL)
                    val magnet = jsonObject.optString("magnetUrl")
                    if (title.isNotEmpty() && (downloadUrl.isNotEmpty() || url.isNotEmpty() || magnet.isNotEmpty())) {
                        val peers = runCatching { jsonObject.optString(JSON_PEERS) }.getOrDefault("")
                        val season = jsonObject.optInt("season", -1)
                        val episode = jsonObject.optInt("episode", -1)
                        items.add(
                            TorrentItem(
                                title = title,
                                url = url,
                                downloadUrl = downloadUrl,
                                size = jsonObject.optString(JSON_SIZE),
                                seeds = jsonObject.optString(JSON_SEEDS),
                                peers = peers,
                                addedDate = jsonObject.optString(JSON_ADDED_DATE),
                                voiceOver = jsonObject.optString(JSON_VOICE_OVER),
                                forumId = jsonObject.optInt("forumId", 0),
                                forumName = jsonObject.optString("forumName"),
                                magnetUrl = magnet,
                                tracker = jsonObject.optString("tracker"),
                                releaseYear = jsonObject.optInt("releaseYear", 0),
                                videoFormat = jsonObject.optString("videoFormat"),
                                indexedQuality = jsonObject.optInt("indexedQuality", 0),
                                searchQuery = jsonObject.optString("searchQuery"),
                                releaseId = jsonObject.optString("releaseId"),
                                genres = jsonObject.optString("genres"),
                                episode = LibraryEpisode(season, episode).takeIf { season >= 0 && episode >= 0 },
                                source = TorrentSource.entries.firstOrNull { it.name == jsonObject.optString("source") }
                                    ?: TorrentSource.RU_TRACKER
                            )
                        )
                    }
                }
                i++
            }
            if (strict && !partial && items.size != array.length()) throw IOException("Неполная запись медиатеки")
            items
        } catch (error: JSONException) {
            throw IOException("Не удалось прочитать индекс медиатеки", error)
        }
    }

}
