package ru.movieq.tv.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import ru.movieq.tv.config.RuTrackerConstants
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.config.SearchDefaults
import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.data.settings.RuTrackerInteraction
import ru.movieq.tv.data.settings.SearchSettings
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.settings.CursorSettings
import ru.movieq.tv.data.settings.TorrServerSettings
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.domain.model.TorrentItem
import java.io.IOException
import java.io.File

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "app_settings")
private val newYearThemeKey = booleanPreferencesKey("new_year_theme")

internal fun Context.observeNewYearTheme(): Flow<Boolean> =
    applicationContext.appDataStore.data.map { it[newYearThemeKey] ?: true }.catch { error ->
        if (error !is IOException) throw error
        AppErrorLogger.log("AppPreferences", "Cannot read theme", error)
        emit(false)
    }

internal suspend fun Context.toggleNewYearTheme() {
    applicationContext.appDataStore.edit { it[newYearThemeKey] = !(it[newYearThemeKey] ?: true) }
}

internal val PREF_SEARCH_HISTORY = stringPreferencesKey("search_history")
internal val PREF_SEARCH_HISTORY_ENABLED = booleanPreferencesKey("search_history_enabled")

class AppPreferences(context: Context, private val dataStore: DataStore<Preferences> = context.applicationContext.appDataStore) {
    private val searchSources = SearchSourcePreferences(context)
    val ruTrackerSite: RuTrackerSite get() = searchSources.ruTrackerSite
    internal val jacRedUrl get() = searchSources.jacRedUrl
    internal fun canResetJacRed() = searchSources.canResetJacRed()
    internal fun resetUnreadableJacRed() = searchSources.resetUnreadableJacRed()
    internal fun migrateJacRed() = searchSources.migrateJacRed()
    val ruTrackerInteraction: RuTrackerInteraction get() = searchSources.ruTrackerInteraction

    val selectedSource: SourceSearchMode get() = searchSources.selectedSource
    internal val hdRezkaOrigin: String get() = searchSources.hdRezkaOrigin
    internal val hdRezkaOrigins: List<String> get() = searchSources.hdRezkaOrigins
    internal val isHdRezkaOriginManuallySelected: Boolean get() = searchSources.isHdRezkaOriginManuallySelected
    internal fun selectHdRezkaOrigin(address: String, manuallySelected: Boolean = true) =
        searchSources.selectHdRezkaOrigin(address, manuallySelected)
    internal fun selectCheckedHdRezkaOrigin(previous: String, address: String) =
        searchSources.selectCheckedHdRezkaOrigin(previous, address)
    fun saveSelectedSource(source: SourceSearchMode) = searchSources.saveSelectedSource(source)

    fun saveApiServer(settings: RuTrackerInteraction) = searchSources.saveApiServer(settings)
    internal fun selectCheckedApiServer(previous: RuTrackerInteraction, profile: JacRedServerProfile): Boolean =
        searchSources.selectCheckedApiServer(previous, profile)
    fun saveRuTrackerSite(site: RuTrackerSite) = searchSources.saveRuTrackerSite(site)
    fun getRuTrackerDomains(): List<String> = searchSources.getRuTrackerDomains()
    fun getHiddenRuTrackerDomains(): Set<String> = searchSources.getHiddenRuTrackerDomains()
    fun saveRuTrackerDomain(input: String) = searchSources.saveRuTrackerDomain(input)
    fun deleteRuTrackerDomain(input: String): RuTrackerSite? = searchSources.deleteRuTrackerDomain(input)
    fun getJacRedServers(): List<JacRedServerProfile> = searchSources.getJacRedServers()
    fun saveJacRedServers(profiles: List<JacRedServerProfile>) = searchSources.saveJacRedServers(profiles)
    fun getHiddenJacRedServers(): Set<String> = searchSources.getHiddenJacRedServers()
    fun deleteJacRedServer(address: String): Boolean = searchSources.deleteJacRedServer(address)

