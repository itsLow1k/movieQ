package ru.movieq.tv

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.state.*

class ServerRecoveryUiTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()

    @Test fun failedServerOffersRemoteActionWithoutDisablingSearchAndHidesItAfterRecovery() {
        val server = MutableStateFlow(TorrServerUiState())
        var launches = 0
        lateinit var screen: MainScreenView
        compose.runOnUiThread {
            screen = MainScreenView(compose.activity, MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)),
                MutableStateFlow(SearchUiState()), server, object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = Unit
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                    override fun onTorrServeAppRequested() { launches++ }
                })
            compose.activity.setContentView(screen.build())
            screen.onUserInteraction()
        }
        val action = compose.onNodeWithTag("server-recovery")
        action.assertDoesNotExist()
        server.value = server.value.copy(available = false)
        action.assertIsDisplayed()
        val statusBounds = compose.onNodeWithTag("connection-status").getUnclippedBoundsInRoot()
        val actionBounds = action.getUnclippedBoundsInRoot()
        assertTrue("TorrServe recovery stays inside the compact status strip", actionBounds.top >= statusBounds.top &&
            actionBounds.bottom <= statusBounds.bottom && (actionBounds.right - actionBounds.left) < (statusBounds.right - statusBounds.left) / 2)
        val searchArea = compose.onNodeWithTag("search-area").getUnclippedBoundsInRoot()
        val searchPanel = compose.onNodeWithTag("search-panel").getUnclippedBoundsInRoot()
        assertTrue("The status strip sits above the controls inside the search panel",
            searchPanel.top <= statusBounds.top && statusBounds.bottom <= searchArea.top &&
                searchArea.bottom <= searchPanel.bottom)
        compose.onNodeWithTag("main-settings").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        fun press(key: Int) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val search = compose.onNodeWithTag("search-input")
        search.assertIsFocused().assertIsEnabled()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Искать").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        action.assertIsFocused()
        server.value = server.value.copy(localServerNotResponding = true)
        action.assertIsFocused().assertTextEquals("Локальный TorrServer не отвечает")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, launches)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Искать").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        action.assertIsFocused()
        compose.runOnUiThread {
            server.value = server.value.copy(testingConnection = true)
            screen.restoreFocusAfterSettings()
        }
        action.assertDoesNotExist()
        search.assertIsFocused()
        server.value = server.value.copy(testingConnection = false, available = true, localServerNotResponding = false)
        action.assertDoesNotExist()
        compose.onNodeWithTag("search-input").assertIsFocused()
    }
}
