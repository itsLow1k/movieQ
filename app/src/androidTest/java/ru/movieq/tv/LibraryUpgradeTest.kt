package ru.movieq.tv

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.SavedTorrent
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import ru.movieq.tv.domain.model.TorrentSource

/** Explicit opt-in on a disposable emulator. Install each build with adb install -r between calls. */
class LibraryUpgradeTest {
    @Test fun retainedDataAcrossBuilds() {
        val phase = InstrumentationRegistry.getArguments().getString("libraryFixture")
        assumeTrue(phase in listOf("seed", "update", "rollback"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = AppPreferences(context)
        val progress = HdRezkaProgress(context)
        val item = TorrentItem(title = "Fixture", url = "https://rutracker.org/forum/viewtopic.php?t=812301")
        val bytes = "d8:announce14:http://tracker4:infod4:name4:testee".toByteArray()
        val key = TorrentHistoryStore.itemKey(TorrentItem(title = "Series", source = TorrentSource.HD_REZKA,
            url = "https://fixture.invalid/series/34", episode = LibraryEpisode(2, 1)))
        runBlocking {
            if (phase == "seed") {
                prefs.saveSelectedSource(SourceSearchMode.JACRED)
                prefs.saveSearchSettingsAsync(prefs.getSearchSettingsAsync().copy(maxHistoryItems = 11))
                prefs.savePreparedTorrentAsync(item, SavedTorrent.Torrent(TorrentPayload("812301", bytes)))
                prefs.setTorrentFavoriteAsync(item, true)
                progress.save(key, 18000, 100000)
            }
            assertEquals(SourceSearchMode.JACRED, prefs.selectedSource)
            assertEquals(11, prefs.getSearchSettingsAsync().maxHistoryItems)
            assertTrue(prefs.getTorrentLibraryAsync().any { it.item == item && it.favorite })
            assertArrayEquals(bytes, (prefs.getSavedTorrentAsync(item) as SavedTorrent.Torrent).payload.bytes)
            assertEquals(if (phase == "rollback") 24000L else 18000L, progress.position(key))
            if (phase == "update") {
                prefs.savePreparedTorrentAsync(item, SavedTorrent.Torrent(TorrentPayload("812301", bytes)))
                progress.save(key, 24000, 100000)
            }
        }
    }
}