    private fun siteKey(key: Preferences.Key<String>): Preferences.Key<String> =
        if (ruTrackerSite.host == RuTrackerSite.LEGACY.host) key else stringPreferencesKey("${key.name}:${ruTrackerSite.host}")

    private val credentials = RuTrackerCredentialsStore(dataStore)
    private val ruTrackerCookiesKey = siteKey(PREF_RUTRACKER_COOKIES)
    private val ruTrackerLoginKey = siteKey(PREF_RUTRACKER_LOGIN)
    private val ruTrackerPasswordKey = siteKey(PREF_RUTRACKER_PASSWORD)

    private val library = TorrentLibraryStore(
        dataStore,
        File(context.applicationContext.filesDir, "torrent-history"),
        File(context.applicationContext.cacheDir, "torrents")
    )

    val savedCookiesFlow: Flow<String> = credentials.read(ruTrackerCookiesKey)
    val cursorSettingsFlow: Flow<CursorSettings> = readPreferences("cursor settings")
        .map { prefs ->
            val defaults = CursorSettings()
            CursorSettings(
                step = prefs[PREF_CURSOR_STEP] ?: defaults.step,
                holdStep = prefs[PREF_CURSOR_HOLD_STEP] ?: defaults.holdStep,
                accelerationDelayMs = prefs[PREF_CURSOR_DELAY] ?: defaults.accelerationDelayMs,
                accelerationEnabled = prefs[PREF_CURSOR_ACCELERATION] ?: defaults.accelerationEnabled
            ).normalized()
        }

    suspend fun saveCursorSettingsAsync(settings: CursorSettings) {
        val safe = settings.normalized()
        dataStore.edit { prefs ->
            prefs[PREF_CURSOR_STEP] = safe.step
            prefs[PREF_CURSOR_HOLD_STEP] = safe.holdStep
            prefs[PREF_CURSOR_DELAY] = safe.accelerationDelayMs
            prefs[PREF_CURSOR_ACCELERATION] = safe.accelerationEnabled
        }
    }
    val savedUserAgentFlow: Flow<String> = readStringFlow(PREF_USER_AGENT).map { it.ifEmpty { defaultUserAgent() } }
    val ruTrackerLoginFlow: Flow<String> = credentials.read(ruTrackerLoginKey)
    val ruTrackerPasswordFlow: Flow<String> = credentials.read(ruTrackerPasswordKey)

    val searchHistoryFlow: Flow<List<String>> = readPreferences("search history")
        .map { prefs ->
            val maxItems = (prefs[PREF_SEARCH_MAX_HISTORY_ITEMS] ?: SearchDefaults.MAX_HISTORY_ITEMS)
                .coerceIn(1, SearchDefaults.SAFE_MAX_HISTORY_ITEMS)
            parseSearchHistory(prefs[PREF_SEARCH_HISTORY].orEmpty(), maxItems)
        }
    val searchSettingsFlow: Flow<SearchSettings> = readPreferences("search settings").map(::readSearchSettings)
    val torrServerSettingsFlow: Flow<TorrServerSettings> = readPreferences("TorrServer settings").map(::readTorrServerSettings)

    suspend fun getSavedCookiesAsync(): String = savedCookiesFlow.first()

    suspend fun getSavedUserAgentAsync(): String = savedUserAgentFlow.first()

    suspend fun getRuTrackerLoginAsync(): String = ruTrackerLoginFlow.first()

    suspend fun getRuTrackerPasswordAsync(): String = ruTrackerPasswordFlow.first()

    suspend fun saveRuTrackerCredentialsAsync(login: String?, password: String?) =
        updateRuTrackerCredentialsAsync(login.orEmpty(), password.orEmpty())

    internal suspend fun updateRuTrackerCredentialsAsync(login: String?, password: String?) {
        dataStore.edit { prefs ->
            if (login != null) credentials.write(prefs, ruTrackerLoginKey, login.trim())
            if (password != null) credentials.write(prefs, ruTrackerPasswordKey, password)
        }
    }

