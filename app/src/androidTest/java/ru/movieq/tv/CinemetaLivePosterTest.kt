package ru.movieq.tv

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.search.SearchResultsView
import java.io.File

/** Explicit network opt-in: am instrument -e livePosters 1 -e class ru.movieq.tv.CinemetaLivePosterTest … */
class CinemetaLivePosterTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()

    @Test fun keylessPostersLoadThroughTheRealAndroidClientAndDecoder() {
        assumeTrue("Opt-in live Android network check", InstrumentationRegistry.getArguments().getString("livePosters") == "1")
        val services = PosterServices.get(compose.activity)
        val loader = object : ru.movieq.tv.data.poster.PosterLoader {
            override val settings = kotlinx.coroutines.flow.MutableStateFlow(PosterSettings())
            override suspend fun load(item: TorrentItem, settings: PosterSettings) = services.load(item, settings)
        }
        lateinit var view: SearchResultsView
        compose.runOnUiThread {
            view = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(), object : SearchResultsView.Callback {
                override fun onCloseRequested() = Unit
                override fun onCancelSearchRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) = Unit
            }, loader)
            view.showResults("Cinemeta · без ключа", listOf(
                TorrentItem(title = "Дюна / Dune (2021) WEB-DL 1080p", url = "local:live-dune", seeds = "3"),
                TorrentItem(title = "Матрица / The Matrix (1999) BDRip", url = "local:live-matrix", seeds = "2"),
                TorrentItem(title = "Пацаны / The Boys [Сезон: 1] (2019) WEB-DL", url = "local:live-boys", seeds = "1")
            ), null)
        }
        try {
            try {
                compose.waitUntil(35_000) { compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().size == 3 }
            } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("Loaded ${compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().size}/3; ${services.problem.value}", error)
            }
            assertTrue(services.problem.value.orEmpty(), compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().size == 3)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()!!
            File(instrumentation.targetContext.filesDir, "review-cinemeta-live.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
        } finally { compose.runOnUiThread { view.dismiss() } }
    }
}
