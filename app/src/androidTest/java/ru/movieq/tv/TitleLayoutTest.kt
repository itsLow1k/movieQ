package ru.movieq.tv

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.data.source.hdrezka.SavedViewing
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.*
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.ui.main.ContinueWatching
import ru.movieq.tv.ui.main.TorrentCardContent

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
            val actions = listOf("избранно", "Искать в другом источнике") +
                (if (withTrailer) listOf("Трейлер") else emptyList()) + "Назад"
            for (name in actions) {
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                val node = compose.onNode(hasText(name, substring = true) and panel)
                node.assertIsFocused().assertIsDisplayed().assertHeightIsAtLeast(44.dp)
                assertEquals(node.fetchSemanticsNode().size.height.toFloat(), node.fetchSemanticsNode().boundsInRoot.height, 1f)
                assertEquals(bounds, primary.getUnclippedBoundsInRoot())
            }
            repeat(actions.size) { press(KeyEvent.KEYCODE_DPAD_UP) }
        }
    }

    @Test fun cancellingSourceSelectionReturnsFocusToTheSearchAction() {
        show {
            val posterSettings by loader.settings.collectAsState()
            TorrentCardContent(TitleDetails(item, "Фильм", 2024), loader, posterSettings, {}, {}, {})
        }
        compose.onNodeWithText("Открыть в TorrServe").assertIsFocused()
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("related-JacRed").assertIsFocused().assertHeightIsAtLeast(44.dp)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("related-HDRezka").assertIsFocused().assertHeightIsAtLeast(44.dp)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Искать в другом источнике").assertIsFocused()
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