    suspend fun saveAuthSettingsAsync(cookies: String?, userAgent: String?) {
        dataStore.edit { prefs ->
            credentials.write(prefs, ruTrackerCookiesKey, cookies?.trim().orEmpty())
            prefs[PREF_USER_AGENT] = userAgent?.trim().orEmpty().ifEmpty { defaultUserAgent() }
        }
    }

    suspend fun clearAuthSettingsAsync() {
        dataStore.edit { prefs ->
            credentials.write(prefs, ruTrackerCookiesKey, "")
            prefs.remove(PREF_USER_AGENT)
        }
    }

    suspend fun getSearchHistoryAsync(): List<String> = searchHistoryFlow.first()

    suspend fun getSearchSettingsAsync(): SearchSettings = searchSettingsFlow.first()

    suspend fun saveSearchSettingsAsync(settings: SearchSettings) {
        val normalized = settings.normalized()
        library.updateRecentLimit(normalized.maxLaunchedItems) { prefs ->
            prefs[PREF_SEARCH_SORT_MODE] = normalized.sortMode
            prefs[PREF_SEARCH_HISTORY_ENABLED] = normalized.historyEnabled
            prefs[PREF_SEARCH_CLEAR_HISTORY_ON_EXIT] = normalized.clearHistoryOnExit
            prefs[PREF_SEARCH_MAX_HISTORY_ITEMS] = normalized.maxHistoryItems
            prefs[PREF_SEARCH_MAX_VISIBLE_RESULTS] = normalized.maxVisibleResults
            prefs[PREF_SEARCH_SHOW_LAUNCHED_ON_MAIN] = normalized.showLaunchedOnMain
            prefs[RECENT_TORRENT_LIMIT_KEY] = normalized.maxLaunchedItems
            prefs[PREF_SEARCH_MAX_SEARCH_PAGES] = normalized.maxSearchPages
        }
    }

    suspend fun saveSearchQueryAsync(query: String?) {
        val trimmedQuery = query?.trim().orEmpty()
        if (trimmedQuery.isEmpty()) return
        dataStore.edit { prefs ->
            val settings = readSearchSettings(prefs)
            if (!settings.historyEnabled) return@edit
            val history = parseSearchHistory(prefs[PREF_SEARCH_HISTORY].orEmpty(), settings.maxHistoryItems)
            prefs[PREF_SEARCH_HISTORY] = (listOf(trimmedQuery) +
                history.filterNot { it.equals(trimmedQuery, ignoreCase = true) })
                .take(settings.maxHistoryItems)
                .joinToString("\n")
        }
    }

    suspend fun clearSearchHistoryAsync(query: String? = null) = library.clearSearchHistory(query)

    internal val rutorOrigins: List<String> get() = searchSources.rutorOrigins
    internal val rutorOrigin: String get() = searchSources.rutorOrigin
    internal fun observeRutorOrigin(onChange: () -> Unit): () -> Unit = searchSources.observeRutorOrigin(onChange)

    suspend fun getLaunchedTorrentsAsync(): List<TorrentItem> = library.getLaunchedTorrentsAsync()
    suspend fun getSavedTorrentFileAsync(item: TorrentItem): File? = library.getSavedTorrentFileAsync(item)
    internal suspend fun playableSavedItems(items: List<TorrentItem>, fileOnly: Boolean) =
        library.playableSavedItems(items, fileOnly)

