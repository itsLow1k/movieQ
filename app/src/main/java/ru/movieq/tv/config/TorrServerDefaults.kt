package ru.movieq.tv.config

import ru.movieq.tv.data.settings.TorrServerAddMode

object TorrServerDefaults {
    const val URL: String = "http://127.0.0.1:8090"
    const val CONNECT_TIMEOUT_MS: Long = 10_000L
    const val READ_TIMEOUT_MS: Long = 20_000L
    const val ADD_TIMEOUT_MS: Long = 60_000L
    const val EXTERNAL_PACKAGE: String = "ru.yourok.torrserve"
    const val SILO_PACKAGE: String = "ru.yourok.torrserve.silo"
    const val ADD_MODE: String = TorrServerAddMode.TORRENT_THEN_MAGNET

    const val MIN_TIMEOUT_MS: Long = 1_000L
    const val MAX_TIMEOUT_MS: Long = 180_000L

    fun normalizeUrl(raw: String?): String {
        val url = raw.orEmpty().trim().ifEmpty { URL }
        val qualified = if (url.startsWith("http://", true) || url.startsWith("https://", true)) url else "http://$url"
        // A URL copied from the web UI can contain its route or page parameters.
        val base = qualified.substringBefore('#').substringBefore('?')
        return if (base.endsWith("://")) base else base.trimEnd('/')
    }

    fun playbackPackages(preferred: String): List<String> = listOf(preferred, EXTERNAL_PACKAGE, SILO_PACKAGE).distinct()
}
