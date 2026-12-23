package ru.movieq.tv

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.SearchUiState
import ru.movieq.tv.ui.state.TorrServerUiState
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import androidx.compose.ui.test.assertTextEquals

class RuTrackerAvailabilityUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun expiredLoginShowsAnAvailableSiteAndALoginActionInsteadOfANetworkError() {
        val auth = MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true,
            ruTrackerSiteProblem = RuTrackerAvailabilityPolicy.LOGIN_REQUIRED))
        var loginRequests = 0
        var searchRequests = 0
        compose.runOnUiThread {
            val screen = MainScreenView(compose.activity, auth, MutableStateFlow(SearchUiState()), MutableStateFlow(TorrServerUiState()),
                object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onRuTrackerChallengeRequested() { loginRequests++ }
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) { searchRequests++ }
                    override fun onHistoryQuerySelected(query: String?) { searchRequests++ }
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                })
            compose.activity.setContentView(screen.build())
            screen.focusInitial()
        }
        compose.onNodeWithText("RuTracker недоступен", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        compose.onNodeWithTag("connection-action").assertIsFocused().assertIsEnabled()
        compose.onNodeWithTag("site-status").assertTextEquals("Нужен вход")
        compose.onNodeWithText("Войдите, чтобы искать раздачи").assertIsDisplayed()
        compose.onNodeWithTag("connection-action").performClick()
        compose.runOnIdle { assertEquals(1, loginRequests); assertEquals(0, searchRequests) }
    }

    @Test fun historyAllowsCloudflareWithSessionButBlocksGuestsAndOtherFailures() {
        val query = "Интерстеллар"
        val auth = MutableStateFlow(AuthUiState(
            authenticated = true,
            ruTrackerSiteAvailable = false,
            ruTrackerSiteProblem = "Не пройден Cloudflare"
        ))
        val launchedQueries = mutableListOf<String?>()
        var challengeRequests = 0
        var clearRequests = 0
        var voiceRequests = 0
        compose.runOnUiThread {
            val screen = MainScreenView(
                compose.activity,
                auth,
                MutableStateFlow(SearchUiState(history = listOf(query))),
                MutableStateFlow(TorrServerUiState()),
                object : MainScreenView.Callback {
                    override fun onRuTrackerChallengeRequested() { challengeRequests++ }
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() { voiceRequests++ }
                    override fun onSearchRequested(query: String?) { launchedQueries.add(query) }
                    override fun onHistoryQuerySelected(query: String?) { launchedQueries.add(query) }
                    override fun onClearHistoryRequested() { clearRequests++ }
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                }
            )
            compose.activity.setContentView(screen.build())
        }

        compose.onNodeWithTag("site-status").assertTextEquals("Нужна проверка").assertIsDisplayed()
        compose.onNodeWithTag("site-problem").assertTextEquals("Не пройден Cloudflare").assertIsDisplayed()
        compose.onNodeWithText("Войдите, чтобы искать раздачи").assertDoesNotExist()
        compose.onNodeWithTag("server-availability").assertTextEquals("TorrServer: статус неизвестен")
        compose.onNodeWithText("Искать").assertDoesNotExist()
        compose.onNodeWithTag("search-area").assertIsDisplayed()
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        compose.onNodeWithContentDescription("Голосовой поиск").assertDoesNotExist()
        compose.onNodeWithText("Пройти проверку").assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, challengeRequests) }
        compose.onNodeWithText("Все запросы").assertIsEnabled().performClick()
        compose.onNodeWithText("Очистить историю").assertIsNotEnabled().performTouchInput { click() }
        compose.onNodeWithText("Закрыть").performClick()
        val history = compose.onNode(hasText(query) and !hasTestTag("search-input"))
        history.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(emptyList<String?>(), launchedQueries)
            assertEquals(0, clearRequests)
            assertEquals(0, voiceRequests)
        }

        auth.value = auth.value.copy(cookies = "bb_session=test")
        compose.onNodeWithTag("site-status").assertTextEquals("Нужна проверка")
        compose.onNodeWithTag("search-input").assertIsEnabled()
        compose.onNodeWithText("Искать").assertIsEnabled()
        history.assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf(query), launchedQueries)
            launchedQueries.clear()
        }

        auth.value = AuthUiState(ruTrackerSiteAvailable = true)
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        compose.onNodeWithText("Войти в RuTracker").assertIsEnabled()
        history.assertDoesNotExist()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteProblem = "Таймаут проверки")
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        history.assertDoesNotExist()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteChecking = true)
        compose.onNodeWithTag("search-area").assertIsDisplayed()
        history.assertDoesNotExist()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)
        compose.onNodeWithTag("search-area").assertIsEnabled()
        compose.onNodeWithText("Все запросы").performClick()
        compose.onNodeWithText("Очистить историю").assertIsEnabled()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Искать").assertIsEnabled()
        history.assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(query), launchedQueries) }

        val input = compose.onNodeWithTag("search-input")
        input.performClick().assertIsFocused()
        auth.value = AuthUiState(authenticated = true, ruTrackerSiteAvailable = false)
        input.assertDoesNotExist()
        compose.onNodeWithText("Последние запросы:").assertIsDisplayed()
        compose.onNodeWithTag("connection-action").assertIsFocused().assertIsEnabled()
    }
}
