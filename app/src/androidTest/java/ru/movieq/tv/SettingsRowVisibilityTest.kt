package ru.movieq.tv

import android.view.KeyEvent
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.NetworkSettings

class SettingsRowVisibilityTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule(HtmlModeRule()).around(compose)

    private fun press(key: Int, settle: Boolean = true) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
        if (settle) compose.waitForIdle()
    }

    private fun assertWholeRowVisible() {
        compose.waitForIdle()
        val row = compose.onNode(isFocused()).getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag("settings-content").getUnclippedBoundsInRoot()
        assertTrue("Selected row top $row outside $viewport", row.top >= viewport.top - androidx.compose.ui.unit.Dp(1f))
        assertTrue("Selected row description/padding $row outside $viewport", row.bottom <= viewport.bottom + androidx.compose.ui.unit.Dp(1f))
    }

    @Test fun appUpdateRowIsReachableWithTheRemote() {
        compose.runOnUiThread { compose.activity.onSettingsRequested() }
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithText("Дополнительно").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val update = compose.onNodeWithText("Проверить обновления на GitHub")
        update.assertIsDisplayed().assertIsFocused().assertHasClickAction()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Где найти журналы ошибок").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        update.assertIsFocused()
    }

    @Test fun siteLoginFollowsDomainAndTheCheckIsInTheDomainList() {
        compose.runOnUiThread { compose.activity.onSettingsRequested() }
        compose.waitForIdle()
        val domain = compose.onNodeWithText("Домен RuTracker")
        val login = compose.onNodeWithText("Авторизация на RuTracker")
        compose.onNodeWithText("Проверить доступ к RuTracker").assertDoesNotExist()

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        domain.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        login.assertIsFocused()
        assertWholeRowVisible()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Cookies и User-Agent").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        login.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        domain.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Проверить доступность").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun ruTrackerLoginUsesOneFormAndRestoresFocusToTheSettingsRow() {
        val preferences = AppPreferences(compose.activity)
        val previous = runBlocking {
            preferences.getRuTrackerLoginAsync() to preferences.getRuTrackerPasswordAsync()
        }
        try {
            runBlocking { preferences.saveRuTrackerCredentialsAsync("fixture-user", "fixture-password") }
            compose.runOnUiThread { compose.activity.onSettingsRequested() }
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            val entry = compose.onNodeWithText("Авторизация на RuTracker")
            entry.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)

            val login = compose.onNodeWithTag("rutracker-login-name")
            val password = compose.onNodeWithTag("rutracker-login-password")
            val save = compose.onNodeWithTag("rutracker-login-save")
            login.assertIsFocused().assertTextContains("fixture-user")
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            password.assertIsFocused().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            val layouts = mutableListOf<TextLayoutResult>()
            password.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals("•".repeat(16), layouts.single().layoutInput.text.text)
            password.performTextReplacement("")
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            save.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Данные сохранены для всех доменов").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("fixture-user", runBlocking { preferences.getRuTrackerLoginAsync() })
            assertEquals("", runBlocking { preferences.getRuTrackerPasswordAsync() })
            press(KeyEvent.KEYCODE_BACK)
            entry.assertIsFocused()
        } finally {
            runBlocking { preferences.saveRuTrackerCredentialsAsync(previous.first, previous.second) }
        }
    }

    @Test fun torrServerHasNoConnectionCheckAndFocusReturnsToTheServerApp() {
        compose.runOnUiThread { compose.activity.onSettingsRequested() }
        compose.waitForIdle()
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithText("TorrServer").assertIsFocused()
        compose.onNodeWithText("Адрес сервера").assertExists()
        compose.onNodeWithText("Проверить соединение").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Адрес сервера").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val action = compose.onNodeWithTag("settings-server-recovery")
        action.assertIsDisplayed().assertIsFocused().assertHasClickAction()
        assertWholeRowVisible()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        compose.activity.openFileOutput("review-settings-server.png", 0).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Приложение для воспроизведения").assertIsFocused()
        compose.runOnUiThread {
            val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
                .get(compose.activity) as ru.movieq.tv.ui.settings.SettingsController
            settings.restoreFocusAfterServerApp()
        }
        action.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithText("TorrServer").assertIsFocused()
    }

    @Test fun dpadRevealsCompleteRowsAcrossSettingsSections() {
        compose.runOnUiThread { compose.activity.onSettingsRequested() }
        compose.waitForIdle()
        // Each section's first card, subsequent cards, and bottom rows; disabled rows
        // may be skipped, so extra Down presses intentionally remain at the bottom.
        for (section in 0..5) {
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertWholeRowVisible()
            repeat(9) {
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                assertWholeRowVisible()
            }
            val lastRow = when (section) {
                0 -> "Как открывать новые торренты"
                1 -> "Сбросить настройки курсора"
                2 -> "Время ожидания открытия"
                4 -> "Авторизация HTTP-прокси"
                5 -> "Где найти журналы ошибок"
                else -> null
            }
            lastRow?.let { compose.onNode(isFocused()).assertTextContains(it, substring = true) }
            if (section == 2) {
                press(KeyEvent.KEYCODE_DPAD_UP)
                assertWholeRowVisible()
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                assertWholeRowVisible()
                // Re-enter at the remembered row, then exercise quick navigation.
                press(KeyEvent.KEYCODE_DPAD_LEFT)
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                assertWholeRowVisible()
                repeat(3) { press(KeyEvent.KEYCODE_DPAD_UP, settle = false) }
                repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN, settle = false) }
                assertWholeRowVisible()
            }
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            if (section < 5) press(KeyEvent.KEYCODE_DPAD_DOWN)
        }
    }

    @Test fun proxyCredentialsUseTheMaskedEditorAndCanBeRemoved() {
        val previous = ExternalNetwork.settings.value
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try {
            runBlocking {
                withTimeout(5_000) {
                    ExternalNetwork.save(context, NetworkSettings(proxyAddress = "proxy.example:8080")).await()
                }
            }
            compose.runOnUiThread { compose.activity.onSettingsRequested() }
            compose.onNodeWithText("Сеть").performScrollTo().performClick()
            compose.onNodeWithText("Режим DNS").assertDoesNotExist()
            val auth = compose.onNodeWithText("Авторизация HTTP-прокси")
            auth.performScrollTo().performClick()
            compose.onNodeWithText("Логин и пароль").performClick()
            compose.onNodeWithText("Логин прокси").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextInput("tv-user")
            compose.onNodeWithText("Сохранить").performClick()
            compose.onNodeWithText("Пароль прокси").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextInput("fixture-password")
            compose.onNode(hasSetTextAction()).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("•".repeat(16)))
            )
            compose.onNodeWithText("Сохранить").performClick()
            compose.waitUntil(5_000) { ExternalNetwork.settings.value.proxyCredentials != null }
            assertEquals("tv-user", ExternalNetwork.settings.value.proxyCredentials?.username)
            val stored = context.getSharedPreferences("external_network", 0).getString("proxy_credentials", null)
            assertTrue(stored != null && "fixture-password" !in stored && "tv-user" !in stored)

            auth.performClick()
            compose.onNodeWithText("Без авторизации").performClick()
            compose.waitUntil(5_000) { ExternalNetwork.settings.value.proxyCredentials == null }
            assertEquals(null, context.getSharedPreferences("external_network", 0).getString("proxy_credentials", null))
        } finally {
            runBlocking { withTimeout(5_000) { ExternalNetwork.save(context, previous).await() } }
        }
    }
}
