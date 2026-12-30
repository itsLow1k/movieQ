package ru.movieq.tv.data.poster

import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterQuery
import ru.movieq.tv.domain.poster.posterDigest

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException

interface PosterLoader {
    val settings: StateFlow<PosterSettings>
    suspend fun load(item: TorrentItem, settings: PosterSettings): Bitmap?
}

class PosterServices private constructor(context: Context) : PosterLoader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val store = PosterSettingsStore(context, scope)
    override val settings = store.state
    private val bitmaps = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val api = PosterApiClient(kinopoisk = KinopoiskCatalog(
        PosterCache(File(context.cacheDir, "poster-metadata-v1"), memoryLimit = 128 * 1024, diskLimit = 1024 * 1024, maxEntries = 256),
        KinopoiskBudget(File(context.filesDir, "poster-quota-v1"))),
        imageCache = PosterCache(File(context.cacheDir, "poster-images-v1"), memoryLimit = 256 * 1024, diskLimit = 4 * 1024 * 1024),
        metadataCache = PosterCache(File(context.cacheDir, "title-details-v1"), memoryLimit = 128 * 1024, diskLimit = 1024 * 1024),
        compactImage = PosterImageCodec::compact)
    private val repository = PosterRepository(scope, PosterCache(File(context.cacheDir, "posters-v1"),
        legacyTransform = PosterImageCodec::compact), api::fetch)
    private val tvmaze = PosterRepository(scope, PosterCache(File(context.cacheDir, "tvmaze-posters-v1"),
        memoryLimit = 128 * 1024, diskLimit = 1024 * 1024), { query, _ -> api.fetchTvmaze(query) })
    val problem = repository.problem
    internal val hdRezkaLoader = HdRezkaPosterLoader(
        PosterCache(File(context.cacheDir, "hdrezka-catalog-v1"), memoryLimit = 256 * 1024), scope = scope
    )
    private val hdRezkaPosters = PosterCache(File(context.cacheDir, "hdrezka-posters-v1"),
        memoryLimit = 256 * 1024, diskLimit = 6 * 1024 * 1024)

    internal suspend fun rememberCatalogPoster(path: String, image: Bitmap) = withContext(Dispatchers.IO) {
        try {
            hdRezkaPosters.put(posterDigest(path), PosterImageCodec.compactBitmap(image), 90 * 86_400_000L)
        } catch (_: IOException) {
            // Thumbnail storage is optional. The catalog can still show the original.
        }
    }

    // History only reuses artwork seen in the original catalog or search results.
    internal val home = object : PosterLoader {
        override val settings = this@PosterServices.settings
        override suspend fun load(item: TorrentItem, settings: PosterSettings): Bitmap? = withContext(Dispatchers.IO) {
            if (!settings.isEnabled) return@withContext null
            val bytes = if (item.source == TorrentSource.HD_REZKA) {
                val path = item.url.toHttpUrlOrNull()?.encodedPath ?: return@withContext null
                hdRezkaPosters.get(posterDigest(path))?.bytes
            } else {
                val query = PosterQuery.from(item) ?: return@withContext null
                loadArtwork(query, settings, cachedOnly = true)
            }
            try { bytes?.let(::decode) } catch (_: IOException) { null }
        }
    }

    override suspend fun load(item: TorrentItem, settings: PosterSettings): Bitmap? = withContext(Dispatchers.IO) {
        val query = PosterQuery.from(item) ?: return@withContext null
        val bytes = loadArtwork(query, settings) ?: return@withContext null
        try { decode(bytes) } catch (_: IOException) { null }
    }

    private suspend fun loadArtwork(query: PosterQuery, settings: PosterSettings, cachedOnly: Boolean = false): ByteArray? {
        val primary = repository.load(query, settings, cachedOnly)
        if (primary != null || !settings.isEnabled || settings.provider != PosterProvider.CINEMETA || !query.series) return primary
        return tvmaze.load(query, settings, cachedOnly)
    }

    internal suspend fun details(item: TorrentItem, settings: PosterSettings): ru.movieq.tv.domain.model.TitleDetails {
        val original = ru.movieq.tv.domain.model.TitleDetails.from(item)
        if (!settings.isEnabled || !settings.isConfigured || original.name.isBlank()) return original
        val query = PosterQuery.from(item) ?: return original
        repository.load(query, settings)
        val match = api.details(query, settings) ?: return original
        return original.copy(year = original.year ?: match.year, description = match.description, genres = match.genres,
            rating = match.rating.takeIf { it.toDoubleOrNull()?.let { n -> n > 0 && n <= 10 } == true }
                ?.let { "${settings.provider.label.substringBefore(" · ")}  $it" }.orEmpty(),
            trailer = ru.movieq.tv.domain.model.TitleDetails.trailerUrl(match.trailer))
    }

    private fun decode(bytes: ByteArray): Bitmap {
        val key = posterDigest(bytes)
        // Serializing the small decode also shares the Bitmap between duplicate rows.
        synchronized(bitmaps) {
            bitmaps.get(key)?.let { return it }
            val bitmap = PosterImageCodec.decode(bytes)
            bitmaps.put(key, bitmap)
            return bitmap
        }
    }

    companion object {
        @Volatile private var instance: PosterServices? = null
        fun get(context: Context): PosterServices = instance ?: synchronized(this) {
            instance ?: PosterServices(context.applicationContext).also { instance = it }
        }
    }
}
