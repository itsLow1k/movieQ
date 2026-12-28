package ru.movieq.tv

import android.view.KeyEvent
import android.graphics.Bitmap
import androidx.compose.ui.semantics.getOrNull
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

    private fun openSettings() {
        compose.runOnUiThread { compose.activity.onSettingsRequested() }
        compose.waitForIdle()
        compose.onNodeWithText("Источник поиска").assertIsFocused()
    }

    @Test fun arrowsKeepTheSectionAndSelectedRowAcrossBothColumns() {
        openSettings()
        val sections = listOf("Источник поиска", "Курсор", "TorrServer", "Поиск и история", "Сеть", "Дополнительно")
        for ((index, title) in sections.withIndex()) {
            val tab = compose.onNodeWithText(title)
            tab.assertIsFocused().assertIsDisplayed()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertWholeRowVisible()
            val first = compose.onNode(isFocused()).fetchSemanticsNode().id
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            assertWholeRowVisible()
            val second = compose.onNode(isFocused()).fetchSemanticsNode().id
            assertTrue("Down stayed on the first row in $title", first != second)
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            tab.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals(title, second, compose.onNode(isFocused()).fetchSemanticsNode().id)
            press(KeyEvent.KEYCODE_DPAD_UP)
            assertEquals(title, first, compose.onNode(isFocused()).fetchSemanticsNode().id)
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            tab.assertIsFocused()
            if (index < sections.lastIndex) press(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        for (title in sections.asReversed().drop(1)) {
            press(KeyEvent.KEYCODE_DPAD_UP)
            compose.onNodeWithText(title).assertIsFocused().assertIsDisplayed()
        }
    }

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
        openSettings()
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithText("Дополнительно").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val update = compose.onNodeWithText("Проверить обновления на GitHub")
        val about = compose.onNodeWithText("О приложении")
        val logs = compose.onNodeWithText("Где найти журналы ошибок")
        update.assertIsDisplayed().assertIsFocused().assertHasClickAction()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        about.assertIsDisplayed().assertIsFocused().assertHasClickAction()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val theme = compose.onNodeWithText("Новогодняя тема")
        theme.assertIsDisplayed().assertIsFocused().assertIsToggleable()
        val originalState = theme.fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5000) { theme.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] != originalState }
        theme.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5000) { theme.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == originalState }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        logs.assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Статистика использования").assertDoesNotExist()
        logs.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        theme.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        about.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        update.assertIsFocused()
    }

    @Test fun publishedServersOpenInEditorOnlyAfterSelection() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveDirectory") == "true")
        val directory = ru.movieq.tv.data.settings.SourceDirectory
        val source = ru.movieq.tv.data.settings.SourceSearchMode.HTML
        compose.waitUntil(12000) { directory.suggestions.value[source].orEmpty().isNotEmpty() }
        val url = directory.suggestions.value.getValue(source).first()
        openSettings()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Список movieQ").assertIsDisplayed().performClick()
        compose.onNodeWithText(url).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("domain-address").assertTextContains(url)
        compose.onNodeWithText("Сохранить и выбрать").assertIsDisplayed()
        val snapshot = directory.suggestions.value
        val prefs = compose.activity.getSharedPreferences("source_directory", 0)
        val cache = requireNotNull(prefs.getString("json", null))
        val signature = requireNotNull(prefs.getString("signature", null))
        val revision = prefs.getLong("revision", -1)
        val security = ru.movieq.tv.data.network.VpsSecurity
        security.checkList(cache, revision, signature)
        org.junit.Assert.assertTrue(runCatching { security.checkList(cache + " ", revision, signature) }.isFailure)
        org.junit.Assert.assertTrue(runCatching { security.checkList(cache, revision + 1, signature) }.isFailure)
        val offline = okhttp3.OkHttpClient.Builder().addInterceptor { throw java.io.IOException("offline") }.build()
        directory.sync(compose.activity) { offline }
        assertEquals(snapshot, directory.suggestions.value)
        assertEquals(cache, prefs.getString("json", null))
        compose.onNodeWithTag("domain-address").assertTextContains(url)
    }

    @Test fun siteLoginFollowsDomainAndTheCheckIsInTheDomainList() {
        openSettings()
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
            openSettings()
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
        openSettings()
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

    private fun walkRows(section: Int) {
        // Derive the expected route from the rendered controls, independently of rowOrder.
        val rows = compose.onAllNodes(
            hasAnyAncestor(hasTestTag("settings-content")) and hasClickAction() and isEnabled()
        ).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        assertTrue("No enabled rows in section $section", rows.isNotEmpty())
        fun checkRow(expected: androidx.compose.ui.semantics.SemanticsNode) {
            val label = expected.config.getOrNull(SemanticsProperties.Text)
            assertEquals("Section $section, expected $label", expected.id, compose.onNode(isFocused()).fetchSemanticsNode().id)
            assertWholeRowVisible()
        }
        checkRow(rows.first())
        for (row in rows.drop(1)) {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            checkRow(row)
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        checkRow(rows.last())
        for (row in rows.asReversed().drop(1)) {
            press(KeyEvent.KEYCODE_DPAD_UP)
            checkRow(row)
        }
        repeat(rows.size - 1) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
    }

    @Test fun jacRedRows() = checkSourceRows("JacRed", 1)
    @Test fun hdRezkaRows() = checkSourceRows("HDRezka", 2)
    @Test fun rutorRows() = checkSourceRows("Rutor", 3)

    private fun checkSourceRows(source: String, steps: Int) {
        openSettings()
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag("settings-source-picker").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(hasText("RuTracker") and hasAnyAncestor(isDialog())).assertIsFocused()
        repeat(steps) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNode(hasText(source) and hasAnyAncestor(isDialog())).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("settings-source-picker").assertTextContains(source)
        walkRows(0)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        repeat(if (source == "HDRezka") 1 else 2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithText("Поиск и история").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        walkRows(3)
    }

    @Test fun dpadRevealsCompleteRowsAcrossSettingsSections() {
        openSettings()
        for (section in 0..5) {
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            walkRows(section)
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
            openSettings()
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
