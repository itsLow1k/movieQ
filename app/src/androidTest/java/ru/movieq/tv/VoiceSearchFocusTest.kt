package ru.movieq.tv

import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.main.VoiceSearchController.State
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.SearchUiState
import ru.movieq.tv.ui.state.TorrServerUiState

class VoiceSearchFocusTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun completedVoiceInputRestoresFocusAfterButtonsAreReenabled() {
        lateinit var screen: MainScreenView
        compose.runOnUiThread {
            screen = MainScreenView(compose.activity,
                MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)),
                MutableStateFlow(SearchUiState()), MutableStateFlow(TorrServerUiState()),
                object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = Unit
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                })
            compose.activity.setContentView(screen.build())
        }
        compose.waitForIdle()
        repeat(3) {
            compose.runOnUiThread { screen.focusVoiceButton() }
            assertMicFocusAndHighlight()
            compose.runOnUiThread { screen.setVoiceSearchState(State.LISTENING) }
            compose.waitForIdle()
            compose.onNodeWithText("Искать").assertIsNotEnabled()
            compose.runOnUiThread { screen.setVoiceSearchState(State.PROCESSING) }
            compose.waitForIdle()
            // Same callback ordering as recognition: close -> update query -> focus search,
            // all before Compose can recompose the disabled button.
            compose.runOnUiThread {
                screen.setVoiceSearchState(State.IDLE)
                screen.setSearchQuery("Распознанный запрос")
                screen.focusSearchButton()
            }
            compose.waitForIdle()
            compose.onNodeWithText("Искать").assertIsFocused()
            compose.onNodeWithText("Распознанный запрос").assertExists()
            // Empty result, recognition error and cancellation share the onClosed path.
            compose.runOnUiThread { screen.setVoiceSearchState(State.LISTENING) }
            compose.waitForIdle()
            compose.runOnUiThread {
                screen.setVoiceSearchState(State.IDLE)
                screen.focusVoiceButton()
            }
            assertMicFocusAndHighlight()
        }
    }

    private fun assertMicFocusAndHighlight() {
        compose.waitForIdle()
        val mic = compose.onNodeWithContentDescription("Голосовой поиск")
        mic.assertIsFocused()
        val bounds = mic.fetchSemanticsNode().boundsInWindow
        val left = (bounds.left + bounds.width / 3).toInt()
        val right = (bounds.right - bounds.width / 3).toInt()
        val top = bounds.top.toInt()
        val bottom = (bounds.top + bounds.height / 5).toInt()
        // The focused circle is light even with the platform's focus indication over it.
        // Sample above the microphone glyph so its pixels cannot satisfy the check.
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        compose.waitUntil(3_000) {
            val screenshot = automation.takeScreenshot() ?: return@waitUntil false
            try {
                (left until right).any { x -> (top until bottom).any { y ->
                    val pixel = screenshot.getPixel(x, y)
                    Color.red(pixel) > 160 && Color.green(pixel) > 160 && Color.blue(pixel) > 160
                } }
            } finally {
                screenshot.recycle()
            }
        }
    }
}
