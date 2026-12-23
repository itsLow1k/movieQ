package ru.movieq.tv

import android.graphics.Bitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.search.TorrentSorter
import ru.movieq.tv.ui.search.SearchResultsView
import java.io.File

class SearchResultsLayoutTest {
    @Test fun filtersHideUnsupportedAndMissingFieldsAndKeepRemoteNavigation() {
        val movie = TorrentItem(title = "Фильм 1080p", url = "local:1", seeds = "3", size = "1 GB")
        show("Фильм", listOf(movie))
        compose.onNodeWithText("Фильтры", substring = false).performClick()
        compose.onNodeWithText("Качество", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Трекер", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Год выхода", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Формат видео", substring = false).assertDoesNotExist()
        compose.onNodeWithText("JacRed", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Готово", substring = false).performClick()
        compose.runOnUiThread {
            results.showResults("Фильм", listOf(movie.copy(source = ru.movieq.tv.domain.model.TorrentSource.JACRED, tracker = "kinozal")), null)
        }
        compose.onNodeWithText("Фильтры", substring = false).performClick()
        compose.onNodeWithTag("filter-TRACKER:any").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Год выхода", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Формат видео", substring = false).assertDoesNotExist()
        compose.onNodeWithText("JacRed", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("filter-TRACKER:any").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Готово", substring = false).assertIsFocused()
    }
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()
    private lateinit var results: SearchResultsView
    private var retried: String? = null
    private var closed = false

    private fun show(query: String, items: List<TorrentItem>, error: String? = null, warning: String? = null) {
        compose.runOnUiThread {
            results = SearchResultsView(compose.activity, compose.activity.root, TorrentSorter(),
                object : SearchResultsView.Callback {
                    override fun onCloseRequested() { closed = true; results.close() }
                    override fun onCancelSearchRequested() = Unit
                    override fun onRetrySearchRequested(query: String?) { retried = query }
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                })
            results.showResults(query, items, error, warning = warning)
        }
        compose.waitForIdle()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.filesDir, "review-$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun longQueryLeavesRoomForActionsAndResults() {
        val query = "Длинное название фильма с подробностями и годом выпуска ".repeat(12)
        show(query, List(20) { TorrentItem(title = "Тестовый фильм $it [DUB]", url = "local:$it", seeds = "${20-it}", size = "12 GB") })
        val queryBounds = compose.onNodeWithText(query).fetchSemanticsNode().boundsInRoot
        val countBounds = compose.onNodeWithText("Найдено: 20").fetchSemanticsNode().boundsInRoot
        val voice = compose.onNodeWithText("Озвучка:", substring = true)
        val actionBounds = voice.fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(query)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("Query should occupy one line", 1, layouts.single().lineCount)
        assertTrue("Long query should end with an ellipsis", layouts.single().isLineEllipsized(0))
        assertEquals("Count and query must share a row", countBounds.center.y, queryBounds.center.y, density)
        assertTrue("The query leads the header and the count stays on the right", queryBounds.right <= countBounds.left)
        assertTrue("Actions must be below the query", actionBounds.top >= queryBounds.bottom)
        compose.onNodeWithText("Тестовый фильм 0 [DUB]").assertIsDisplayed()
        assertTrue(compose.onNodeWithText("Тестовый фильм 0 [DUB]").fetchSemanticsNode().boundsInRoot.top > actionBounds.bottom)
        assertTrue("Compact header should leave more space for results",
            compose.onNodeWithText("Тестовый фильм 0 [DUB]").fetchSemanticsNode().boundsInRoot.top <= 140 * density)
        screenshot("results")
        voice.performClick()
        compose.onNodeWithText("Все (20)").assertIsDisplayed()
        assertTrue(compose.onNodeWithText("Все (20)").fetchSemanticsNode().boundsInRoot.top >= actionBounds.bottom)
        screenshot("voice-menu")
    }

    @Test fun emptyAndFailedSearchOfferRetryAndEditingWithRemoteFocus() {
        val query = "Несуществующий фильм"
        show(query, emptyList())
        compose.onNodeWithText("Ничего не найдено.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Закрыть список").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft); pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Повторить поиск").assertIsFocused().performClick()
        compose.runOnIdle { assertEquals(query, retried); assertFalse(closed) }
        screenshot("empty")
        compose.runOnUiThread { results.showResults(query, emptyList(), "Сайт недоступен. Проверьте подключение и повторите поиск.") }
        compose.waitForIdle()
        compose.onNodeWithText("Не удалось выполнить поиск").assertIsDisplayed()
        compose.onNodeWithText("Повторить поиск").performClick()
        screenshot("error")
        compose.onNodeWithText("Изменить запрос").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test fun partialResultsKeepTheWarningAndTheLoadedRowsVisible() {
        val item = TorrentItem(title = "Уже найденная раздача", url = "local:1")
        val warning = "Не все страницы загрузились"
        show("Фильм", listOf(item), warning = warning)

        compose.onNodeWithText(warning).assertIsDisplayed()
        compose.onNodeWithText(item.title).assertIsDisplayed()
        compose.onNodeWithText("Фильтры", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Не удалось выполнить поиск").assertDoesNotExist()
    }
}
