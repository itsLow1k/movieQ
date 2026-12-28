package ru.movieq.tv.data.settings

import org.json.JSONArray
import org.json.JSONObject
import ru.movieq.tv.config.JacRedServers

/** Credentials belong to the complete normalized base URL, including port and path. */
data class JacRedServerProfile(val url: String, val apiKey: String = "") {
    override fun toString() = "JacRedServerProfile(••••)"
    val needsSaving get() = url !in JacRedServers.publicUrls || apiKey.isNotEmpty()
    fun normalized(): JacRedServerProfile {
        require(RuTrackerInteraction.isValidApiKey(apiKey)) { "Недопустимый API-ключ" }
        return copy(url = requireNotNull(RuTrackerInteraction.normalizeApiUrl(url)) { "Некорректный адрес" }, apiKey = apiKey.trim())
    }

    companion object {
        const val MAX_SAVED = 12

        fun upsert(saved: List<JacRedServerProfile>, profile: JacRedServerProfile): List<JacRedServerProfile> {
            val normalized = profile.normalized()
            return (if (normalized.needsSaving) listOf(normalized) else emptyList()) +
                saved.filter { it.url != normalized.url && it.needsSaving }
        }

        internal fun decodeStored(value: String): List<JacRedServerProfile> {
            if (value.isEmpty()) return emptyList()
            val input = org.json.JSONTokener(value)
            val array = JSONArray(input)
            require(input.nextClean() == '\u0000' && array.length() <= MAX_SAVED)
            val profiles = List(array.length()) { index ->
                val row = array.getJSONObject(index)
                require(row.opt("url") is String && (!row.has("apiKey") || row.opt("apiKey") is String))
                JacRedServerProfile(row.getString("url"), row.optString("apiKey")).normalized()
            }
            require(profiles.distinctBy { it.url }.size == profiles.size)
            return profiles
        }

        fun decode(value: String): List<JacRedServerProfile> =
            runCatching { decodeStored(value) }.getOrDefault(emptyList())

        fun encode(profiles: List<JacRedServerProfile>): String {
            require(profiles.size <= MAX_SAVED) { "Можно сохранить до $MAX_SAVED серверов" }
            return JSONArray().apply {
                profiles.map { it.normalized() }.distinctBy { it.url }.forEach {
                    put(JSONObject().put("url", it.url).put("apiKey", it.apiKey))
                }
            }.toString()
        }

        fun choices(saved: List<JacRedServerProfile>, current: RuTrackerInteraction, hidden: Set<String> = emptySet()): List<JacRedServerProfile> {
            val active = runCatching { JacRedServerProfile(current.jacRedUrl, current.jacRedApiKey).normalized() }.getOrNull()
            return (listOfNotNull(active) + saved + JacRedServers.publicUrls.map { JacRedServerProfile(it) })
                .distinctBy { it.url }.filterNot { it.url in hidden }
        }
    }
}
