package ru.movieq.tv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.domain.model.TorrentPayload

class TorrentLibraryStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val item = TorrentItem(title = "Film", url = "https://rutracker.org/forum/viewtopic.php?t=1")

    @Test fun launchStatusAndFolderKeepThePayloadAfterRecentEviction() = runBlocking {
        val preferences = MemoryStore()
        val directory = temporary.newFolder()
        val legacy = temporary.newFolder()
        val library = TorrentLibraryStore(preferences, directory, legacy)
        val movie = item.copy(searchQuery = "Original", genres = "Драма, Комедия")
        val magnet = SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "A".repeat(40))
        val folderId = library.saveFolder(null, "Кино")
        library.savePreparedTorrentAsync(movie, magnet, WatchStatus.WATCHING)
        library.toggleFolderMembership(movie, folderId)
        library.saveFolder(folderId, "Вечер")
        library.updateRecentLimit(1) { it[RECENT_TORRENT_LIMIT_KEY] = 1 }
        library.savePreparedTorrentAsync(item.copy(url = "https://rutracker.org/forum/viewtopic.php?t=2"), magnet)
        library.setWatchStatus(item, WatchStatus.WATCHED)
        library.clearSearchHistory()

        val reopened = TorrentLibraryStore(preferences, directory, legacy)
        val saved = reopened.getLibrary()
        assertEquals(listOf(LibraryFolder(folderId, "Вечер")), saved.folders)
        val marked = saved.entries.single { it.watchStatus != null }
        assertEquals(WatchStatus.WATCHED, marked.watchStatus)
        assertEquals(movie.copy(searchQuery = ""), marked.item)
        assertEquals(setOf(folderId), marked.folderIds)
        assertEquals(magnet.value, (reopened.getSavedTorrentAsync(item) as SavedTorrent.Magnet).value)

        reopened.setWatchStatus(item, null)
        assertEquals(magnet.value, (reopened.getSavedTorrentAsync(item) as SavedTorrent.Magnet).value)
        reopened.removeFolder(folderId)
        assertNull(reopened.getSavedTorrentAsync(item))
        assertEquals(1, reopened.getLibrary().entries.size)
    }

    @Test fun statusAndFolderMarksUseTheSeriesIdentityAndDoNotCreateRecents() = runBlocking {
        val library = store(MemoryStore())
        val first = TorrentItem(title = "Show", url = "https://rezka.example/series/2-show.html",
            source = TorrentSource.HD_REZKA, episode = LibraryEpisode(1, 1))
        val second = first.copy(url = "https://mirror.example/series/2-show.html", episode = LibraryEpisode(2, 1))
        val folderId = library.saveFolder(null, "Сериалы")
        library.setWatchStatus(first, WatchStatus.WATCHING)
        library.setTorrentFavoriteAsync(second, true)
        library.toggleFolderMembership(second, folderId)
        library.setWatchStatus(second, WatchStatus.WATCHED)
        library.rememberMetadata(first.copy(genres = "Драма"))

        val entry = library.getLibrary().entries.single()
        assertNull(entry.item.episode)
        assertEquals("Драма", entry.item.genres)
        assertEquals(WatchStatus.WATCHED, entry.watchStatus)
        assertTrue(entry.favorite)
        assertEquals(setOf(folderId), entry.folderIds)
        assertTrue(library.getLaunchedTorrentsAsync().isEmpty())

        library.removeFolder(folderId)
        assertTrue(library.getLibrary().entries.single().favorite)
        library.removeTorrentAsync(first)
        assertTrue(library.getLibrary().entries.isEmpty())
    }

    @Test fun successiveTogglesUseTheStoredFavorite() = runBlocking {
        val store = store(MemoryStore())

        val outcomes = List(2) { async(Dispatchers.Default) { store.toggleTorrentFavoriteAsync(item) } }.awaitAll()

        assertEquals(listOf(false, true), outcomes.sorted())
        assertTrue(store.getTorrentLibraryAsync().isEmpty())
    }

    @Test fun readingUnchangedRecentsDoesNotWritePreferences() = runBlocking {
        val preferences = MemoryStore()
        val store = store(preferences)
        store.savePreparedTorrentAsync(item, SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "A".repeat(40)))
        val writes = preferences.writes

        repeat(3) { assertEquals(listOf(item), store.getLaunchedTorrentsAsync()) }

        assertEquals(writes, preferences.writes)
    }

    @Test fun clearingSearchHistoryForgetsQueriesButKeepsFavoritesAndRecents() = runBlocking {
        val preferences = MemoryStore()
        val store = store(preferences)
        val movie = item.copy(searchQuery = "Film 2024")
        val series = TorrentItem(title = "Show", url = "https://rezka.example/series/2-show.html",
            source = TorrentSource.HD_REZKA, searchQuery = "Сериал 2 сезон")
        preferences.edit { it[PREF_SEARCH_HISTORY] = movie.searchQuery }
        store.setTorrentFavoriteAsync(movie, true)
        store.recordOnlinePlayback(series)
        assertEquals(listOf(series, movie), store.getTorrentLibraryAsync().map { it.item })

        store.clearSearchHistory()

        assertNull(preferences.data.value[PREF_SEARCH_HISTORY])
        assertEquals(listOf(series.copy(searchQuery = "")), store.getLaunchedTorrentsAsync())
        assertEquals(item, store.getTorrentLibraryAsync().single { it.favorite }.item)
    }

    @Test fun disabledHistoryKeepsQueriesOutOfTheLibrary() = runBlocking {
        val preferences = MemoryStore()
        val store = store(preferences)
        val result = item.copy(searchQuery = "Original")
        store.setTorrentFavoriteAsync(result, true)
        store.updateRecentLimit(3) { it[PREF_SEARCH_HISTORY_ENABLED] = false }
        assertEquals(item, store.getTorrentLibraryAsync().single().item)
        store.setTorrentFavoriteAsync(result, true)
        assertEquals(item, store.getTorrentLibraryAsync().single().item)
        store.savePreparedTorrentAsync(result, SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "A".repeat(40)))
        assertEquals(item, store.getLaunchedTorrentsAsync().single())
    }

    @Test fun favoritingANewSearchResultUpdatesTheExistingRecentQuery() = runBlocking {
        val store = store(MemoryStore())
        store.savePreparedTorrentAsync(item, SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "A".repeat(40)))
        store.setTorrentFavoriteAsync(item.copy(title = "Updated release", searchQuery = "Film 2024"), true)

        val expected = item.copy(searchQuery = "Film 2024")
        assertEquals(expected, store.getTorrentLibraryAsync().single { it.favorite }.item)
        assertEquals(expected, store.getLaunchedTorrentsAsync().single())
    }

    @Test fun episodesShareOneSeriesEntryAcrossMirrors() = runBlocking {
        val preferences = MemoryStore()
        val store = store(preferences)
        val magnet = "magnet:?xt=urn:btih:" + "A".repeat(40)
        val indexed = item.copy(source = TorrentSource.JACRED, magnetUrl = magnet)
        val show = TorrentItem(title = item.title, url = "https://rezka.example/series/1-film.html",
            source = TorrentSource.HD_REZKA)
        val first = show.copy(episode = LibraryEpisode(1, 1))
        val second = show.copy(episode = LibraryEpisode(2, 1))
        val onAnotherMirror = first.copy(url = "https://mirror.example/series/1-film.html")
        store.savePreparedTorrentAsync(item, SavedTorrent.Magnet(magnet))
        store.savePreparedTorrentAsync(indexed, SavedTorrent.Magnet(magnet))
        store.recordOnlinePlayback(first)
        store.recordOnlinePlayback(second)
        store.setTorrentFavoriteAsync(show, true)
        store.setTorrentFavoriteAsync(second, true)
        store.recordOnlinePlayback(onAnotherMirror)

        val latestShow = show.copy(url = onAnotherMirror.url)
        assertEquals(listOf(latestShow, indexed, item), store.getLaunchedTorrentsAsync())
        val library = store.getTorrentLibraryAsync()
        assertEquals(listOf(latestShow, indexed, item), library.map { it.item })
        assertEquals(listOf(latestShow), library.filter { it.favorite }.map { it.item })
        assertEquals(TorrentStorageKind.ONLINE, library.first().storage)
        store.removeTorrentAsync(first)
        assertEquals(listOf(indexed, item), store.getLaunchedTorrentsAsync())
        assertNotNull(store.getSavedTorrentAsync(item))
    }

    @Test fun legacyEpisodesCollapseBeforeApplyingTheHistoryLimit() = runBlocking {
        val preferences = MemoryStore()
        val show = TorrentItem(title = "Show", url = "https://rezka.example/series/2-show.html",
            source = TorrentSource.HD_REZKA)
        val first = show.copy(episode = LibraryEpisode(1, 1))
        val second = show.copy(episode = LibraryEpisode(2, 1))
        preferences.edit {
            it[RECENT_TORRENT_LIMIT_KEY] = 2
            it[stringPreferencesKey("launched_torrents")] = TorrentLibraryCodec.encode(listOf(second, first, item))
            it[stringPreferencesKey("favorite_torrents")] = TorrentLibraryCodec.encode(listOf(first, second))
        }
        val store = store(preferences)

        assertEquals(listOf(show, item), store.getLaunchedTorrentsAsync())
        assertEquals(listOf(show), store.getTorrentLibraryAsync().filter { it.favorite }.map { it.item })
        assertNotEquals(TorrentHistoryStore.itemKey(first), TorrentHistoryStore.itemKey(second))
    }

    @Test fun rutorRecentsAndFavoritesRetainOneOfflineCopyAcrossMirrors() = runBlocking {
        val preferences = MemoryStore()
        val directory = temporary.newFolder()
        val legacy = temporary.newFolder()
        val store = TorrentLibraryStore(preferences, directory, legacy)
        val release = TorrentItem(title = "Открытый фильм [1080p]", url = "https://rutor.info/torrent/42/film",
            downloadUrl = "https://d.rutor.info/download/42", source = TorrentSource.RUTOR, releaseId = "42",
            searchQuery = "исходный запрос")
        val payload = TorrentPayload("rutor-42", "d4:infod4:name4:testee".toByteArray())
        store.savePreparedTorrentAsync(release, SavedTorrent.Torrent(payload))
        store.setTorrentFavoriteAsync(release, true)
        val anotherMirror = release.copy(url = "https://rutor.is/torrent/42/film")

        val restarted = TorrentLibraryStore(preferences, directory, legacy)
        val copy = restarted.getSavedTorrentAsync(anotherMirror) as SavedTorrent.Torrent
        assertArrayEquals(payload.bytes, copy.payload.bytes)
        restarted.savePreparedTorrentAsync(anotherMirror, copy)
        assertEquals(listOf(anotherMirror), restarted.getLaunchedTorrentsAsync())
        assertTrue(restarted.getTorrentLibraryAsync().single().favorite)
        assertEquals("исходный запрос", restarted.getTorrentLibraryAsync().single().item.searchQuery)
        restarted.updateRecentLimit(3) { it[PREF_SEARCH_HISTORY_ENABLED] = false }
        assertEquals("", restarted.getTorrentLibraryAsync().single().item.searchQuery)
        assertNotNull(restarted.getSavedTorrentAsync(anotherMirror))
    }

    private fun store(preferences: MemoryStore) =
        TorrentLibraryStore(preferences, temporary.newFolder(), temporary.newFolder())

    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        var writes = 0
            private set

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            writes++
            return transform(data.value).also { data.value = it }
        }
    }
}
