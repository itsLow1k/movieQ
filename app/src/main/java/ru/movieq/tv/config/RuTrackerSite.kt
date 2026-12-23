package ru.movieq.tv.config

import java.net.IDN
import java.util.Locale

class RuTrackerSite private constructor(val host: String) {
    val origin = "https://$host"
    val forumUrl = "$origin/forum/"
    val loginUrl = "${forumUrl}login.php"
    val indexUrl = "${forumUrl}index.php"
    val searchUrlPrefix = "${forumUrl}tracker.php?nm="
    val downloadUrlPrefix = "${forumUrl}dl.php?t="
    val topicUrlPrefix = "${forumUrl}viewtopic.php?t="

    companion object {
        val DEFAULT = RuTrackerSite("rutracker.net")
        // Existing credentials and saved topic URLs still belong to this origin.
        val LEGACY = RuTrackerSite("rutracker.org")
        private val domain = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?")

        fun fromInput(input: String): RuTrackerSite? {
            if (input.isBlank()) return DEFAULT
            val host = input.trim().lowercase(Locale.ROOT).removePrefix("https://").removeSuffix("/").removeSuffix(".")
            val ascii = runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
            if (ascii.length > 253 || !domain.matches(ascii)) return null
            return when (ascii) {
                DEFAULT.host -> DEFAULT
                LEGACY.host -> LEGACY
                else -> RuTrackerSite(ascii)
            }
        }
    }
}
