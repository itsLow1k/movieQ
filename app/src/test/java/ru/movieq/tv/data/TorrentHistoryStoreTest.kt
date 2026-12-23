package ru.movieq.tv.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentPayload
import java.io.File

class TorrentHistoryStoreTest {
    @Test fun cardKeysKeepReleasesAndEpisodesSeparate() {
        val a = item(1)
        val b = item(2).copy(title = a.title)
        org.junit.Assert.assertNotEquals(TorrentHistoryStore.libraryKey(a), TorrentHistoryStore.libraryKey(b))
        val film = a.copy(source = ru.movieq.tv.domain.model.TorrentSource.HD_REZKA, url = "https://a.org/movie")
        val episode = film.copy(url = "https://b.org/movie", episode = ru.movieq.tv.domain.model.LibraryEpisode(1, 2))
        org.junit.Assert.assertEquals(TorrentHistoryStore.libraryKey(film), TorrentHistoryStore.libraryKey(episode))
        org.junit.Assert.assertNotEquals(TorrentHistoryStore.itemKey(film), TorrentHistoryStore.itemKey(episode))
    }

    @Test fun reconciliationKeepsTrackerHintsFromLegacyBase32Files() {
        val directory = temporary.newFolder()
        val store = TorrentHistoryStore(directory)
        val oldHash = "VK".repeat(16)
        val full = "magnet:?xt=urn:btih:$oldHash&tr=https%3A%2F%2Ftracker.example"
        File(directory, "magnet-$oldHash.magnet").writeText(full)
        val item = item(1).copy(source = ru.movieq.tv.domain.model.TorrentSource.JACRED, magnetUrl = magnet)
        store.retain(listOf(item))
        assertEquals(full, (store.read(item) as SavedTorrent.Magnet).value)
        assertEquals("${store.key(item)}.magnet", directory.list()!!.single())
    }

    @Test fun freshSearchUpgradesLegacyBareMagnetWithoutChangingItsIdentity() {
        val store = TorrentHistoryStore(temporary.newFolder())
        val old = item(1).copy(source = ru.movieq.tv.domain.model.TorrentSource.JACRED, magnetUrl = magnet)
        val full = "$magnet&tr=udp%3A%2F%2Ftracker.example%3A80&dn=Sintel"
        store.save(old, SavedTorrent.Magnet(magnet))
        val fresh = old.copy(magnetUrl = full)
        assertEquals(store.key(old), store.key(fresh))
        val upgraded = store.read(fresh) as SavedTorrent.Magnet
        assertEquals(full, upgraded.value)
        store.save(fresh, upgraded)
        assertEquals(full, (store.read(old) as SavedTorrent.Magnet).value)
    }
    @get:Rule val temporary = TemporaryFolder()
    private val bytes = "d8:announce14:http://tracker4:infod4:name4:testee".toByteArray()
    private val magnet = "magnet:?xt=urn:btih:" + "A".repeat(40)
    private fun item(id: Int) = TorrentItem(title = "Torrent $id",
        url = "https://rutracker.org/forum/viewtopic.php?t=$id",
        downloadUrl = "https://rutracker.org/forum/dl.php?t=$id")

    @Test fun fileSurvivesStoreRecreationAndReadsWithoutNetwork() {
        val directory = temporary.newFolder()
        TorrentHistoryStore(directory).save(item(1), SavedTorrent.Torrent(TorrentPayload("1", bytes)))
        val reopened = TorrentHistoryStore(directory).read(item(1)) as SavedTorrent.Torrent
        assertArrayEquals(bytes, reopened.payload.bytes)
    }

    @Test fun embeddedJacRedMagnetIsAnOfflineCopyAndDoesNotCollideWithTrackerTopic() {
        val store = TorrentHistoryStore(temporary.newFolder())
        val jacred = item(1).copy(source = ru.movieq.tv.domain.model.TorrentSource.JACRED,
            url = "https://foreign.example/forum/viewtopic.php?t=1", downloadUrl = "", magnetUrl = magnet)
        assertNotEquals(store.key(item(1)), store.key(jacred))
        assertEquals(TorrentStorageKind.MAGNET, store.storageKind(jacred))
        assertEquals(magnet, (store.read(jacred) as SavedTorrent.Magnet).value)
        assertEquals(TorrentStorageKind.NONE, store.storageKind(jacred.copy(magnetUrl = "invalid")))
    }

    @Test fun evictedEntriesAndTemporaryFilesAreDeleted() {
        val directory = temporary.newFolder()
        val store = TorrentHistoryStore(directory)
        (1..5).forEach { store.save(item(it), SavedTorrent.Torrent(TorrentPayload("$it", bytes))) }
        File(directory, "interrupted.torrent.tmp").writeText("unfinished")
        store.retain(listOf(item(5), item(4)))
        assertEquals(setOf("topic-5.torrent", "topic-4.torrent"), directory.list()!!.toSet())
        assertNull(store.read(item(1)))
        store.retain(emptyList())
        assertTrue(directory.list()!!.isEmpty())
    }

    @Test fun magnetIsPersistentAndUpgradingToTorrentRemovesMagnet() {
        val directory = temporary.newFolder()
        val store = TorrentHistoryStore(directory)
        store.save(item(1), SavedTorrent.Magnet(magnet))
        assertEquals(magnet, (TorrentHistoryStore(directory).read(item(1)) as SavedTorrent.Magnet).value)
        store.save(item(1), SavedTorrent.Torrent(TorrentPayload("1", bytes)))
        assertTrue(store.read(item(1)) is SavedTorrent.Torrent)
        assertEquals(listOf("topic-1.torrent"), directory.list()!!.toList())
    }

    @Test fun invalidCachedMagnetUsesTheLinkFromTheResult() {
        val directory = temporary.newFolder()
        val store = TorrentHistoryStore(directory)
        val result = item(1).copy(magnetUrl = magnet)
        File(directory, "topic-1.magnet").writeText("incomplete")

        assertEquals(magnet, (store.read(result) as SavedTorrent.Magnet).value)
        assertNull(store.read(item(1)))
    }

    @Test fun reopeningSameTopicDoesNotAccumulateFiles() {
        val directory = temporary.newFolder()
        val store = TorrentHistoryStore(directory)
        repeat(5) { store.save(item(1), SavedTorrent.Torrent(TorrentPayload("1", bytes))) }
        val sameTopic = item(1).copy(url = item(1).url + "&start=20", downloadUrl = "")
        assertEquals(store.key(item(1)), store.key(sameTopic))
        assertTrue(store.read(sameTopic) is SavedTorrent.Torrent)
        assertEquals(1, directory.list()!!.size)
    }

    @Test fun failedDownloadHtmlIsNeverSavedAsTorrent() {
        val directory = temporary.newFolder()
        val store = TorrentHistoryStore(directory)
        try {
            store.save(item(1), SavedTorrent.Torrent(TorrentPayload("1", "<html>Login required</html>".toByteArray())))
            fail("HTML should be rejected")
        } catch (_: IllegalArgumentException) {
            assertNull(store.read(item(1)))
            assertTrue(directory.list()!!.isEmpty())
        }
    }
}
