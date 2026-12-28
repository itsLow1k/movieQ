package ru.movieq.tv.data.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class SourceSearchMode(val label: String) {
    HTML("RuTracker"), JACRED("JacRed"), HD_REZKA("HDRezka"), RUTOR("Rutor")
}

data class RuTrackerInteraction(
    val mode: SourceSearchMode = SourceSearchMode.HTML,
    val jacRedUrl: String = ru.movieq.tv.config.JacRedServers.DEFAULT_URL,
    val jacRedApiKey: String = ""
) {
    override fun toString() = "RuTrackerInteraction($mode)"

    fun withJacRedServer(input: String): RuTrackerInteraction {
        val normalized = if (input.isBlank()) "" else requireNotNull(normalizeApiUrl(input))
        val sameServer = normalized == normalizeApiUrl(jacRedUrl).orEmpty()
        return copy(jacRedUrl = normalized, jacRedApiKey = if (sameServer) jacRedApiKey else "")
    }

    companion object {
        fun isValidApiKey(value: String): Boolean = value.length <= 4096 && value.all { it.code in 32..126 }
        fun readMode(value: String?): SourceSearchMode = SourceSearchMode.entries.firstOrNull { it.name == value } ?: SourceSearchMode.HTML

        fun normalizeApiUrl(input: String): String? {
            var address = input.trim { it.isWhitespace() || it in "\"'“”«»<>" }
            // Accept a copied Markdown link as well as the address shown by a browser.
            address = Regex("^\\[[^\\]\\r\\n]*]\\(([^\\s()]+)\\)$").matchEntire(address)
                ?.groupValues?.get(1) ?: address
            if (address.isBlank()) return null
            if (!address.contains("://")) address = "https://$address"
            val url = address.toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            // Query strings and fragments belong to the copied page, not the API base URL.
            return url.newBuilder().query(null).fragment(null).build().toString().trimEnd('/')
        }
    }
}
