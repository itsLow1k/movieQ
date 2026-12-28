package ru.movieq.tv

import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.settings.RuTrackerDomains
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus.Kind
import ru.movieq.tv.ui.settings.RuTrackerDomainsDialog
import ru.movieq.tv.ui.state.AuthUiState
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class RuTrackerDomainsDialogTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()
    private var visible by mutableStateOf(true)
    private var saved by mutableStateOf<List<String>>(emptyList())
    private var hidden by mutableStateOf<Set<String>>(emptySet())
    private var selected: String? = null
    private var openedChallenge: String? = null
    private val checks = AtomicInteger()
    private val currentRetries = AtomicInteger()
    private var auth by mutableStateOf(AuthUiState(
        ruTrackerSiteAvailable = true,
        ruTrackerSiteProblem = RuTrackerAvailabilityPolicy.LOGIN_REQUIRED
    ))

    private fun show(check: suspend (RuTrackerSite) -> RuTrackerDomainStatus = { site ->
        checks.incrementAndGet()
        assertEquals(RuTrackerSite.LEGACY.host, site.host)
        RuTrackerDomainStatus(Kind.CHALLENGE, "Cloudflare · требуется проверка")
    }) {
        compose.runOnUiThread {
            compose.activity.root.addView(ComposeView(compose.activity).apply {
                setContent {
                    if (visible) RuTrackerDomainsDialog(RuTrackerSite.DEFAULT, saved, hidden,
                        onSave = { host -> saved = RuTrackerDomains.upsert(saved, host); hidden = hidden - host },
                        onDelete = { host -> saved = saved - host; hidden = hidden + host; false },
                        onSelect = { selected = it.host }, onDismiss = { visible = false }, check = check,
                        auth = auth, onRetryCurrent = { currentRetries.incrementAndGet() },
                        onChallenge = { openedChallenge = it.loginUrl })
                }
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        compose.waitForIdle()
    }

    private fun press(key: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
        compose.waitForIdle()
    }

    @Test fun statusesAndRemoteNavigationMatchServerChooser() {
        show()
        compose.onNodeWithTag("domain:rutracker.net").assertIsFocused().assertTextContains("Доступен", substring = true)
        compose.onNodeWithTag("domain:rutracker.org").assertTextContains("Cloudflare", substring = true)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("delete-domain:rutracker.net").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag("domain:rutracker.net").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("domain:rutracker.org").assertIsFocused()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenshot = instrumentation.uiAutomation.takeScreenshot()!!
        File(instrumentation.targetContext.filesDir, "review-rutracker-domains.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals("rutracker.org", selected); assertFalse(visible) }
    }

    @Test fun addEditorValidatesDomainNormalizesAndSelectsIt() {
        show()
        compose.onNodeWithText("Добавить домен").performClick()
        val field = compose.onNodeWithTag("domain-address")
        field.performTextReplacement("https://user@evil.example/forum/")
        compose.onNodeWithText("Сохранить и выбрать").performClick()
        compose.onNodeWithText("Введите корректный домен", substring = true).assertIsDisplayed()
        field.performTextReplacement(" HTTPS://Mirror.Example/ ")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Сохранить и выбрать").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals("mirror.example", selected); assertTrue("mirror.example" in saved); assertFalse(visible) }
    }

    @Test fun challengeCellOpensFocusedDomainWithoutSelectingIt() {
        show()
        val details = compose.onNodeWithTag("source-details-panel")
        val hint = compose.onNodeWithText("Чтобы пройти проверку, выделите это поле и нажмите OK.", useUnmergedTree = true)
        details.assertHasClickAction()
        hint.assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        hint.assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        details.assertIsFocused().assertHasClickAction()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(RuTrackerSite.LEGACY.loginUrl, openedChallenge)
            assertNull(selected)
            assertTrue(saved.isEmpty())
        }
    }

    @Test fun unavailableDomainsOpenWithRemoteWithoutChangingSelection() {
        compose.runOnIdle { auth = AuthUiState(ruTrackerSiteAvailable = false) }
        show { RuTrackerDomainStatus(Kind.UNAVAILABLE, "Недоступен") }
        for (site in listOf(RuTrackerSite.DEFAULT, RuTrackerSite.LEGACY)) {
            compose.onNodeWithTag("domain:${site.host}").assertIsFocused().assertTextContains("Недоступен")
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithTag("source-details-panel").assertIsFocused().assertHasClickAction()
            compose.onNodeWithText("Открыть сайт — нажмите OK", useUnmergedTree = true).assertIsDisplayed()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.runOnIdle {
                assertEquals(site.loginUrl, openedChallenge)
                assertNull(selected)
                assertTrue(saved.isEmpty())
            }
            if (site == RuTrackerSite.DEFAULT) {
                press(KeyEvent.KEYCODE_DPAD_LEFT)
                press(KeyEvent.KEYCODE_DPAD_LEFT)
                press(KeyEvent.KEYCODE_DPAD_DOWN)
            }
        }
    }

    @Test fun deleteRequiresConfirmationAndRestoresFocusToTheRemainingRow() {
        show()
        compose.onNodeWithTag("delete-domain:rutracker.org").performClick()
        compose.onNodeWithText("Назад").assertIsFocused().performClick()
        compose.onNodeWithTag("domain:rutracker.org").assertExists()
        compose.onNodeWithTag("delete-domain:rutracker.org").performClick()
        compose.onNodeWithText("Удалить домен", substring = false).performClick()
        compose.onNodeWithTag("domain:rutracker.org").assertDoesNotExist()
        compose.onNodeWithTag("domain:rutracker.net").assertIsFocused()
        compose.runOnIdle { assertTrue("rutracker.org" in hidden) }
    }

    @Test fun activeDomainObservesTheSharedStatusWithoutCheckingItSeparately() {
        compose.runOnIdle { auth = AuthUiState(ruTrackerSiteChecking = true) }
        show()
        val current = compose.onNodeWithTag("domain:rutracker.net")
        val details = compose.onNodeWithTag("source-details-panel")
        current.assertTextContains("Проверяем…")
        details.assertHasClickAction()
        compose.runOnIdle {
            auth = AuthUiState(ruTrackerSiteAvailable = false, ruTrackerSiteProblem = RuTrackerAvailabilityPolicy.CLOUDFLARE)
        }
        current.assertTextContains("Cloudflare", substring = true)
        details.assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(RuTrackerSite.DEFAULT.loginUrl, openedChallenge)
            auth = AuthUiState(ruTrackerSiteAvailable = true)
        }
        current.assertTextContains("Доступен")
        details.assertHasClickAction()
        assertEquals(1, checks.get())
        assertEquals(0, currentRetries.get())
    }

    @Test fun retryRefreshesTheSharedCheckAndRestartsOnlyTheSeparateDomainChecks() {
        val cancelled = AtomicInteger()
        show {
            checks.incrementAndGet()
            try { awaitCancellation() } finally { cancelled.incrementAndGet() }
        }
        compose.waitUntil(5000) { checks.get() == 1 }
        compose.onNodeWithText("Проверить доступность").performClick()
        compose.waitUntil(5000) { checks.get() == 2 && cancelled.get() == 1 }
        assertEquals(1, currentRetries.get())
        compose.onNodeWithText("Закрыть").performClick()
        compose.waitUntil(5000) { cancelled.get() == 2 }
        compose.runOnIdle { assertNull(selected); assertFalse(visible) }
    }
}
