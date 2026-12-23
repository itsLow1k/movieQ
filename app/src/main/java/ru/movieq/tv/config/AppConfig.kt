package ru.movieq.tv.config

object AppConfig {
    const val DEFAULT_TORR_SERVER_URL = TorrServerDefaults.URL

    const val MAX_SAFE_REDIRECTS: Int = 3
    const val MAX_TORRENT_SIZE_BYTES: Int = 16 * 1024 * 1024
    const val MAX_TOPIC_HTML_SIZE_BYTES: Int = 2 * 1024 * 1024
    const val EXIT_CONFIRM_WINDOW_MS: Long = 2000L
}
