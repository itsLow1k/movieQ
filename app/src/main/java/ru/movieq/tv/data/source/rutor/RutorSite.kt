package ru.movieq.tv.data.source.rutor

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object RutorSite {
    val mirrors = listOf("https://rutor.info", "https://rutor.is")
    private val detailsPath = Regex("^/torrent/([1-9][0-9]*)(?:/.*)?$")
    private val filePath = Regex("^/download/[1-9][0-9]*/?$")
    private val fileOrigin = "https://d.rutor.info/".toHttpUrlOrNull()!!

    fun origin(input: String): HttpUrl? {
        val trimmed = input.trim()
        val url = (if ("://" in trimmed) trimmed else "https://$trimmed").toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.newBuilder().encodedPath("/").query(null).fragment(null).build()
    }

    fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
        first.scheme == second.scheme && first.host == second.host && first.port == second.port &&
            second.username.isEmpty() && second.password.isEmpty()

    fun releaseId(url: String): String? =
        url.toHttpUrlOrNull()?.let { detailsPath.matchEntire(it.encodedPath)?.groupValues?.get(1) }

    fun allowsDownload(mirror: HttpUrl, url: HttpUrl): Boolean =
        filePath.matches(url.encodedPath) && (sameOrigin(mirror, url) || sameOrigin(fileOrigin, url))
}