    suspend fun getSavedTorrentAsync(item: TorrentItem): SavedTorrent? = library.getSavedTorrentAsync(item)
    suspend fun savePreparedTorrentAsync(item: TorrentItem, content: SavedTorrent, status: WatchStatus? = null) =
        library.savePreparedTorrentAsync(item, content, status)
    internal suspend fun recordOnlinePlayback(item: TorrentItem) = library.recordOnlinePlayback(item)
    suspend fun getTorrentLibraryAsync(): List<TorrentLibraryEntry> = library.getTorrentLibraryAsync()
    internal suspend fun getLibrary() = library.getLibrary()
    internal suspend fun setWatchStatus(item: TorrentItem, status: WatchStatus?) = library.setWatchStatus(item, status)
    internal suspend fun toggleWatching(item: TorrentItem) = library.toggleWatching(item)
    internal suspend fun toggleFolderMembership(item: TorrentItem, folderId: String) = library.toggleFolderMembership(item, folderId)
    internal suspend fun saveFolder(id: String?, name: String) = library.saveFolder(id, name)
    internal suspend fun removeFolder(id: String) = library.removeFolder(id)
    internal suspend fun rememberLibraryMetadata(item: TorrentItem) = library.rememberMetadata(item)
    suspend fun setTorrentFavoriteAsync(item: TorrentItem, favorite: Boolean) = library.setTorrentFavoriteAsync(item, favorite)
    internal suspend fun toggleTorrentFavoriteAsync(item: TorrentItem) = library.toggleTorrentFavoriteAsync(item)
    suspend fun removeTorrentAsync(item: TorrentItem) = library.removeTorrentAsync(item)

    suspend fun getTorrServerSettingsAsync(): TorrServerSettings = torrServerSettingsFlow.first()

    suspend fun saveTorrServerSettingsAsync(settings: TorrServerSettings): TorrServerSettings {
        val normalized = settings.normalized(TorrServerDefaults::normalizeUrl)
        dataStore.edit { prefs ->
            prefs[PREF_TORR_SERVER_URL] = normalized.url
            prefs[PREF_TORR_SERVER_CONNECT_TIMEOUT_MS] = normalized.connectTimeoutMs
            prefs[PREF_TORR_SERVER_READ_TIMEOUT_MS] = normalized.readTimeoutMs
            prefs[PREF_TORR_SERVER_ADD_TIMEOUT_MS] = normalized.addTimeoutMs
            prefs[PREF_TORR_SERVER_ADD_MODE] = normalized.addMode
            prefs[PREF_TORR_SERVER_EXTERNAL_PACKAGE] = normalized.externalPackage
        }
        return normalized
    }

    private fun readPreferences(label: String): Flow<Preferences> = dataStore.data.catch { error ->
        if (error !is IOException) throw error
        AppErrorLogger.log("AppPreferences", "Failed to read $label, using defaults", error)
        emit(emptyPreferences())
    }

    private fun readStringFlow(key: Preferences.Key<String>): Flow<String> =
        readPreferences(key.name).map { it[key].orEmpty() }

    private fun readSearchSettings(prefs: Preferences): SearchSettings = SearchSettings(
        sortMode = prefs[PREF_SEARCH_SORT_MODE] ?: SearchDefaults.SORT_MODE,
        historyEnabled = prefs[PREF_SEARCH_HISTORY_ENABLED] ?: SearchDefaults.HISTORY_ENABLED,
        clearHistoryOnExit = prefs[PREF_SEARCH_CLEAR_HISTORY_ON_EXIT] ?: SearchDefaults.CLEAR_HISTORY_ON_EXIT,
        maxHistoryItems = prefs[PREF_SEARCH_MAX_HISTORY_ITEMS] ?: SearchDefaults.MAX_HISTORY_ITEMS,
        maxVisibleResults = prefs[PREF_SEARCH_MAX_VISIBLE_RESULTS] ?: SearchDefaults.MAX_VISIBLE_RESULTS,
        showLaunchedOnMain = prefs[PREF_SEARCH_SHOW_LAUNCHED_ON_MAIN] ?: SearchDefaults.SHOW_LAUNCHED_ON_MAIN,
        maxLaunchedItems = prefs[RECENT_TORRENT_LIMIT_KEY] ?: SearchDefaults.MAX_LAUNCHED_ITEMS,
        maxSearchPages = prefs[PREF_SEARCH_MAX_SEARCH_PAGES] ?: SearchDefaults.MAX_SEARCH_PAGES
    ).normalized()

