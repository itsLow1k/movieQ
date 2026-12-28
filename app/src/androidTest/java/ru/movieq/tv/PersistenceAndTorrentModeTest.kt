package ru.movieq.tv

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.*
import ru.movieq.tv.data.settings.TorrServerAddMode
import ru.movieq.tv.domain.torrserver.TorrServerUseCase
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.data.source.rutracker.RuTrackerParser
import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.data.torrserver.TorrentOpenPreparation

class PersistenceAndTorrentModeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        private val mutex = Mutex()
        var failWrites = false
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = mutex.withLock {
            if (failWrites) throw IOException("Injected storage failure")
            transform(data.value).also { data.value = it }
        }
    }
    private class IsolatedContext(base: Context, private val root: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
    }
    private fun isolated(block: (AppPreferences, MovieQViewModel, MemoryStore) -> Unit) {
        val root = File.createTempFile("torrent-mode-", ".tmp", instrumentation.targetContext.cacheDir)
        check(root.delete() && root.mkdir())
        val store = MemoryStore()
        val prefs = AppPreferences(IsolatedContext(instrumentation.targetContext, root), store)
        val vm = MovieQViewModel(AuthRepository(SessionRepository(prefs)), SearchRepository(prefs), TorrServerSettingsRepository(prefs))
        val owner = ViewModelStore().apply { put("isolated", vm) }
        try { block(prefs, vm, store) } finally {
            instrumentation.runOnMainSync { owner.clear() }
            root.deleteRecursively()
        }
    }

    @Test fun startupShowsValidRowsWithoutRewritingDamagedHistory() = isolated { _, vm, store ->
        val key = stringPreferencesKey("launched_torrents")
        val raw = """[null,{"title":"Local","url":"https://example.test/1"}]"""
        runBlocking {
            store.edit { it[key] = raw }
            instrumentation.runOnMainSync { vm.loadLastSearchResultsIfNeeded() }
            withTimeout(5_000) {
                val state = vm.searchState.first { it.library.isNotEmpty() }
                assertEquals("Local", state.library.single().item.title)
                assertFalse(state.libraryLoading)
                assertTrue(vm.errors.first().contains("Часть медиатеки"))
            }
            assertEquals(raw, store.data.value[key])
        }
    }

    @Test fun handoffRecordsOnlyAcceptedRequests() = isolated { prefs, vm, _ ->
        val item = TorrentItem(title = "Offline handoff", url = "https://rutracker.org/forum/viewtopic.php?t=441")
        val bytes = "d8:announce14:http://tracker4:infod4:name4:testee".toByteArray()
        val source = object : ru.movieq.tv.domain.torrserver.TorrentFileSource {
            override fun canResolveTorrent(item: TorrentItem?) = true
            override suspend fun prepareTorrent(item: TorrentItem) = TorrentPayload("441", bytes)
            override suspend fun getMagnet(item: TorrentItem) = error("Unexpected magnet")
        }
        val events = java.util.concurrent.LinkedBlockingQueue<String>()
        val observer = object : ru.movieq.tv.ui.torrserver.TorrServerController.Callback {
            override fun onTorrServerActivityStarted() { events.add("accepted") }
            override fun onTorrServerCancelled() { events.add("cancelled") }
            override fun onTorrServerAppUnavailable() { events.add("missing") }
        }
        val intents = java.util.concurrent.CopyOnWriteArrayList<android.content.Intent>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val context = instrumentation.targetContext
        try {
            androidx.test.core.app.ActivityScenario.launch(ru.movieq.tv.debug.OfflineSearchDebugActivity::class.java).use { scenario ->
                lateinit var controller: ru.movieq.tv.ui.torrserver.TorrServerController
                scenario.onActivity { activity ->
                    controller = ru.movieq.tv.ui.torrserver.TorrServerController(activity, activity.root, scope,
                        TorrServerUseCase(source), vm, observer) { intent ->
                        intents.add(intent)
                        if (intents.size < 4) throw android.content.ActivityNotFoundException()
                    }
                    controller.openTorrent(item, WatchStatus.WATCHING)
                    controller.onCancelRequested()
                }
                assertEquals("cancelled", events.poll(5, TimeUnit.SECONDS))
                assertTrue(runBlocking { prefs.getTorrentLibraryAsync().isEmpty() })
                scenario.onActivity { controller.openTorrent(item, WatchStatus.WATCHING) }
                assertEquals("missing", events.poll(5, TimeUnit.SECONDS))
                assertTrue(runBlocking { prefs.getTorrentLibraryAsync().isEmpty() })
                scenario.onActivity {
                    controller.openTorrent(item, WatchStatus.WATCHED)
                    controller.openTorrent(item, WatchStatus.WATCHING)
                }
                assertEquals("accepted", events.poll(5, TimeUnit.SECONDS))
                runBlocking { withTimeout(5_000) { while (prefs.getLaunchedTorrentsAsync().isEmpty()) delay(20) } }
                assertEquals(4, intents.size)
                val sent = intents.last()
                assertNull(sent.`package`)
                assertTrue(sent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertArrayEquals(bytes, context.contentResolver.openInputStream(checkNotNull(sent.data))!!.use { it.readBytes() })
                assertEquals(listOf(item), runBlocking { prefs.getLaunchedTorrentsAsync() })
                assertEquals(WatchStatus.WATCHED, runBlocking { prefs.getTorrentLibraryAsync().single().watchStatus })
            }
        } finally { scope.cancel() }
    }

    @Test fun loginAndPasswordEditsPreserveEachOthersChanges() = isolated { prefs, _, _ ->
        runBlocking {
            prefs.saveRuTrackerCredentialsAsync("old-login", "old-password")
            coroutineScope {
                launch(Dispatchers.IO) { prefs.updateRuTrackerCredentialsAsync("new-login", null) }
                launch(Dispatchers.IO) { prefs.updateRuTrackerCredentialsAsync(null, "new-password") }
            }
            assertEquals("new-login", prefs.getRuTrackerLoginAsync())
            assertEquals("new-password", prefs.getRuTrackerPasswordAsync())

            prefs.updateRuTrackerCredentialsAsync(null, "")
            assertEquals("new-login", prefs.getRuTrackerLoginAsync())
            assertEquals("", prefs.getRuTrackerPasswordAsync())
        }
    }

    @Test fun storageFailureIsReportedWithoutSuccessAndTheNextSaveCanSucceed() = isolated { _, vm, store ->
        val before = vm.settingsState.value.torrServer
        val failed = CountDownLatch(1)
        var success = false
        store.failWrites = true
        instrumentation.runOnMainSync {
            vm.saveTorrServerSettings(before.copy(url = "http://127.0.0.1:12345"), onFailure = { failed.countDown() }) { success = true }
        }
        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertFalse(success)
        assertEquals(before, vm.settingsState.value.torrServer)
        assertEquals("Не удалось сохранить настройки воспроизведения", runBlocking { withTimeout(5000) { vm.errors.first() } })
        store.failWrites = false
        val saved = CountDownLatch(1)
        instrumentation.runOnMainSync { vm.saveTorrServerSettings(before.copy(url = "http://127.0.0.1:12346")) { saved.countDown() } }
        assertTrue(saved.await(5, TimeUnit.SECONDS))
        assertEquals("http://127.0.0.1:12346", vm.torrServerState.value.url)
    }

    @Test fun failedExitKeepsHistoryAndSuccessfulRetryClearsIt() = isolated { prefs, vm, store ->
        runBlocking {
            prefs.saveSearchSettingsAsync(prefs.getSearchSettingsAsync().copy(clearHistoryOnExit = true))
            prefs.saveSearchQueryAsync("retained on failure")
        }
        val failed = CountDownLatch(1)
        var finished = false
        store.failWrites = true
        instrumentation.runOnMainSync { vm.prepareForExit({ failed.countDown() }) { finished = true } }
        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertFalse(finished)
        assertTrue(runBlocking { prefs.getSearchHistoryAsync().isNotEmpty() })
        store.failWrites = false
        val ready = CountDownLatch(1)
        instrumentation.runOnMainSync { vm.saveSearchQuery("queued before exit"); vm.prepareForExit({ fail("Retry failed") }) { ready.countDown() } }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        assertTrue(runBlocking { prefs.getSearchHistoryAsync().isEmpty() })
    }

    @Test fun cachedTorrentSupportsMagnetOnlyOfflineWithoutDiscardingTheFile() = checkMode(TorrServerAddMode.MAGNET_ONLY, true)

    @Test fun favoritesKeepTheirFilesAcrossHistoryTrimmingAndUnpinning() = isolated { prefs, _, _ ->
        fun item(id: Int) = TorrentItem(title = "Saved $id", url = "https://rutracker.org/forum/viewtopic.php?t=$id",
            downloadUrl = "https://rutracker.org/forum/dl.php?t=$id")
        val pinned = item(111)
        val second = item(222)
        val bytes = "d4:infod4:name4:testee".toByteArray()
        runBlocking {
            prefs.saveSearchSettingsAsync(prefs.getSearchSettingsAsync().copy(maxLaunchedItems = 1))
            prefs.savePreparedTorrentAsync(pinned, SavedTorrent.Torrent(TorrentPayload("111", bytes)))
            prefs.setTorrentFavoriteAsync(pinned, true)
            prefs.savePreparedTorrentAsync(second, SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "B".repeat(40)))
            assertEquals(listOf(second), prefs.getLaunchedTorrentsAsync())
            val entries = prefs.getTorrentLibraryAsync()
            assertEquals(2, entries.size)
            assertEquals(TorrentStorageKind.FILE, entries.single { it.favorite }.storage)
            assertArrayEquals(bytes, (prefs.getSavedTorrentAsync(pinned) as SavedTorrent.Torrent).payload.bytes)
            assertEquals(1, prefs.getSearchSettingsAsync().maxLaunchedItems)
            prefs.setTorrentFavoriteAsync(pinned, false)
            assertEquals(listOf(pinned), prefs.getLaunchedTorrentsAsync())
            assertTrue(prefs.getSavedTorrentAsync(pinned) is SavedTorrent.Torrent)
            prefs.removeTorrentAsync(pinned)
            assertTrue(prefs.getTorrentLibraryAsync().isEmpty())
            assertNull(prefs.getSavedTorrentFileAsync(pinned))
        }
    }

    @Test fun failedLibraryMutationKeepsTheSavedEntryAndFile() = isolated { prefs, _, store ->
        val item = TorrentItem(title = "Retained", downloadUrl = "https://rutracker.org/forum/dl.php?t=333")
        runBlocking {
            prefs.savePreparedTorrentAsync(item, SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "C".repeat(40)))
            prefs.setTorrentFavoriteAsync(item, true)
            store.failWrites = true
            assertTrue(runCatching { prefs.removeTorrentAsync(item) }.isFailure)
            assertTrue(runCatching { prefs.setTorrentFavoriteAsync(item, false) }.isFailure)
            store.failWrites = false
            val entry = prefs.getTorrentLibraryAsync().single()
            assertTrue(entry.favorite)
            assertEquals(TorrentStorageKind.MAGNET, entry.storage)
            assertTrue(prefs.getSavedTorrentAsync(item) is SavedTorrent.Magnet)
        }
    }

    @Test fun rapidFavoriteTogglesUseTheLatestStoredState() = isolated { prefs, vm, _ ->
        val item = TorrentItem(title = "Bookmark", downloadUrl = "https://rutracker.org/forum/dl.php?t=445")
        val saved = CountDownLatch(2)
        val states = mutableListOf<Boolean>()
        instrumentation.runOnMainSync {
            repeat(2) {
                vm.toggleTorrentFavorite(item) { favorite ->
                    states.add(favorite)
                    saved.countDown()
                }
            }
        }
        assertTrue(saved.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(true, false), states)
        assertTrue(vm.searchState.value.library.isEmpty())
        assertTrue(runBlocking { prefs.getTorrentLibraryAsync().isEmpty() })
    }

    @Test fun unopenedFavoriteRemainsABookmarkAndUnpinningASavedFileRefreshesThePreview() = isolated { prefs, vm, _ ->
        val bookmark = TorrentItem(title = "Not opened", downloadUrl = "https://rutracker.org/forum/dl.php?t=444")
        val pinned = TorrentItem(title = "Pinned file", downloadUrl = "https://rutracker.org/forum/dl.php?t=555")
        val newer = TorrentItem(title = "Newer file", downloadUrl = "https://rutracker.org/forum/dl.php?t=666")
        val magnet = SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "D".repeat(40))
        runBlocking {
            prefs.setTorrentFavoriteAsync(bookmark, true)
            assertTrue(prefs.getLaunchedTorrentsAsync().isEmpty())
            assertEquals(TorrentStorageKind.NONE, prefs.getTorrentLibraryAsync().single().storage)
            prefs.setTorrentFavoriteAsync(bookmark, false)
            assertTrue(prefs.getTorrentLibraryAsync().isEmpty())
            prefs.saveSearchSettingsAsync(prefs.getSearchSettingsAsync().copy(maxLaunchedItems = 1))
            prefs.savePreparedTorrentAsync(pinned, magnet)
            prefs.setTorrentFavoriteAsync(pinned, true)
            prefs.savePreparedTorrentAsync(newer, magnet)
        }
        val unpinned = CountDownLatch(1)
        instrumentation.runOnMainSync { vm.toggleTorrentFavorite(pinned) { unpinned.countDown() } }
        assertTrue(unpinned.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(pinned), vm.searchState.value.results)
        assertFalse(vm.searchState.value.library.single().favorite)
    }
    @Test fun automaticModeStillOpensCachedTorrentOffline() = checkMode(TorrServerAddMode.TORRENT_THEN_MAGNET, false)
    @Test fun torrentOnlyCannotFallBackToAnAlreadyCachedMagnet() = checkMode(TorrServerAddMode.TORRENT_ONLY, false, savedAsMagnet = true)
    @Test fun magnetOnlyStillOpensAnAlreadyCachedMagnetOffline() = checkMode(TorrServerAddMode.MAGNET_ONLY, true, savedAsMagnet = true)

    private fun checkMode(mode: String, magnet: Boolean, savedAsMagnet: Boolean = false) = isolated { prefs, vm, _ ->
        val item = TorrentItem(title = "Offline torrent", url = "https://rutracker.org/forum/viewtopic.php?t=123",
            downloadUrl = "https://rutracker.org/forum/dl.php?t=123")
        val bytes = "d8:announce14:http://tracker4:infod4:name4:testee".toByteArray()
        val saved = if (savedAsMagnet) SavedTorrent.Magnet("magnet:?xt=urn:btih:" + "A".repeat(40))
            else SavedTorrent.Torrent(TorrentPayload("123", bytes))
        runBlocking { prefs.savePreparedTorrentAsync(item, saved) }
        assertEquals(saved.javaClass, runBlocking { prefs.getSavedTorrentAsync(item) }?.javaClass)
        val attempts = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { attempts.incrementAndGet(); throw IOException("Network forbidden") }.build()
        val client = RuTrackerTorrentClient(RuTrackerParser(), object : RuTrackerTorrentClient.SessionProvider {
            override fun getCookies() = ""
            override fun getUserAgent() = "test"
        }, http)
        try {
            val preparation = TorrentOpenPreparation(TorrServerUseCase(client))
            val outcome = runCatching { runBlocking {
                preparation.prepare(item, vm.settingsState.value.torrServer.copy(addMode = mode), prefs.getSavedTorrentAsync(item))
            } }
            if (savedAsMagnet && mode == TorrServerAddMode.TORRENT_ONLY) {
                assertTrue("Torrent-only silently used a cached magnet", outcome.isFailure)
                assertEquals(1, attempts.get())
                assertTrue(runBlocking { prefs.getSavedTorrentAsync(item) } is SavedTorrent.Magnet)
                return@isolated
            }
            val (opened, retained) = outcome.getOrThrow()
            assertEquals(if (magnet) SavedTorrent.Magnet::class.java else SavedTorrent.Torrent::class.java, opened.javaClass)
            assertEquals(saved.javaClass, retained.javaClass)
            assertEquals(0, attempts.get())
            if (opened is SavedTorrent.Magnet) {
                assertTrue(opened.value.startsWith("magnet:?xt=urn:btih:"))
                if (!savedAsMagnet) assertTrue(opened.value.contains("&tr=http%3A%2F%2Ftracker"))
            }
            runBlocking { vm.savePreparedTorrent(item, retained) }
            if (!savedAsMagnet) assertArrayEquals(bytes, (runBlocking { prefs.getSavedTorrentAsync(item) } as SavedTorrent.Torrent).payload.bytes)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }
}
