package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterCandidate

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/** Public Stremio catalogs. No account, API key, or tracker cookies are involved. */
internal object CinemetaSource {
    val apiHosts = setOf("v3-cinemeta.strem.io", "cinemeta-catalogs.strem.io")
    val imageHosts = setOf("images.metahub.space", "image.tmdb.org", "m.media-amazon.com")

    fun request(title: String, type: String): Request = Request.Builder()
        .url("https://v3-cinemeta.strem.io/catalog/$type/top/".toHttpUrl().newBuilder()
            .addPathSegment("search=$title.json").build())
        .header("Accept", "application/json").build()

    fun parse(root: JSONObject, type: String): List<PosterCandidate> {
        val rows = root.optJSONArray("metas") ?: throw IOException("Missing Cinemeta results")
        return (0 until minOf(rows.length(), 100)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            fun text(name: String) = if (row.isNull(name)) "" else row.optString(name)
            val id = text("id")
            if (!Regex("tt[0-9]{5,12}").matches(id) || text("type") != type) return@mapNotNull null
            val poster = text("poster").toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.host in imageHosts && it.port == 443 && it.username.isEmpty() && it.password.isEmpty()
            }
            if (poster == null && (text("poster").isNotEmpty() || text("description").isBlank())) return@mapNotNull null
            val names = listOf("name", "original_name", "originalTitle").map(::text).filter(String::isNotBlank)
            if (names.isEmpty()) return@mapNotNull null
            val year = text("releaseInfo").take(4).toIntOrNull()?.takeIf { it in 1880..2099 }
            PosterCandidate("$type:$id", names, year, type == "series", poster?.toString().orEmpty(),
                text("description").take(1600), row.optJSONArray("genres")?.let { genres ->
                    (0 until minOf(6, genres.length())).joinToString(", ") { genres.optString(it) }.take(120)
                }.orEmpty(), text("imdbRating").take(8),
                row.optJSONArray("trailers")?.optJSONObject(0)?.optString("source")
                    ?.let { "https://youtu.be/$it" }.orEmpty())
        }.distinctBy { it.id }
    }
}
