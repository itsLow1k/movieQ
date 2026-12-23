package ru.movieq.tv

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.config.JacRedServers
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.source.jacred.JacRedClient
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.poster.*
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.search.SearchResultsView

/** Explicit real-network opt-in; settings and search history are not changed. */
class KinopoiskLivePosterTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()

    @Test fun realJacRedReleasesLoadKinopoiskPostersWithOneMetadataCall() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveKinopoisk") == "1")
        val services = PosterServices.get(compose.activity)
        val effectiveSettings = runBlocking { withTimeout(5000) { services.settings.first { it.kinopoiskKey.isNotEmpty() } } }
            .copy(provider = PosterProvider.KINOPOISK, enabled = true)
        val items = runBlocking { withTimeout(45_000) { JacRedClient(JacRedServers.DEFAULT_URL).search("Spider Man 2") } }
            .filter { PosterQuery.from(it)?.year == 2004 }
            .groupBy { PosterQuery.from(it)!!.identity }.values.maxByOrNull { it.size }.orEmpty().take(3)
        assertEquals("Need three actual releases of the same film", 3, items.size)
        val quota = File(compose.activity.filesDir, "poster-quota-v1/${posterDigest(effectiveSettings.credential)}.quota")
        fun used() = if (!quota.isFile) 0 else DataInputStream(quota.inputStream()).use { it.readInt(); it.readLong(); it.readInt() }
        val before = used()
        val loader = object : PosterLoader {
            override val settings = MutableStateFlow(effectiveSettings)
            override suspend fun load(item: TorrentItem, settings: PosterSettings) = services.load(item, settings)
        }
        lateinit var view: SearchResultsView
        compose.runOnUiThread {
            view = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(), object : SearchResultsView.Callback {
                override fun onCloseRequested() = Unit
                override fun onCancelSearchRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) = Unit
            }, loader)
            view.showResults("Кинопоиск · реальная выдача JacRed", items, null)
        }
        try {
            try {
                compose.waitUntil(45_000) { compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().size == 3 }
            } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("Kinopoisk loaded fewer than 3 posters; ${services.problem.value}", error)
            }
            assertTrue("Duplicate releases consumed extra metadata calls", used() - before <= 1)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()!!
            File(compose.activity.filesDir, "review-kinopoisk-live.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
            File(compose.activity.filesDir, "review-kinopoisk-live.txt").writeText("posters=3\nmetadataCalls=${used() - before}\n")
        } finally { compose.runOnUiThread { view.dismiss() } }
    }
}
