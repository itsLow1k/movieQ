package ru.movieq.tv.data.source.rutracker

import org.junit.Assert.*
import org.junit.Test

class TorrentMetainfoTest {
    @Test fun magnetCollectsDistinctTrackersFromNestedAnnounceLists() {
        val bytes = "d8:announce14:http://tracker13:announce-listll14:http://tracker13:udp://trackeree4:infodee".toByteArray()
        val magnet = TorrentMetainfo.toMagnet(bytes, "test")
        assertEquals(2, Regex("&tr=").findAll(magnet).count())
        assertTrue(magnet.contains("&tr=http%3A%2F%2Ftracker"))
        assertTrue(magnet.contains("&tr=udp%3A%2F%2Ftracker"))
    }

    @Test fun magnetHashesOnlyTheOriginalInfoBytesAndPreservesTrackerUrls() {
        val info = "d4:name4:test6:pieces20:".toByteArray() + ByteArray(20) { it.toByte() } + "e".toByteArray()
        val tracker = "https://tracker.invalid/announce?passkey=test&uid=1"
        val announce = "d8:announce${tracker.length}:$tracker".toByteArray()
        val bytes = announce + "4:info".toByteArray() + info + "e".toByteArray()
        val expected = java.security.MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02X".format(it) }
        val magnet = TorrentMetainfo.toMagnet(bytes, "Тест & 1080p")
        assertTrue(magnet.startsWith("magnet:?xt=urn:btih:$expected&dn="))
        assertTrue(magnet.contains("&tr=" + java.net.URLEncoder.encode(tracker, "UTF-8")))
        assertFalse(magnet.contains("&uid=1"))
    }

    @Test fun magnetConversionRejectsTruncatedOrMissingInfo() {
        for (invalid in listOf("d8:announce4:test", "d4:info4:teste", "d4:infodeeTRAILER")) {
            try { TorrentMetainfo.toMagnet(invalid.toByteArray(), "test"); fail("Malformed metainfo accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun privateTorrentWithLateInfoAndBinaryPiecesIsAccepted() {
        val comment = "x".repeat(200)
        val bytes = ("d7:comment200:" + comment + "4:infod4:name4:test6:pieces20:").toByteArray() +
            ByteArray(20) { it.toByte() } + "ee".toByteArray()
        assertTrue(RuTrackerTorrentClient.looksLikeTorrent(bytes))
        for (cut in bytes.indices) assertFalse("truncation at $cut", TorrentMetainfo.isValid(bytes.copyOf(cut)))
    }

    @Test fun invalidMetainfoCannotBeMistakenForAFileJustBecauseItHasAnAnnouncePrefix() {
        listOf("d8:announce4:test", "d8:announce4:testee", "d4:info4:teste", "d4:infodeeTRAILER",
            "d4:info999999999999999999999999999999:x", "<html>Login required</html>",
            "d4:info" + "l".repeat(70) + "e".repeat(71)).forEach {
            assertFalse(it.take(80), TorrentMetainfo.isValid(it.toByteArray()))
        }
    }
}
