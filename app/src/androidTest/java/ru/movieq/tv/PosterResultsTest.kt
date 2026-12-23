package ru.movieq.tv

import android.graphics.Bitmap
import android.graphics.Color
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.domain.model.LibraryEpisode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.search.SearchResultsView
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class PosterResultsTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun recentSeriesUsesTheCatalogPosterAcrossEpisodesAndMirrorsOnlyForTheSamePath() = runBlocking {
        val posters = PosterServices.get(compose.activity)
        val path = "/series/fixture-113.html"
        val item = TorrentItem(title = "Озеро", source = TorrentSource.HD_REZKA, url = "https://mirror.test$path",
            episode = LibraryEpisode(1, 3))
        val bitmap = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        posters.rememberCatalogPoster(path, bitmap)
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
        val settings = PosterSettings()
        val pixel = requireNotNull(posters.home.load(item, settings)).getPixel(0, 0)
        assertTrue(Color.red(pixel) > 240 && Color.green(pixel) < 15 && Color.blue(pixel) < 15)
        assertNull(posters.home.load(item.copy(url = "https://mirror.test/series/fixture-114.html"), settings))
        assertNull(posters.home.load(item, settings.copy(enabled = false)))
    }

    private class Loader : PosterLoader {
        override val settings = MutableStateFlow(PosterSettings(enabled = false))
        val result = CompletableDeferred<Bitmap?>()
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        override suspend fun load(item: TorrentItem, settings: PosterSettings): Bitmap? {
            started.incrementAndGet()
            try { return result.await() }
            finally { if (!result.isCompleted) cancelled.incrementAndGet() }
        }
    }

    @Test fun asynchronousPosterKeepsRowHeightFocusAndActivationForAllSources() {
        val loader = Loader()
        var selected: TorrentItem? = null
        val rows = listOf(
            TorrentItem(title = "Матрица (1999)", url = "local:html", seeds = "3"),
            TorrentItem(title = "Дюна (2021)", url = "local:jacred", seeds = "2", source = ru.movieq.tv.domain.model.TorrentSource.JACRED, tracker = "rutor"),
            TorrentItem(title = "Интерстеллар (2014)", url = "local:poster", seeds = "1", magnetUrl = "magnet:?xt=urn:btih:" + "A".repeat(40))
        )
        lateinit var view: SearchResultsView
        compose.runOnUiThread {
            view = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(), object : SearchResultsView.Callback {
                override fun onCloseRequested() = Unit
                override fun onCancelSearchRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) { selected = item }
            }, loader)
            view.showResults("Кино", rows, null)
        }
        compose.onNodeWithText(rows[0].title).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        val before = compose.onNodeWithText(rows[0].title).fetchSemanticsNode().boundsInRoot
        loader.settings.value = PosterSettings()
        compose.waitUntil(5000) { loader.started.get() >= 3 }
        compose.onNodeWithText(rows[0].title).assertIsFocused()
        val pending = compose.onNodeWithText(rows[0].title).fetchSemanticsNode().boundsInRoot
        assertEquals("Short rows must not grow to fit posters", before.height, pending.height, 1f)
        compose.onAllNodesWithTag("torrent-poster", useUnmergedTree = true).assertCountEquals(3)
        repeat(3) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        }
        compose.onNodeWithText(rows[0].title).assertIsFocused()
        val bitmap = Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 100, 160)) }
        loader.result.complete(bitmap)
        compose.waitUntil(5000) { compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().size == 3 }
        val loaded = compose.onNodeWithText(rows[0].title).fetchSemanticsNode().boundsInRoot
        assertEquals(pending, loaded)
        compose.onNodeWithText(rows[0].title).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(rows[1].title).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(rows[1].copy(searchQuery = "Кино"), selected) }
        val screenshot = instrumentation.uiAutomation.takeScreenshot()!!
        File(instrumentation.targetContext.filesDir, "review-posters.png").outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
        compose.runOnUiThread { view.dismiss() }
    }

    @Test fun closingResultsCancelsSuspendedPosterWork() {
        val loader = Loader().apply { settings.value = PosterSettings() }
        lateinit var view: SearchResultsView
        compose.runOnUiThread {
            view = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(), object : SearchResultsView.Callback {
                override fun onCloseRequested() = Unit
                override fun onCancelSearchRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) = Unit
            }, loader)
            view.showResults("Матрица", listOf(TorrentItem(title = "Матрица (1999)", url = "local:1")), null)
        }
        compose.waitUntil(5000) { loader.started.get() > 0 }
        val initial = loader.started.get()
        loader.settings.value = PosterSettings(PosterProvider.KINOPOISK, kinopoiskKey = "fake-kp")
        compose.waitUntil(5000) { loader.cancelled.get() > 0 && loader.started.get() > initial }
        val beforeDisable = loader.cancelled.get()
        loader.settings.value = loader.settings.value.copy(enabled = false)
        compose.waitUntil(5000) { loader.cancelled.get() > beforeDisable }
        compose.onAllNodesWithTag("torrent-poster", useUnmergedTree = true).assertCountEquals(0)
        assertEquals(PosterProvider.KINOPOISK, loader.settings.value.provider)
        loader.settings.value = loader.settings.value.copy(enabled = true)
        compose.waitUntil(5000) { loader.started.get() >= 3 }
        val beforeClose = loader.cancelled.get()
        compose.runOnUiThread { view.dismiss() }
        compose.waitUntil(5000) { loader.cancelled.get() > beforeClose }
    }

    @Test fun shortLongAndMissingPostersHaveIdenticalFramesAndImageBounds() {
        val portrait = Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 100, 160)) }
        val landscape = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(140, 70, 80)) }
        val rows = listOf(
            TorrentItem(title = "Матрица (1999)", url = "local:short", seeds = "3"),
            TorrentItem(title = "Очень длинное название фильма с подробностями ".repeat(4), url = "local:long", seeds = "2"),
            TorrentItem(title = "Нет постера (2020)", url = "local:missing", seeds = "1")
        )
        val loader = object : PosterLoader {
            override val settings = MutableStateFlow(PosterSettings())
            override suspend fun load(item: TorrentItem, settings: PosterSettings): Bitmap? = when (item.url) {
                "local:short" -> portrait
                "local:long" -> landscape
                else -> null
            }
        }
        lateinit var view: SearchResultsView
        compose.runOnUiThread {
            view = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(), object : SearchResultsView.Callback {
                override fun onCloseRequested() = Unit
                override fun onCancelSearchRequested() = Unit
                override fun onTorrentSelected(item: TorrentItem?) = Unit
            }, loader)
            view.showResults("Проверка размеров", rows, null)
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        val frames = compose.onAllNodesWithTag("torrent-poster", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(3, frames.size)
        val density = compose.activity.resources.displayMetrics.density
        frames.forEach {
            assertEquals(44f * density, it.boundsInRoot.width, 1f)
            assertEquals(66f * density, it.boundsInRoot.height, 1f)
        }
        compose.onAllNodesWithTag("torrent-poster-image", useUnmergedTree = true).fetchSemanticsNodes().forEach {
            assertEquals(frames.first().boundsInRoot.width, it.boundsInRoot.width, 1f)
            assertEquals(frames.first().boundsInRoot.height, it.boundsInRoot.height, 1f)
        }
        val short = compose.onNodeWithText(rows[0].title).fetchSemanticsNode().boundsInRoot
        val long = compose.onNodeWithText(rows[1].title).fetchSemanticsNode().boundsInRoot
        assertTrue("Test must cover rows of different heights", long.height > short.height)
        val screenshot = instrumentation.uiAutomation.takeScreenshot()!!
        File(instrumentation.targetContext.filesDir, "review-posters-fixed.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
        compose.runOnUiThread { view.dismiss() }
    }
}
