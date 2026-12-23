package ru.movieq.tv

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.data.source.hdrezka.SavedViewing
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.*
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.ui.main.ContinueWatching
import ru.movieq.tv.ui.main.TitleActions
import ru.movieq.tv.ui.main.TorrentCardContent
import java.util.UUID

class TitleLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()
    private val item = TorrentItem(title = "Очень длинное русское название ".repeat(6), url = "https://example.test/1")
    private val loader = object : PosterLoader {
        override val settings = MutableStateFlow(PosterSettings())
        override suspend fun load(item: TorrentItem, settings: PosterSettings): Bitmap? =
            when (item.size) {
                "wide" -> Bitmap.createBitmap(640, 100, Bitmap.Config.ARGB_8888)
                "small" -> Bitmap.createBitmap(12, 16, Bitmap.Config.ARGB_8888)
                "portrait" -> Bitmap.createBitmap(320, 480, Bitmap.Config.ARGB_8888)
                "broken" -> android.graphics.BitmapFactory.decodeByteArray(byteArrayOf(1), 0, 1)
                else -> null
            }?.apply { eraseColor(android.graphics.Color.RED) }
    }

    private fun show(content: @Composable () -> Unit) = compose.runOnUiThread {
        compose.activity.setContentView(ComposeView(compose.activity).apply { setContent(content) })
    }

    private fun press(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    @Test fun rendersTorrentCardWithThePlaybackActionFocused() {
        show {
            TorrentCardContent(TitleDetails.from(item.copy(size = "portrait")), loader, PosterSettings(),
                changed = {}, close = {}, play = {})
        }
        compose.onNodeWithText("Открыть в TorrServe").assertIsFocused()
        captureTitleCard("torrent")
    }

    @Test fun actionsStayVisibleWithLongTextAndOptionalTrailer() {
        var trailer by mutableStateOf<String?>(null)
        show {
            val posterSettings by loader.settings.collectAsState()
            TorrentCardContent(TitleDetails(item, "Фильм", 2024, "Описание ".repeat(120), trailer = trailer),
                loader, posterSettings, {}, {}, {})
        }
        val panel = hasAnyAncestor(hasTestTag("title-card"))
        val primary = compose.onNode(hasText("Открыть в TorrServe") and panel)
        for (withTrailer in listOf(false, true)) {
            if (withTrailer) compose.runOnIdle { trailer = "https://youtu.be/12345678901" }
            primary.assertIsFocused().assertHeightIsAtLeast(48.dp)
            val bounds = primary.getUnclippedBoundsInRoot()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithTag("title-more").assertIsFocused().assertHeightIsAtLeast(44.dp)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            val actions = listOf("Смотрю", "Избранное", "В библиотеку", "Искать в другом источнике") +
                (if (withTrailer) listOf("Трейлер") else emptyList()) + "Назад"
            for ((index, name) in actions.withIndex()) {
                if (index > 0) press(KeyEvent.KEYCODE_DPAD_DOWN)
                val node = compose.onNode(hasText(name, substring = true) and isFocused())
                node.assertIsFocused().assertIsDisplayed().assertHeightIsAtLeast(44.dp)
                assertEquals(node.fetchSemanticsNode().size.height.toFloat(), node.fetchSemanticsNode().boundsInRoot.height, 1f)
                assertEquals(bounds, primary.getUnclippedBoundsInRoot())
            }
            press(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("title-more").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
        }
    }

    @Test fun cancellingSourceSelectionReturnsFocusToTheSearchAction() {
        show {
            val posterSettings by loader.settings.collectAsState()
            TorrentCardContent(TitleDetails(item, "Фильм", 2024), loader, posterSettings, {}, {}, {})
        }
        compose.onNodeWithText("Открыть в TorrServe").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("related-JacRed").assertIsFocused().assertHeightIsAtLeast(44.dp)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("related-HDRezka").assertIsFocused().assertHeightIsAtLeast(44.dp)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Искать в другом источнике").assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("title-more").assertIsFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun cardCanSaveAndChangeWatchStatusAndFolderWithoutPlayback() {
        val suffix = UUID.randomUUID().toString().take(8)
        val film = TorrentItem(title = "Фильм $suffix", url = "https://example.test/films/$suffix.html",
            source = TorrentSource.HD_REZKA, genres = "Драма")
        val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        val folder = "Подборка $suffix"
        val folderId = runBlocking { preferences.saveFolder(null, folder) }
        var changes by mutableIntStateOf(0)
        try {
            show { Column { TitleActions(TitleDetails.from(film)) { changes++ } } }
            val watching = compose.onNodeWithText("Смотрю")
            watching.assertIsNotSelected().performClick()
            compose.waitUntil(5_000) { changes == 1 }
            compose.waitUntilAtLeastOneExists(hasText("Смотрю") and isSelected(), 5_000)
            watching.performClick()
            compose.waitUntil(5_000) { changes == 2 }
            compose.waitUntilAtLeastOneExists(hasText("Смотрю") and isNotSelected(), 5_000)
            val action = compose.onNodeWithText("В библиотеку")
            action.performClick()
            compose.waitUntilAtLeastOneExists(hasText("В избранное"), 5_000)
            compose.onNodeWithText("В избранное").performClick()
            compose.waitUntil(5_000) { changes == 3 }
            compose.waitUntilAtLeastOneExists(hasText("Избранное") and isSelected(), 5_000)
            action.performClick()
            compose.waitUntilAtLeastOneExists(hasText("Просмотрено"), 5_000)
            compose.onNodeWithText("Просмотрено").performClick()
            compose.waitUntil(5_000) { changes == 4 }
            action.performClick()
            compose.waitUntilAtLeastOneExists(hasText("Просмотрено") and isFocused(), 5_000)
            val folderAction = hasText("В папку «$folder»") and isFocused()
            val optionCount = compose.onAllNodes(hasText("В папку «", substring = true)).fetchSemanticsNodes().size
            for (step in 0 until 3 + optionCount) {
                if (compose.onAllNodes(folderAction).fetchSemanticsNodes().isNotEmpty()) break
                press(KeyEvent.KEYCODE_DPAD_DOWN)
            }
            compose.onNode(folderAction).assertIsDisplayed()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) { changes == 5 }
            runBlocking {
                val saved = preferences.getTorrentLibraryAsync().single { it.item.url == film.url }
                assertEquals(WatchStatus.WATCHED, saved.watchStatus)
                assertTrue(saved.favorite)
                assertEquals(setOf(folderId), saved.folderIds)
                assertEquals("Драма", saved.item.genres)
                assertTrue(preferences.getLaunchedTorrentsAsync().none { it.url == film.url })
            }
            watching.performClick()
            compose.waitUntil(5_000) { changes == 6 }
            compose.waitUntilAtLeastOneExists(hasText("Смотрю") and isSelected(), 5_000)
            runBlocking {
                val saved = preferences.getTorrentLibraryAsync().single { it.item.url == film.url }
                assertEquals(WatchStatus.WATCHING, saved.watchStatus)
                assertTrue(saved.favorite)
                assertEquals(setOf(folderId), saved.folderIds)
            }
            action.performClick()
            compose.waitUntilAtLeastOneExists(hasText("Убрать из избранного"), 5_000)
            compose.onNodeWithText("Убрать из избранного").performClick()
            compose.waitUntil(5_000) { changes == 7 }
            compose.waitUntilAtLeastOneExists(hasText("Избранное") and isNotSelected(), 5_000)
            runBlocking {
                val saved = preferences.getTorrentLibraryAsync().single { it.item.url == film.url }
                assertFalse(saved.favorite)
                assertEquals(WatchStatus.WATCHING, saved.watchStatus)
                assertEquals(setOf(folderId), saved.folderIds)
            }
        } finally {
            runBlocking {
                preferences.removeTorrentAsync(film)
                preferences.removeFolder(folderId)
            }
        }
    }

    @Test fun localArtworkAndProgressKeepTheFeedStable() {
        var count by mutableStateOf(2)
        var compact by mutableStateOf(true)
        var viewing by mutableStateOf(SavedViewing(item, 0, 0))
        show { ContinueWatching(viewing, loader, compact, Modifier, 0, count) {} }
        val action = compose.onNodeWithTag("continue-watching-play")
        val feed = compose.onNodeWithTag("continue-watching")
        val poster = compose.onNodeWithTag("torrent-poster")
        for (mode in listOf(true, false)) {
            compose.runOnIdle { compact = mode }
            val bounds = feed.getUnclippedBoundsInRoot()
            val button = action.assertHeightIsAtLeast(44.dp).getUnclippedBoundsInRoot()
            val frame = poster.getUnclippedBoundsInRoot()
            for (shape in listOf("wide", "portrait", "small", "broken")) {
                compose.runOnIdle {
                    viewing = if (shape == "broken") SavedViewing(item.copy(size = shape, title = "Фильм"), 0, 0)
                    else SavedViewing(item.copy(size = shape, source = TorrentSource.HD_REZKA,
                        episode = LibraryEpisode(2, 4)), 12000, 54000)
                }
                assertEquals(bounds, feed.getUnclippedBoundsInRoot())
                assertEquals(button, action.getUnclippedBoundsInRoot())
                assertEquals(frame, poster.getUnclippedBoundsInRoot())
                if (shape == "broken") {
                    compose.onNodeWithTag("torrent-poster-image").assertDoesNotExist()
                    compose.onNodeWithText("Через TorrServe").assertIsDisplayed()
                } else {
                    // UI automation can return the previous frame while the compositor catches up.
                    compose.onNodeWithTag("torrent-poster-image").assertIsDisplayed()
                    val rect = poster.fetchSemanticsNode().boundsInWindow
                    compose.waitUntil(3_000) {
                        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                        try {
                            fun redAt(x: Float, y: Float) = android.graphics.Color.red(
                                image.getPixel(x.toInt(), y.toInt())
                            ) > 230
                            redAt(rect.center.x, rect.center.y) &&
                                redAt(rect.center.x, rect.top + rect.height / 4) == (shape == "portrait") &&
                                redAt(rect.left + rect.width / 4, rect.center.y) == (shape != "small")
                        } finally {
                            image.recycle()
                        }
                    }
                    compose.onNodeWithText("Сезон 2 · Серия 4", substring = true).assertIsDisplayed()
                }
            }
        }
        compose.runOnIdle {
            count = 1
            viewing = SavedViewing(item.copy(source = TorrentSource.HD_REZKA), 0, 0)
        }
        compose.onNodeWithText("С начала").assertIsDisplayed()
        compose.onNodeWithText("‹", substring = true).assertDoesNotExist()
        compose.runOnIdle { loader.settings.value = PosterSettings(enabled = false) }
        poster.assertDoesNotExist()
    }
}
