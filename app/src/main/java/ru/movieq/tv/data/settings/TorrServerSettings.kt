package ru.movieq.tv.data.settings

import ru.movieq.tv.config.TorrServerDefaults

object TorrServerAddMode {
    const val TORRENT_THEN_MAGNET: String = "torrent_then_magnet"
    const val TORRENT_ONLY: String = "torrent_only"
    const val MAGNET_ONLY: String = "magnet_only"
}

data class TorrServerSettings(
    val url: String = TorrServerDefaults.URL,
    val connectTimeoutMs: Long = TorrServerDefaults.CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Long = TorrServerDefaults.READ_TIMEOUT_MS,
    val addTimeoutMs: Long = TorrServerDefaults.ADD_TIMEOUT_MS,
    val addMode: String = TorrServerDefaults.ADD_MODE,
    val externalPackage: String = TorrServerDefaults.EXTERNAL_PACKAGE
) {
    fun normalized(normalizeUrl: (String?) -> String = { it.orEmpty() }): TorrServerSettings = copy(
        url = normalizeUrl(url),
        connectTimeoutMs = connectTimeoutMs.coerceIn(TorrServerDefaults.MIN_TIMEOUT_MS, TorrServerDefaults.MAX_TIMEOUT_MS),
        readTimeoutMs = readTimeoutMs.coerceIn(TorrServerDefaults.MIN_TIMEOUT_MS, TorrServerDefaults.MAX_TIMEOUT_MS),
        addTimeoutMs = addTimeoutMs.coerceIn(TorrServerDefaults.MIN_TIMEOUT_MS, TorrServerDefaults.MAX_TIMEOUT_MS),
        addMode = when (addMode) {
            TorrServerAddMode.TORRENT_THEN_MAGNET, TorrServerAddMode.TORRENT_ONLY, TorrServerAddMode.MAGNET_ONLY -> addMode
            else -> TorrServerDefaults.ADD_MODE
        },
        externalPackage = externalPackage.trim().ifEmpty { TorrServerDefaults.EXTERNAL_PACKAGE }
    )
}
