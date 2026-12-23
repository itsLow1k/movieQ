package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.poster.PosterQuery
import ru.movieq.tv.domain.poster.PosterCandidate
import ru.movieq.tv.domain.poster.PosterMatcher

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import ru.movieq.tv.data.network.ExternalNetwork
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class PosterHttpException(val code: Int, val retrySeconds: Long?) : IOException("Poster HTTP $code")

/** Separate client: no RuTracker session, API credentials in headers, no credential redirects. */
internal class PosterApiClient(httpClient: OkHttpClient? = null,
    private val kinopoisk: KinopoiskCatalog? = null,
    private val imageCache: PosterCache? = null,
    private val compactImage: (ByteArray) -> ByteArray = { it },
    private val metadataCache: PosterCache? = null) {
    private val http = ExternalNetwork.calls(httpClient) {
        followRedirects(false).followSslRedirects(false)
        connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
    }
    private val searchThrottle = SearchThrottle(350)
    private val tvmazeThrottle = SearchThrottle(550)
    private val imageMutex = Mutex()

    private fun matchKey(query: PosterQuery, settings: PosterSettings) =
        ru.movieq.tv.domain.poster.posterDigest("$query|${settings.provider}|${settings.credential}")

    internal suspend fun details(query: PosterQuery, settings: PosterSettings): PosterCandidate? {
        val bytes = metadataCache?.get(matchKey(query, settings))?.bytes ?: return null
        return try {
            val row = JSONObject(bytes.toString(Charsets.UTF_8))
            PosterCandidate(row.getString("id"), query.titles, row.optInt("year").takeIf { it > 0 },
                query.series, "", row.optString("description"), row.optString("genres"),
                row.optString("rating"), row.optString("trailer"))
        } catch (_: org.json.JSONException) { null }
    }

    private suspend fun artwork(query: PosterQuery, settings: PosterSettings, match: PosterCandidate,
        hosts: Set<String> = IMAGE_HOSTS): ByteArray? {
        if (match.series == query.series && (query.year == null || query.year == match.year)) {
            val metadata = JSONObject().put("id", match.id).put("year", match.year)
                .put("description", match.description).put("genres", match.genres).put("rating", match.rating)
                .put("trailer", ru.movieq.tv.domain.model.TitleDetails.trailerUrl(match.trailer))
            metadataCache?.put(matchKey(query, settings), metadata.toString().toByteArray(), 30 * 86_400_000L)
        }
        return if (match.url.isBlank()) null else image(match.url, hosts)
    }

    suspend fun fetch(query: PosterQuery, settings: PosterSettings): ByteArray? {
        if (!settings.isEnabled || !settings.isConfigured) return null
        if (settings.provider == PosterProvider.CINEMETA) return fetchCinemeta(query, settings)
        if (settings.provider == PosterProvider.KINOPOISK) {
            suspend fun search(title: String): List<PosterCandidate> {
                searchThrottle.awaitSlot()
                val request = Request.Builder().url("https://kinopoiskapiunofficial.tech/api/v2.1/films/search-by-keyword".toHttpUrl().newBuilder()
                    .addQueryParameter("keyword", title).addQueryParameter("page", "1").build())
                    .header("X-API-KEY", settings.credential).header("Accept", "application/json").build()
                return parse(json(request), PosterProvider.KINOPOISK)
            }
            val candidate = if (kinopoisk != null) kinopoisk.find(query, settings.credential, ::search)
                else PosterMatcher.select(query, search(query.titles.first()))
            return candidate?.let { artwork(query, settings, it) }
        }
        for (title in query.titles) {
            // At most ~3 search requests/second, including parallel visible rows.
            searchThrottle.awaitSlot()
            val request = when (settings.provider) {
                PosterProvider.OFF, PosterProvider.CINEMETA, PosterProvider.KINOPOISK -> return null
                PosterProvider.TMDB -> Request.Builder().url("https://api.themoviedb.org/3/search/multi".toHttpUrl().newBuilder()
                    .addQueryParameter("query", title).addQueryParameter("language", "ru-RU")
                    .addQueryParameter("include_adult", "false").build())
                    .header("Authorization", "Bearer ${settings.credential}")
            }.header("Accept", "application/json").build()
            val root = json(request)
            val candidates = parse(root, settings.provider)
            val candidate = PosterMatcher.select(query, candidates) ?: continue
            // Images never receive API headers, including on provider-owned image hosts.
            return artwork(query, settings, candidate)
        }
        return null
    }

    private suspend fun fetchCinemeta(query: PosterQuery, settings: PosterSettings): ByteArray? {
        // Try an explicit original title first, retaining the Russian variant as a fallback.
        val titles = query.titles.sortedByDescending { title -> title.any { it in 'A'..'Z' || it in 'a'..'z' } }
        val types = if (query.series) listOf("series", "movie") else listOf("movie", "series")
        for (title in titles) for (type in types) {
            searchThrottle.awaitSlot()
            val candidates = CinemetaSource.parse(json(CinemetaSource.request(title, type), CinemetaSource.apiHosts), type)
            val candidate = PosterMatcher.select(query, candidates) ?: continue
            return artwork(query, settings, candidate, CinemetaSource.imageHosts)
        }
        return null
    }

    suspend fun fetchTvmaze(query: PosterQuery): ByteArray? {
        if (!query.series) return null
        val titles = query.titles.sortedByDescending { title -> title.any { it in 'A'..'Z' || it in 'a'..'z' } }
        for (title in titles) {
            tvmazeThrottle.awaitSlot()
            val body = read(TvmazeSource.request(title), MAX_JSON)
            val rows = try {
                JSONArray(body.toString(Charsets.UTF_8))
            } catch (_: JSONException) {
                throw IOException("Invalid TVmaze results")
            }
            val candidate = TvmazeSource.match(rows, query) ?: continue
            image(candidate.url, TvmazeSource.imageHosts)?.let { return it }
        }
        return null
    }

    private class SearchThrottle(private val intervalMillis: Long) {
        private val mutex = Mutex()
        private var lastRequestNanos = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(intervalMillis)

        suspend fun awaitSlot() = mutex.withLock {
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastRequestNanos)
            if (elapsed < intervalMillis) delay(intervalMillis - elapsed)
            lastRequestNanos = System.nanoTime()
        }
    }

    private suspend fun json(request: Request, redirectHosts: Set<String> = emptySet()): JSONObject = try {
        JSONObject(read(request, MAX_JSON, redirectHosts).toString(Charsets.UTF_8))
    } catch (_: org.json.JSONException) { throw IOException("Invalid poster metadata") }

    private suspend fun image(url: String, redirectHosts: Set<String> = IMAGE_HOSTS): ByteArray? = imageMutex.withLock {
        val key = ru.movieq.tv.domain.poster.posterDigest("poster-url-v1|$url")
        imageCache?.get(key)?.let { return@withLock it.bytes }
        val bytes = try {
            compactImage(read(Request.Builder().url(url).build(), MAX_IMAGE, redirectHosts))
        } catch (error: PosterHttpException) {
            // A missing artwork must not put every other film into a service-wide cooldown.
            if (error.code == 404 || error.code == 410) null else throw error
        }
        imageCache?.put(key, bytes, if (bytes == null) 86_400_000 else 90 * 86_400_000L)
        bytes
    }

    private suspend fun read(request: Request, maximum: Int, redirectHosts: Set<String> = emptySet(), redirects: Int = 0): ByteArray {
        var next: okhttp3.HttpUrl? = null
        val bytes = http.newCall(request).readCancellable { response ->
            if (response.code in listOf(301, 302, 303, 307, 308) && redirectHosts.isNotEmpty()) {
                val location = response.header("Location")?.let(request.url::resolve)
                if (redirects >= 2 || location == null || !location.isHttps || location.port != 443 ||
                    location.host !in redirectHosts || location.username.isNotEmpty() || location.password.isNotEmpty())
                    throw IOException("Unsafe poster redirect")
                next = location
                return@readCancellable byteArrayOf()
            }
            if (!response.isSuccessful) throw PosterHttpException(response.code, response.header("Retry-After")?.toLongOrNull())
            response.body.readLimitedBytes(maximum) { IOException("Poster response too large") }
        }
        // Metadata credentials never follow redirects. Artwork and keyless Cinemeta
        // may follow a bounded HTTPS redirect within their explicit host allowlist.
        // Build a fresh request, never forwarding API credentials or cookies.
        return next?.let { read(Request.Builder().url(it).header("Accept", request.header("Accept") ?: "*/*").build(), maximum, redirectHosts, redirects + 1) } ?: bytes
    }

    internal fun parse(root: JSONObject, provider: PosterProvider): List<PosterCandidate> {
        val rows = if (provider == PosterProvider.TMDB) root.optJSONArray("results")
            else root.optJSONArray("films") ?: root.optJSONArray("items")
        if (rows == null) throw IOException("Missing poster results")
        return (0 until minOf(rows.length(), 100)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            fun text(name: String) = if (row.isNull(name)) "" else row.optString(name)
            val tmdb = provider == PosterProvider.TMDB
            val type = text(if (tmdb) "media_type" else "type")
            if (tmdb && type !in listOf("movie", "tv")) return@mapNotNull null
            val path = text("poster_path")
            val description = text(if (tmdb) "overview" else "description").take(1600)
            val url = if (tmdb && path.isEmpty()) "" else if (tmdb) {
                if (!Regex("/[A-Za-z0-9_.-]+\\.(?:jpg|png|webp)").matches(path)) return@mapNotNull null
                "https://image.tmdb.org/t/p/w185$path"
            } else text("posterUrlPreview").ifBlank { text("posterUrl") }
            if (!tmdb && url.substringBefore('?').endsWith("/no-poster.png")) return@mapNotNull null
            val safe = url.toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.port == 443 &&
                    it.host in IMAGE_HOSTS
            }
            if (safe == null && (url.isNotEmpty() || description.isBlank())) return@mapNotNull null
            val names = (if (tmdb) listOf("title", "original_title", "name", "original_name")
                else listOf("nameRu", "nameEn", "nameOriginal")).map(::text).filter { it.isNotBlank() && it.length <= 180 }
            if (names.isEmpty()) return@mapNotNull null
            val year = if (tmdb) text(if (type == "tv") "first_air_date" else "release_date").take(4).toIntOrNull()
                else text("year").take(4).toIntOrNull()
            val id = if (tmdb) text("id") else text("filmId").ifBlank { text("kinopoiskId") }
            if (id.isBlank() || id.length > 100 || safe.toString().length > 2048) return@mapNotNull null
            PosterCandidate("$type:$id", names, year, type in listOf("tv", "TV_SERIES", "MINI_SERIES", "TV_SHOW"), safe?.toString().orEmpty(),
                description, row.optJSONArray("genres")?.let { genres ->
                    (0 until minOf(6, genres.length())).mapNotNull { genres.optJSONObject(it)?.optString("genre") }
                        .joinToString(", ").take(120)
                }.orEmpty(), text(if (tmdb) "vote_average" else "rating").take(8), text("trailer").take(128))
        }
    }

    companion object {
        const val MAX_JSON = 1024 * 1024
        const val MAX_IMAGE = 2 * 1024 * 1024
        private val IMAGE_HOSTS = setOf("image.tmdb.org", "kinopoiskapiunofficial.tech", "www.kinopoisk.ru", "kinopoisk.ru", "st.kp.yandex.net", "avatars.mds.yandex.net")
    }
}
