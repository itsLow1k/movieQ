package ru.movieq.tv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.movieq.tv.config.SearchDefaults
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import java.io.File

internal val RECENT_TORRENT_LIMIT_KEY = intPreferencesKey("search_max_launched_items")

/** Keeps the recent/favorite index and on-disk torrent payloads in sync. */
internal class TorrentLibraryStore(
    private val dataStore: DataStore<Preferences>,
    payloadDirectory: File,
    private val legacyTorrentCache: File
) {
    private val torrentHistory = TorrentHistoryStore(payloadDirectory)

    private var needsReconciliation = true
    private var legacyCacheChecked = false

    suspend fun clearSearchHistory() {
        torrentHistoryMutex.withLock { dataStore.edit { clearSearchHistory(it) } }
    }

    private fun clearSearchHistory(prefs: MutablePreferences) {
        prefs.remove(PREF_SEARCH_HISTORY)
        for (key in listOf(PREF_LAUNCHED_TORRENTS, PREF_FAVORITE_TORRENTS)) {
            val items = TorrentLibraryCodec.decode(prefs[key].orEmpty(), Int.MAX_VALUE)
            if (items.any { it.searchQuery.isNotEmpty() }) {
                prefs[key] = TorrentLibraryCodec.encode(items.map { it.copy(searchQuery = "") })
            }
        }
    }

    private val Preferences.historyEnabled get() = this[PREF_SEARCH_HISTORY_ENABLED] ?: SearchDefaults.HISTORY_ENABLED

    private fun TorrentItem.forStorage(prefs: Preferences): TorrentItem =
        if (prefs.historyEnabled) this else copy(searchQuery = "")

    suspend fun updateRecentLimit(maxItems: Int, updateSettings: (MutablePreferences) -> Unit) =
        torrentHistoryMutex.withLock {
            dataStore.edit { prefs ->
                updateSettings(prefs)
                if (!prefs.historyEnabled) clearSearchHistory(prefs)
                val retained = libraryItems(prefs, PREF_LAUNCHED_TORRENTS).take(maxItems)
                prefs[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(retained)
            }
            reconcilePayloads()
        }

    suspend fun getLaunchedTorrentsAsync(): List<TorrentItem> = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val items = recentItems(prefs)
        // Persist a trimmed legacy index so an increased limit cannot restore evicted rows.
        val encoded = TorrentLibraryCodec.encode(items)
        if (prefs[PREF_LAUNCHED_TORRENTS].orEmpty().ifEmpty { "[]" } != encoded) {
            needsReconciliation = true
            dataStore.edit { it[PREF_LAUNCHED_TORRENTS] = encoded }
        }
        if (needsReconciliation) reconcilePayloads()
        if (!legacyCacheChecked) {
            legacyTorrentCache.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            legacyCacheChecked = true
        }
        items
    }

    suspend fun getSavedTorrentFileAsync(item: TorrentItem): File? = torrentHistoryMutex.withLock {
        if (retainedTorrentItems().none { torrentHistory.key(it) == torrentHistory.key(item) }) null
        else torrentHistory.torrentFile(item)
    }

    suspend fun getSavedTorrentAsync(item: TorrentItem): SavedTorrent? = torrentHistoryMutex.withLock {
        val retained = retainedTorrentItems()
        if (retained.none { torrentHistory.key(it) == torrentHistory.key(item) }) null else torrentHistory.read(item)
    }

    suspend fun savePreparedTorrentAsync(item: TorrentItem, content: SavedTorrent) = torrentHistoryMutex.withLock {
        saveRecent(item, content)
    }

    suspend fun recordOnlinePlayback(item: TorrentItem) = torrentHistoryMutex.withLock {
        saveRecent(titleEntry(item), content = null)
    }

    private suspend fun saveRecent(item: TorrentItem, content: SavedTorrent?) {
        val prefs = dataStore.data.first()
        val key = torrentHistory.key(item)
        val items = recentItems(prefs).filterNot { torrentHistory.key(it) == key }
        val retained = (listOf(item.forStorage(prefs)) + items).take(recentLimit(prefs))
        try {
            if (content != null) torrentHistory.save(item, content)
            dataStore.edit { it[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(retained) }
        } finally {
            withContext(NonCancellable) {
                reconcilePayloads()
            }
        }
    }

    private suspend fun reconcilePayloads() {
        needsReconciliation = true
        torrentHistory.retain(retainedTorrentItems())
        needsReconciliation = false
    }

    private fun favoriteItems(prefs: Preferences): List<TorrentItem> =
        libraryItems(prefs, PREF_FAVORITE_TORRENTS)

    private fun titleEntry(item: TorrentItem): TorrentItem =
        if (item.source == TorrentSource.HD_REZKA && item.episode != null) item.copy(episode = null) else item

    private fun libraryItems(prefs: Preferences, key: Preferences.Key<String>): List<TorrentItem> =
        TorrentLibraryCodec.decode(prefs[key].orEmpty(), Int.MAX_VALUE)
            .map(::titleEntry).distinctBy(torrentHistory::key)

    private fun recentLimit(prefs: Preferences): Int =
        (prefs[RECENT_TORRENT_LIMIT_KEY] ?: SearchDefaults.MAX_LAUNCHED_ITEMS)
            .coerceIn(1, SearchDefaults.SAFE_MAX_LAUNCHED_ITEMS)

    private fun recentItems(prefs: Preferences): List<TorrentItem> =
        libraryItems(prefs, PREF_LAUNCHED_TORRENTS).take(recentLimit(prefs))

    private suspend fun retainedTorrentItems(): List<TorrentItem> = retainedTorrentItems(dataStore.data.first())

    private fun retainedTorrentItems(prefs: Preferences): List<TorrentItem> =
        (recentItems(prefs) + favoriteItems(prefs)).distinctBy(torrentHistory::key)

    suspend fun getTorrentLibraryAsync(): List<TorrentLibraryEntry> = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val favorites = favoriteItems(prefs).associateBy(torrentHistory::key)
        val retained = LinkedHashMap<String, TorrentItem>()
        (recentItems(prefs) + favorites.values).forEach { item ->
            retained.getOrPut(torrentHistory.key(item)) { item }
        }
        retained.map { (key, item) ->
            TorrentLibraryEntry(key, item, key in favorites, torrentHistory.storageKind(item))
        }
    }

    suspend fun setTorrentFavoriteAsync(item: TorrentItem, favorite: Boolean) {
        updateFavorite(item, favorite)
    }

    suspend fun toggleTorrentFavoriteAsync(item: TorrentItem): Boolean = updateFavorite(item, requested = null)

    private suspend fun updateFavorite(item: TorrentItem, requested: Boolean?): Boolean = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val entry = titleEntry(item).forStorage(prefs)
        val key = torrentHistory.key(entry)
        val favorites = favoriteItems(prefs)
        val previous = favorites.filterNot { torrentHistory.key(it) == key }
        val favorite = requested ?: (previous.size == favorites.size)
        val updated = if (favorite) listOf(entry) + previous else previous
        val recent = recentItems(prefs)
        val hasSavedPayload = torrentHistory.storageKind(item) in setOf(TorrentStorageKind.FILE, TorrentStorageKind.MAGNET)
        val updatedRecent = when {
            // The library shows the recent entry when the same title is also a favorite.
            favorite && entry.searchQuery.isNotBlank() -> recent.map {
                if (torrentHistory.key(it) == key) it.copy(searchQuery = entry.searchQuery) else it
            }
            !favorite && hasSavedPayload && recent.none { torrentHistory.key(it) == key } ->
                (listOf(entry) + recent).take(recentLimit(prefs))
            else -> recent
        }
        dataStore.edit {
            it[PREF_FAVORITE_TORRENTS] = TorrentLibraryCodec.encode(updated)
            it[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(updatedRecent)
        }
        reconcilePayloads()
        favorite
    }

    suspend fun removeTorrentAsync(item: TorrentItem) = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val id = torrentHistory.key(titleEntry(item))
        val recent = recentItems(prefs).filterNot { torrentHistory.key(it) == id }
        val favorites = favoriteItems(prefs).filterNot { torrentHistory.key(it) == id }
        dataStore.edit {
            it[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(recent)
            it[PREF_FAVORITE_TORRENTS] = TorrentLibraryCodec.encode(favorites)
        }
        reconcilePayloads()
    }

    private companion object {
        // Several activities can briefly share the same index and payload directory.
        private val torrentHistoryMutex = Mutex()
        private val PREF_LAUNCHED_TORRENTS = stringPreferencesKey("launched_torrents")
        private val PREF_FAVORITE_TORRENTS = stringPreferencesKey("favorite_torrents")
    }
}
