package ru.movieq.tv.data.source.rutracker

import java.net.URI

/** Hidden HTML inspection needs no optional layout scripts from this asset host. */
internal object RuTrackerResourcePolicy {
    const val STATIC_HOST = "static.rutracker.cc"

    fun isOptionalStaticAsset(url: String): Boolean =
        runCatching { URI(url).host.equals(STATIC_HOST, ignoreCase = true) }.getOrDefault(false)
}
