package ru.movieq.tv.data

import ru.movieq.tv.data.settings.SearchSettings
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.jacred.JacRedClient
import ru.movieq.tv.data.source.rutor.withRutorFallback
import ru.movieq.tv.domain.model.TorrentItem

internal data class ApiSearchResult(val items: List<TorrentItem>, val warning: String? = null)

class SearchRepository(private val preferences: AppPreferences) {
    val selectedSource: SourceSearchMode get() = preferences.selectedSource
    internal fun migrateJacRed() = preferences.migrateJacRed()
    fun selectSource(source: SourceSearchMode) = preferences.saveSelectedSource(source)

    internal suspend fun searchApi(source: SourceSearchMode, query: String, origin: String, maxPages: Int): ApiSearchResult =
        when (source) {
            SourceSearchMode.JACRED -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { preferences.ruTrackerInteraction }.let {
                val result = JacRedClient(it.jacRedUrl, it.jacRedApiKey).searchWithDiagnostics(query)
                ApiSearchResult(result.items, result.skippedMagnets.takeIf { count -> count > 0 }?.let { count ->
                    "Пропущено раздач без поддерживаемой magnet-ссылки — $count"
                })
            }
            SourceSearchMode.RUTOR -> withRutorFallback(origin, preferences.rutorOrigins) {
                it.search(query, maxPages)
            }.let { response ->
                val result = response.value
                val warning = listOfNotNull(
                    response.fallbackHost?.let { "Поиск через $it" },
                    "Неполная выдача: не удалось загрузить следующую страницу".takeIf { result.partial }
                ).joinToString(" · ").ifEmpty { null }
                ApiSearchResult(result.items, warning)
            }
            SourceSearchMode.HTML -> error("HTML search requires a WebView")
            SourceSearchMode.HD_REZKA -> error("HDRezka opens its own search page")
        }

    suspend fun getSettingsAsync(): SearchSettings = preferences.getSearchSettingsAsync()

    suspend fun saveSettingsAsync(settings: SearchSettings) {
        preferences.saveSearchSettingsAsync(settings)
    }

    suspend fun getHistoryAsync(): List<String> = preferences.getSearchHistoryAsync()

    suspend fun getLaunchedTorrentsAsync(): List<TorrentItem> = preferences.getLaunchedTorrentsAsync()
    internal suspend fun getLibrary() = preferences.getLibrary()
    internal suspend fun toggleTorrentFavoriteAsync(item: TorrentItem) = preferences.toggleTorrentFavoriteAsync(item)
    suspend fun removeTorrentAsync(item: TorrentItem) = preferences.removeTorrentAsync(item)

    suspend fun getSavedTorrentAsync(item: TorrentItem): SavedTorrent? = preferences.getSavedTorrentAsync(item)

    suspend fun savePreparedTorrentAsync(item: TorrentItem, content: SavedTorrent, status: WatchStatus? = null) =
        preferences.savePreparedTorrentAsync(item, content, status)

    suspend fun saveQueryAsync(query: String?) {
        preferences.saveSearchQueryAsync(query)
    }

    suspend fun clearHistoryAsync(query: String? = null) {
        preferences.clearSearchHistoryAsync(query)
    }

}
