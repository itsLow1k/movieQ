package ru.movieq.tv

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings

class PosterSettingsVisibilityTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HtmlModeRule()).around(compose)

    @Test fun onlySelectedProviderHasACredentialRowAndRemoteSkipsHiddenRows() {
        val store = PosterServices.get(compose.activity).store
        var original: PosterSettings? = null
        runBlocking { store.update { original = it; it.copy(provider = PosterProvider.CINEMETA, enabled = false) } }
        val provider = compose.onNode(hasText("Источник постеров") and hasClickAction())
        fun press(key: Int) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        fun select(value: PosterProvider) {
            provider.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            provider.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithText(value.label, substring = false).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5000) { store.state.value.provider == value && runCatching { provider.assertIsEnabled() }.isSuccess }
            // The native choice window must return keyboard input before sending DPAD events.
            compose.waitUntil(5000) { compose.activity.hasWindowFocus() && runCatching { provider.assertIsFocused() }.isSuccess }
        }
        fun nextRow(title: String) {
            provider.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            provider.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithText(title, substring = false).assertIsFocused()
        }
        try {
            compose.onNodeWithTag("main-settings").performClick()
            compose.onNodeWithText("Поиск и история").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            provider.performScrollTo()
            compose.onNodeWithText("TMDB: Read Access Token").assertDoesNotExist()
            compose.onNodeWithText("Кинопоиск: API-ключ").assertDoesNotExist()
            nextRow("Сохранять запросы")

            select(PosterProvider.TMDB)
            compose.onNodeWithText("TMDB: Read Access Token").assertExists()
            compose.onNodeWithText("Кинопоиск: API-ключ").assertDoesNotExist()
            nextRow("TMDB: Read Access Token")

            select(PosterProvider.KINOPOISK)
            compose.onNodeWithText("TMDB: Read Access Token").assertDoesNotExist()
            compose.onNodeWithText("Кинопоиск: API-ключ").assertExists()
            nextRow("Кинопоиск: API-ключ")

            select(PosterProvider.CINEMETA)
            compose.onNodeWithText("TMDB: Read Access Token").assertDoesNotExist()
            compose.onNodeWithText("Кинопоиск: API-ключ").assertDoesNotExist()
            nextRow("Сохранять запросы")
            assertTrue(original!!.tmdbToken == store.state.value.tmdbToken && original!!.kinopoiskKey == store.state.value.kinopoiskKey)
        } finally { runBlocking { store.update { original!! } } }
    }
}
