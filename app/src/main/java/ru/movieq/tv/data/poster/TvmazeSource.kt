package ru.movieq.tv.data.poster

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import ru.movieq.tv.domain.poster.PosterCandidate
import ru.movieq.tv.domain.poster.PosterMatcher
import ru.movieq.tv.domain.poster.PosterQuery

/** Free public TVmaze API. Only poster artwork is used. */
internal object TvmazeSource {
    val imageHosts = setOf("static.tvmaze.com")

    fun request(title: String): Request = Request.Builder()
        .url("https://api.tvmaze.com/search/shows".toHttpUrl().newBuilder()
            .addQueryParameter("q", title).build())
        .header("Accept", "application/json")
        .header("User-Agent", "movieQ Android TV")
        .build()

    fun match(rows: JSONArray, query: PosterQuery): PosterCandidate? {
        val titles = query.titles.map(PosterQuery::normalize)
        val candidates = (0 until minOf(rows.length(), 100)).mapNotNull { index ->
            val show = rows.optJSONObject(index)?.optJSONObject("show") ?: return@mapNotNull null
            val id = show.optInt("id")
            val title = show.optString("name")
            if (id <= 0 || PosterQuery.normalize(title) !in titles) return@mapNotNull null
            val premiere = show.optString("premiered").take(4).toIntOrNull()
            val end = show.optString("ended").take(4).toIntOrNull()
            val releaseYear = query.year
            if (releaseYear != null) {
                if (premiere == null || releaseYear < premiere - 1) return@mapNotNull null
                val latest = end ?: premiere.takeIf { show.optString("status") == "Ended" }
                if (latest != null && releaseYear > latest + 1) return@mapNotNull null
            }
            val image = show.optJSONObject("image")?.optString("medium")?.toHttpUrlOrNull()
                ?.takeIf { it.isHttps && it.port == 443 && it.host in imageHosts &&
                    it.username.isEmpty() && it.password.isEmpty() }
            // Include matching shows without an image so they still count in disambiguation.
            PosterCandidate("tvmaze:$id", listOf(title), premiere, true, image?.toString().orEmpty())
        }
        return PosterMatcher.select(query, candidates)?.takeIf { it.url.isNotEmpty() }
    }
}
