package ru.movieq.tv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.movieq.tv.config.SearchDefaults
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal val RECENT_TORRENT_LIMIT_KEY = intPreferencesKey("search_max_launched_items")

/** Keeps the library indexes and on-disk torrent payloads in sync. */
internal class TorrentLibraryStore(
    private val dataStore: DataStore<Preferences>,
    payloadDirectory: File,
    private val legacyTorrentCache: File
) {
    private val torrentHistory = TorrentHistoryStore(payloadDirectory)

    private var needsReconciliation = true
    private var legacyCacheChecked = false

    suspend fun clearSearchHistory(query: String? = null) {
        torrentHistoryMutex.withLock { dataStore.edit { clearSearchHistory(it, query) } }
    }

    private fun clearSearchHistory(prefs: MutablePreferences, query: String? = null) {
        fun matches(value: String) = value.isNotEmpty() && (query == null || value.trim().equals(query, ignoreCase = true))
        if (query == null) prefs.remove(PREF_SEARCH_HISTORY)
        else prefs[PREF_SEARCH_HISTORY] = prefs[PREF_SEARCH_HISTORY].orEmpty().lineSequence()
            .filterNot(::matches).joinToString("\n")
        for (key in libraryKeys(prefs)) {
            val items = TorrentLibraryCodec.decodeStored(prefs[key])
            if (items.any { matches(it.searchQuery) }) {
                prefs[key] = TorrentLibraryCodec.encode(items.map { if (matches(it.searchQuery)) it.copy(searchQuery = "") else it })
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
            // Active handoff URIs outlive the sending Activity. TorrServerController expires them.
            legacyTorrentCache.listFiles()?.filter { it.isFile && !it.name.startsWith("handoff-") }
                ?.forEach { it.delete() }
            legacyCacheChecked = true
        }
        items
    }

    suspend fun getSavedTorrentFileAsync(item: TorrentItem): File? = torrentHistoryMutex.withLock {
        if (retainedTorrentItems().none { torrentHistory.key(it) == torrentHistory.key(item) }) null
        else torrentHistory.torrentFile(item)
    }

    // A feed refresh needs only membership, never a list of potentially large payloads.
    suspend fun playableSavedItems(candidates: List<TorrentItem>, fileOnly: Boolean): Set<TorrentItem> {
        if (candidates.isEmpty()) return emptySet()
        return torrentHistoryMutex.withLock {
            val retained = retainedTorrentItems().mapTo(hashSetOf(), torrentHistory::key)
            val playable = mutableSetOf<TorrentItem>()
            for (item in candidates) {
                currentCoroutineContext().ensureActive()
                if (torrentHistory.key(item) !in retained) continue
                try {
                    if (torrentHistory.read(item, fileOnly) != null) playable.add(item)
                } catch (_: IOException) {
                    // One unreadable file must not hide other playable entries.
                }
            }
            playable
        }
    }

    suspend fun getSavedTorrentAsync(item: TorrentItem): SavedTorrent? = torrentHistoryMutex.withLock {
        val retained = retainedTorrentItems()
        if (retained.none { torrentHistory.key(it) == torrentHistory.key(item) }) null else torrentHistory.read(item)
    }

    suspend fun savePreparedTorrentAsync(item: TorrentItem, content: SavedTorrent, status: WatchStatus? = null) =
        torrentHistoryMutex.withLock {
            saveRecent(item, content, status)
        }

    suspend fun recordOnlinePlayback(item: TorrentItem) = torrentHistoryMutex.withLock {
        saveRecent(titleEntry(item), content = null)
    }

    private suspend fun saveRecent(item: TorrentItem, content: SavedTorrent?, status: WatchStatus? = null) {
        val prefs = dataStore.data.first()
        val key = torrentHistory.key(item)
        val entry = enrichedEntry(prefs, item)
        val retained = replaceItem(recentItems(prefs), key, entry).take(recentLimit(prefs))
        try {
            if (content != null) torrentHistory.save(item, content)
            dataStore.edit {
                it[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(retained)
                if (status != null) writeWatchStatus(it, key, entry, status)
            }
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
        TorrentLibraryCodec.decodeStored(prefs[key])
            .map(::titleEntry).distinctBy(torrentHistory::key)

    private fun recentLimit(prefs: Preferences): Int =
        (prefs[RECENT_TORRENT_LIMIT_KEY] ?: SearchDefaults.MAX_LAUNCHED_ITEMS)
            .coerceIn(1, SearchDefaults.SAFE_MAX_LAUNCHED_ITEMS)

    private fun recentItems(prefs: Preferences): List<TorrentItem> =
        libraryItems(prefs, PREF_LAUNCHED_TORRENTS).take(recentLimit(prefs))

    private suspend fun retainedTorrentItems(): List<TorrentItem> = retainedTorrentItems(dataStore.data.first())

    private fun retainedTorrentItems(prefs: Preferences): List<TorrentItem> =
        (recentItems(prefs) + favoriteItems(prefs) + membershipKeys(prefs).flatMap { libraryItems(prefs, it) })
            .distinctBy(torrentHistory::key)

    suspend fun getTorrentLibraryAsync(): List<TorrentLibraryEntry> = getLibrary().entries

    suspend fun getLibrary(): TorrentLibrary = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        var incomplete = false
        fun displayItems(key: Preferences.Key<String>): List<TorrentItem> = try {
            libraryItems(prefs, key)
        } catch (_: IOException) {
            incomplete = true
            TorrentLibraryCodec.recoverForDisplay(prefs[key].orEmpty())
                .map(::titleEntry).distinctBy(torrentHistory::key)
        }
        val folders = try {
            folders(prefs)
        } catch (_: IOException) {
            incomplete = true
            emptyList()
        }
        val favorites = displayItems(PREF_FAVORITE_TORRENTS).associateBy(torrentHistory::key)
        val statuses = mutableMapOf<String, WatchStatus>()
        val memberships = mutableMapOf<String, MutableSet<String>>()
        val retained = linkedMapOf<String, TorrentItem>()
        fun addItem(item: TorrentItem): String {
            val id = torrentHistory.key(item)
            val current = retained[id]
            retained[id] = current?.withLibraryMetadata(item) ?: item
            return id
        }
        displayItems(PREF_LAUNCHED_TORRENTS).take(recentLimit(prefs)).forEach(::addItem)
        favorites.values.forEach(::addItem)
        WatchStatus.entries.forEach { status ->
            displayItems(watchKey(status)).forEach { statuses[addItem(it)] = status }
        }
        folders.forEach { folder ->
            displayItems(folderKey(folder.id)).forEach {
                memberships.getOrPut(addItem(it)) { mutableSetOf() }.add(folder.id)
            }
        }
        val entries = retained.map { (key, item) ->
            TorrentLibraryEntry(key, item, key in favorites, torrentHistory.storageKind(item),
                statuses[key], memberships[key].orEmpty())
        }
        TorrentLibrary(entries, folders, incomplete)
    }

    suspend fun setWatchStatus(item: TorrentItem, status: WatchStatus?) = updateWatchStatus(item) { _, _ -> status }

    suspend fun toggleWatching(item: TorrentItem) = updateWatchStatus(item) { prefs, id ->
        WatchStatus.WATCHING.takeUnless { status ->
            libraryItems(prefs, watchKey(status)).any { torrentHistory.key(it) == id }
        }
    }

    private suspend fun updateWatchStatus(
        item: TorrentItem, resolveStatus: (Preferences, String) -> WatchStatus?
    ) = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val entry = enrichedEntry(prefs, item)
        val id = torrentHistory.key(entry)
        val status = resolveStatus(prefs, id)
        needsReconciliation = true
        dataStore.edit { writeWatchStatus(it, id, entry, status) }
        reconcilePayloads()
    }

    private fun writeWatchStatus(prefs: MutablePreferences, id: String, item: TorrentItem, status: WatchStatus?) {
        WatchStatus.entries.forEach { option ->
            writeMembership(prefs, watchKey(option), id, item.takeIf { option == status })
        }
    }

    suspend fun toggleFolderMembership(item: TorrentItem, folderId: String) = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        if (folders(prefs).none { it.id == folderId }) return@withLock
        val entry = enrichedEntry(prefs, item)
        val id = torrentHistory.key(entry)
        val key = folderKey(folderId)
        val adding = libraryItems(prefs, key).none { torrentHistory.key(it) == id }
        needsReconciliation = true
        dataStore.edit { writeMembership(it, key, id, entry.takeIf { adding }) }
        reconcilePayloads()
    }

    suspend fun saveFolder(id: String?, name: String): String = torrentHistoryMutex.withLock {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 60) { "Введите название до 60 символов" }
        val current = folders(dataStore.data.first())
        require(current.none { it.id != id && it.name.equals(trimmed, ignoreCase = true) }) {
            "Папка с таким названием уже есть"
        }
        require(id == null || current.any { it.id == id }) { "Папка уже удалена" }
        val folder = LibraryFolder(id ?: UUID.randomUUID().toString(), trimmed)
        dataStore.edit { writeFolders(it, current.filterNot { it.id == folder.id } + folder) }
        folder.id
    }

    suspend fun removeFolder(id: String) = torrentHistoryMutex.withLock {
        needsReconciliation = true
        dataStore.edit {
            writeFolders(it, folders(it).filterNot { folder -> folder.id == id })
            it.remove(folderKey(id))
        }
        reconcilePayloads()
    }

    suspend fun rememberMetadata(item: TorrentItem): Boolean = torrentHistoryMutex.withLock {
        if (item.genres.isBlank() && item.releaseYear <= 0) return@withLock false
        val prefs = dataStore.data.first()
        val id = torrentHistory.key(titleEntry(item))
        val updates = libraryKeys(prefs).mapNotNull { key ->
            val items = libraryItems(prefs, key)
            val enriched = items.map {
                if (torrentHistory.key(it) == id) it.withLibraryMetadata(item) else it
            }
            (key to enriched).takeIf { enriched != items }
        }
        if (updates.isEmpty()) return@withLock false
        dataStore.edit { target ->
            updates.forEach { (key, items) -> target[key] = TorrentLibraryCodec.encode(items) }
        }
        true
    }

    private fun enrichedEntry(prefs: Preferences, item: TorrentItem): TorrentItem {
        val entry = titleEntry(item).forStorage(prefs)
        val id = torrentHistory.key(entry)
        return libraryKeys(prefs).asSequence()
            .flatMap { libraryItems(prefs, it) }
            .filter { torrentHistory.key(it) == id }
            .fold(entry) { current, previous ->
                current.withLibraryMetadata(previous).copy(searchQuery = current.searchQuery.ifBlank { previous.searchQuery })
            }.forStorage(prefs)
    }

    private fun TorrentItem.withLibraryMetadata(other: TorrentItem): TorrentItem = copy(
        genres = genres.ifBlank { other.genres },
        releaseYear = releaseYear.takeIf { it > 0 } ?: other.releaseYear
    )

    private fun replaceItem(items: List<TorrentItem>, id: String, item: TorrentItem?): List<TorrentItem> =
        listOfNotNull(item) + items.filterNot { torrentHistory.key(it) == id }

    private fun writeMembership(prefs: MutablePreferences, key: Preferences.Key<String>, id: String, item: TorrentItem?) {
        val items = libraryItems(prefs, key)
        val updated = replaceItem(items, id, item)
        if (items == updated) return
        if (updated.isEmpty()) prefs.remove(key) else prefs[key] = TorrentLibraryCodec.encode(updated)
    }

    private fun folders(prefs: Preferences): List<LibraryFolder> {
        val names = prefs[PREF_FOLDERS] ?: return emptyList()
        val input = JSONTokener(names)
        try {
            val json = JSONObject(input)
            if (input.nextClean() != '\u0000') throw IOException("Повреждён список папок")
            return json.keys().asSequence().map { id ->
                val name = json.opt(id) as? String
                if (id.isBlank() || name.isNullOrBlank()) throw IOException("Повреждена папка медиатеки")
                LibraryFolder(id, name)
            }.sortedBy { it.name.lowercase() }.toList()
        } catch (error: JSONException) {
            throw IOException("Не удалось прочитать папки медиатеки", error)
        }
    }

    private fun writeFolders(prefs: MutablePreferences, folders: List<LibraryFolder>) {
        val json = JSONObject()
        folders.forEach { json.put(it.id, it.name) }
        prefs[PREF_FOLDERS] = json.toString()
    }

    private fun libraryKeys(prefs: Preferences) =
        listOf(PREF_LAUNCHED_TORRENTS, PREF_FAVORITE_TORRENTS) + membershipKeys(prefs)

    private fun membershipKeys(prefs: Preferences) =
        WatchStatus.entries.map(::watchKey) + folders(prefs).map { folderKey(it.id) }

    private fun watchKey(status: WatchStatus) = stringPreferencesKey("library_status_${status.name}")
    private fun folderKey(id: String) = stringPreferencesKey("library_folder_items_$id")

    suspend fun setTorrentFavoriteAsync(item: TorrentItem, favorite: Boolean) {
        updateFavorite(item, favorite)
    }

    suspend fun toggleTorrentFavoriteAsync(item: TorrentItem): Boolean = updateFavorite(item, requested = null)

    private suspend fun updateFavorite(item: TorrentItem, requested: Boolean?): Boolean = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val entry = enrichedEntry(prefs, item)
        val key = torrentHistory.key(entry)
        val favorites = favoriteItems(prefs)
        val previous = favorites.filterNot { torrentHistory.key(it) == key }
        val wasFavorite = previous.size != favorites.size
        val favorite = requested ?: !wasFavorite
        val updated = if (favorite) listOf(entry) + previous else previous
        val recent = recentItems(prefs)
        val hasSavedPayload = torrentHistory.storageKind(item) in setOf(TorrentStorageKind.FILE, TorrentStorageKind.MAGNET)
        val updatedRecent = when {
            // The library shows the recent entry when the same title is also a favorite.
            favorite -> recent.map {
                if (torrentHistory.key(it) == key) {
                    it.copy(searchQuery = entry.searchQuery, genres = entry.genres, releaseYear = entry.releaseYear)
                } else it
            }
            hasSavedPayload && recent.none { torrentHistory.key(it) == key } &&
                membershipKeys(prefs).none { group -> libraryItems(prefs, group).any { torrentHistory.key(it) == key } } ->
                (listOf(entry) + recent).take(recentLimit(prefs))
            else -> recent
        }
        needsReconciliation = true
        dataStore.edit {
            it[PREF_FAVORITE_TORRENTS] = TorrentLibraryCodec.encode(updated)
            it[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(updatedRecent)
        }
        if (favorite != wasFavorite) {
            ru.movieq.tv.Metrics.hit(if (favorite) ru.movieq.tv.Metric.ADD else ru.movieq.tv.Metric.REMOVE)
        }
        reconcilePayloads()
        favorite
    }

    suspend fun removeTorrentAsync(item: TorrentItem) = torrentHistoryMutex.withLock {
        val prefs = dataStore.data.first()
        val id = torrentHistory.key(titleEntry(item))
        val recent = recentItems(prefs).filterNot { torrentHistory.key(it) == id }
        val favorites = favoriteItems(prefs).filterNot { torrentHistory.key(it) == id }
        needsReconciliation = true
        dataStore.edit {
            it[PREF_LAUNCHED_TORRENTS] = TorrentLibraryCodec.encode(recent)
            it[PREF_FAVORITE_TORRENTS] = TorrentLibraryCodec.encode(favorites)
            membershipKeys(prefs).forEach { key -> writeMembership(it, key, id, null) }
        }
        reconcilePayloads()
    }

    private companion object {
        // Several activities can briefly share the same index and payload directory.
        private val torrentHistoryMutex = Mutex()
        private val PREF_LAUNCHED_TORRENTS = stringPreferencesKey("launched_torrents")
        private val PREF_FAVORITE_TORRENTS = stringPreferencesKey("favorite_torrents")
        private val PREF_FOLDERS = stringPreferencesKey("library_folders")
    }
}