    private fun readTorrServerSettings(prefs: Preferences): TorrServerSettings = TorrServerSettings(
        url = prefs[PREF_TORR_SERVER_URL].orEmpty(),
        connectTimeoutMs = prefs[PREF_TORR_SERVER_CONNECT_TIMEOUT_MS] ?: TorrServerDefaults.CONNECT_TIMEOUT_MS,
        readTimeoutMs = prefs[PREF_TORR_SERVER_READ_TIMEOUT_MS] ?: TorrServerDefaults.READ_TIMEOUT_MS,
        addTimeoutMs = prefs[PREF_TORR_SERVER_ADD_TIMEOUT_MS] ?: TorrServerDefaults.ADD_TIMEOUT_MS,
        addMode = prefs[PREF_TORR_SERVER_ADD_MODE] ?: TorrServerDefaults.ADD_MODE,
        externalPackage = prefs[PREF_TORR_SERVER_EXTERNAL_PACKAGE] ?: TorrServerDefaults.EXTERNAL_PACKAGE
    ).normalized(TorrServerDefaults::normalizeUrl)

    private fun parseSearchHistory(serializedHistory: String, maxItems: Int): List<String> {
        if (serializedHistory.isEmpty()) return emptyList()
        val history = ArrayList<String>()
        for (item in serializedHistory.split(LINE_SEPARATOR_REGEX).dropLastWhile { it.isEmpty() }) {
            val query = item.trim()
            if (query.isNotEmpty() && !history.contains(query)) history.add(query)
            if (history.size >= maxItems) break
        }
        return history
    }

    companion object {
        private val PREF_CURSOR_STEP = intPreferencesKey("cursor_step")
        private val PREF_CURSOR_HOLD_STEP = intPreferencesKey("cursor_hold_step")
        private val PREF_CURSOR_DELAY = intPreferencesKey("cursor_acceleration_delay")
        private val PREF_CURSOR_ACCELERATION = booleanPreferencesKey("cursor_acceleration")
        private val PREF_RUTRACKER_COOKIES = stringPreferencesKey("rutracker_cookies")
        private val PREF_USER_AGENT = stringPreferencesKey("rutracker_user_agent")
        private val PREF_RUTRACKER_LOGIN = stringPreferencesKey("rutracker_login")
        private val PREF_RUTRACKER_PASSWORD = stringPreferencesKey("rutracker_password")
        private val PREF_TORR_SERVER_URL = stringPreferencesKey("torr_server_url")
        private val PREF_SEARCH_SORT_MODE = intPreferencesKey("search_sort_mode")
        private val PREF_SEARCH_CLEAR_HISTORY_ON_EXIT = booleanPreferencesKey("search_clear_history_on_exit")
        private val PREF_SEARCH_MAX_HISTORY_ITEMS = intPreferencesKey("search_max_history_items")
        private val PREF_SEARCH_MAX_VISIBLE_RESULTS = intPreferencesKey("search_max_visible_results")
        private val PREF_SEARCH_SHOW_LAUNCHED_ON_MAIN = booleanPreferencesKey("search_show_launched_on_main")
        private val PREF_SEARCH_MAX_SEARCH_PAGES = intPreferencesKey("search_max_search_pages")

        private val PREF_TORR_SERVER_CONNECT_TIMEOUT_MS = longPreferencesKey("torr_server_connect_timeout_ms")
        private val PREF_TORR_SERVER_READ_TIMEOUT_MS = longPreferencesKey("torr_server_read_timeout_ms")
        private val PREF_TORR_SERVER_ADD_TIMEOUT_MS = longPreferencesKey("torr_server_add_timeout_ms")
        private val PREF_TORR_SERVER_ADD_MODE = stringPreferencesKey("torr_server_add_mode")
        private val PREF_TORR_SERVER_EXTERNAL_PACKAGE = stringPreferencesKey("torr_server_external_package")

        private val LINE_SEPARATOR_REGEX = "\n".toRegex()

        private fun defaultUserAgent(): String = System.getProperty(RuTrackerConstants.USER_AGENT_SYSTEM_PROPERTY).orEmpty()
    }
}
