package ru.movieq.tv

import androidx.compose.ui.test.*
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.settings.SourceSearchMode

class QuickSettingsNavigationTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule(HtmlModeRule()).around(compose)

    private fun press(keyCode: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(keyCode)
        compose.waitForIdle()
    }

    @Test fun backClosesOneLevelAndReenteringRestoresTheLastRow() {
        val settings = compose.onNodeWithTag("main-settings")
        val source = compose.onNode(hasText("Источник поиска") and hasClickAction())
        val domain = compose.onNodeWithText("Домен RuTracker")
        settings.performClick()
        compose.onNodeWithText("Сеть").assertIsDisplayed()
        source.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        domain.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Домены RuTracker").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        domain.assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        source.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        domain.assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        press(KeyEvent.KEYCODE_BACK)
        settings.assertIsFocused()
    }

    @Test fun changingTheEditedSourceKeepsTheHomeSearchSource() {
        val sourcePicker = compose.onNodeWithTag("settings-source-picker")
        val accountTab = compose.onNodeWithText("Источник поиска")
        val homeSource = compose.onNodeWithTag("search-source-selector")
        val settings = compose.onNodeWithTag("main-settings")
        fun openChoices(current: String) {
            compose.waitUntil(5_000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            val option = compose.onNode(hasText(current) and hasAnyAncestor(isDialog()))
            compose.waitUntil(5_000) {
                !compose.runOnUiThread { compose.activity.hasWindowFocus() } &&
                    runCatching { option.assertIsFocused() }.isSuccess
            }
        }
        homeSource.assertTextEquals("Источник поиска: RuTracker")
        settings.performClick()

        val pickerBounds = sourcePicker.getUnclippedBoundsInRoot()
        val tabBounds = accountTab.getUnclippedBoundsInRoot()
        assertTrue(pickerBounds.bottom <= tabBounds.top)
        assertEquals(tabBounds.left, pickerBounds.left)
        press(KeyEvent.KEYCODE_DPAD_UP)
        sourcePicker.assertIsFocused()
        openChoices("RuTracker")
        press(KeyEvent.KEYCODE_BACK)
        sourcePicker.assertTextContains("RuTracker").assertIsFocused()
        openChoices("RuTracker")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        sourcePicker.assertTextContains("JacRed")
        val jacRedServers = compose.onNodeWithText("Серверы JacRed")
        jacRedServers.assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("Домен RuTracker").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Добавить сервер").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        jacRedServers.assertIsFocused()
        compose.waitUntil(5_000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        accountTab.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        sourcePicker.assertIsFocused()
        openChoices("JacRed")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        sourcePicker.assertTextContains("HDRezka")
        compose.onNodeWithText("Авторизация на HDRezka").assertIsFocused()
        compose.onNodeWithText("Домены HDRezka").assertIsDisplayed()
        jacRedServers.assertDoesNotExist()
        assertEquals(SourceSearchMode.HTML, AppPreferences(compose.activity).selectedSource)

        compose.onNodeWithText("Готово").performClick()
        homeSource.assertTextEquals("Источник поиска: RuTracker")
        settings.performClick()
        sourcePicker.assertTextContains("RuTracker")
    }

    @Test fun closingManualSessionEditorReturnsToItsSettingsRow() {
        compose.onNodeWithTag("main-settings").performClick()
        val cookies = compose.onNodeWithText("Cookies и User-Agent")
        cookies.performScrollTo().performClick()
        press(KeyEvent.KEYCODE_BACK)
        cookies.assertIsDisplayed().assertIsFocused()
    }

    @Test fun closingAddressEditorReturnsToItsSettingsRow() {
        compose.onNodeWithTag("main-settings").performClick()
        val source = compose.onNode(hasText("Источник поиска") and hasClickAction())
        compose.waitUntil(5_000) { runCatching { source.assertIsFocused() }.isSuccess }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Курсор").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("TorrServer").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val address = compose.onNodeWithText("Адрес сервера")
        address.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Адрес TorrServer").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        address.assertIsFocused()
    }

    @Test fun domainSettingsOpenTheManagerAndBackRestoresTheDomainRow() {
        compose.runOnUiThread { compose.activity.onSettingsRequested() }
        compose.onNodeWithText("Домен RuTracker").performScrollTo().performClick()
        compose.onNodeWithText("Домены RuTracker").assertIsDisplayed()
        compose.onNodeWithText("Добавить домен").assertIsDisplayed()
        compose.onNodeWithText("Проверить доступность").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Домены RuTracker").assertDoesNotExist()
        compose.onNodeWithText("Домен RuTracker").assertIsFocused()
    }

    @Test fun headerOpensSettingsAndHelpDirectlyAndShowsBothStatuses() {
        compose.onNodeWithTag("home-app-name").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithTag("resume-search-results").assertDoesNotExist()
        compose.onNodeWithTag("site-status").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithTag("server-availability", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Меню").assertDoesNotExist()

        val settings = compose.onNodeWithTag("main-settings")
        settings.performClick()
        compose.onNodeWithText("Домен RuTracker").assertIsDisplayed()
        compose.onNode(hasText("Источник поиска") and hasClickAction()).assertIsFocused()
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithText("TorrServer").assertIsFocused()
        compose.onNodeWithText("Адрес сервера").assertIsDisplayed()
        compose.onNodeWithText("Готово").performClick()
        compose.waitUntil(5_000) { runCatching { settings.assertIsFocused() }.isSuccess }
        settings.assertIsFocused()

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("main-help").assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        fun topic(title: String) = compose.onNode(hasText(title) and hasClickAction() and hasAnyAncestor(isDialog()))
        topic("Как начать").assertIsFocused()
        fun nextTopic(title: String) {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            topic(title).assertIsFocused().assertIsDisplayed()
        }
        listOf("Поиск и результаты", "RuTracker", "Rutor", "JacRed", "HDRezka").forEach(::nextTopic)
        compose.onNodeWithText("Домены HDRezka", substring = true).assertIsDisplayed()
        nextTopic("Плеер HDRezka")
        nextTopic("Проверка доступа")
        compose.onNodeWithText("Результаты показаны рядом с адресами", substring = true).assertIsDisplayed()
        nextTopic("TorrServer")
        compose.onNodeWithText("Скачать и установить", substring = true).assertIsDisplayed()
        nextTopic("Библиотека")
        nextTopic("Обновления movieQ")
        nextTopic("Данные и очистка")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        topic("Данные и очистка").assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("main-help").assertIsFocused()

        val history = compose.onNodeWithTag("main-library")
        assertEquals(settings.fetchSemanticsNode().boundsInRoot.top, history.fetchSemanticsNode().boundsInRoot.top, 1f)
        history.performClick()
        compose.onNode(hasText("Библиотека") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        history.assertIsFocused()
    }
}
