package ru.movieq.tv

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class OfflineSearchLiveTest {
    @get:org.junit.Rule val htmlMode: org.junit.rules.TestRule = HtmlModeRule()
    @get:org.junit.Rule val compose = androidx.compose.ui.test.junit4.v2.createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: OfflineSearchDebugActivity

    @Before fun openLocalDocument() {
        activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, OfflineSearchDebugActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as OfflineSearchDebugActivity
        assertTrue("Local WebView did not load", activity.documentLoaded.await(20, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { activity.openLocalChallenge() }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            assertTrue(activity.search.isResultsShowing())
            assertTrue(activity.search.isChallengeShowing())
            assertFalse("Visible challenge must restore network images", activity.localView.settings.blockNetworkImage)
            assertTrue("Network must remain disabled in this offline test", activity.localView.settings.blockNetworkLoads)
        }
    }

    @After fun closeHost() {
        if (::activity.isInitialized) instrumentation.runOnMainSync { activity.finish() }
        instrumentation.waitForIdleSync()
    }

    private fun press(key: Int, long: Boolean = false) {
        val start = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(start, start, KeyEvent.ACTION_DOWN, key, 0))
        if (long) instrumentation.sendKeySync(KeyEvent(start, start + 600, KeyEvent.ACTION_DOWN, key, 1, 0, -1, 0, KeyEvent.FLAG_LONG_PRESS))
        instrumentation.sendKeySync(KeyEvent(start, start + if (long) 650 else 50, KeyEvent.ACTION_UP, key, 0))
        instrumentation.waitForIdleSync()
    }

    private fun assertCancelled() = instrumentation.runOnMainSync {
        assertFalse("Challenge remains visible", activity.search.isChallengeShowing())
        assertFalse("Loading overlay remains visible", activity.search.isResultsShowing())
        assertFalse("Search still active", activity.model.searchState.value.inProgress)
        assertEquals("Orphaned overlays", 1, activity.root.childCount)
    }

    private fun awaitUi(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            Thread.sleep(50)
        }
        fail(message)
    }

    // A renderer can be shared by multiple WebViews. Run on a disposable emulator only.
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun rendererLossClosesChallengeAndReleasesSearch() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("rendererLoss") == "true")
        instrumentation.runOnMainSync {
            val renderer = checkNotNull(activity.localView.webViewRenderProcess)
            assertTrue(renderer.terminate())
        }
        awaitUi("Search still running after renderer loss") {
            !activity.search.isChallengeShowing() && !activity.model.searchState.value.inProgress
        }
        instrumentation.runOnMainSync {
            assertNull(activity.search.getChallengeWebView())
            assertNull(activity.localView.parent)
            assertTrue(activity.search.isResultsShowing())
        }
        press(KeyEvent.KEYCODE_BACK)
        awaitUi("Back did not close the error screen") { !activity.search.isResultsShowing() }
        instrumentation.runOnMainSync { assertFalse(activity.isFinishing || activity.isDestroyed) }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test fun challengeHeaderOpensOnlyForCurrentMainFrame() {
        val searchUrl = activity.localSearchUrl
        fun report(mainFrame: Boolean) {
            val view = activity.localView
            val request = object : WebResourceRequest {
                override fun getUrl() = android.net.Uri.parse(searchUrl)
                override fun isForMainFrame() = mainFrame
                override fun isRedirect() = false
                override fun hasGesture() = false
                override fun getMethod() = "GET"
                override fun getRequestHeaders() = mutableMapOf<String, String>()
            }
            view.webViewClient.onReceivedHttpError(view, request, WebResourceResponse("text/html", "UTF-8",
                403, "Forbidden", mapOf("cf-mitigated" to "challenge"), "".byteInputStream()))
        }
        instrumentation.runOnMainSync { activity.loadLocalPage("<title>Pending</title>", hidden = true) }
        awaitUi("Local document did not load") { activity.localView.title == "Pending" }
        instrumentation.runOnMainSync { report(false) }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            assertFalse(activity.search.isChallengeShowing())
            report(true)
        }
        awaitUi("No prompt for cf-mitigated") { activity.search.isChallengeShowing() }
        instrumentation.runOnMainSync {
            assertFalse(activity.model.searchState.value.inProgress)
            assertSame(activity.localView, activity.search.getChallengeWebView())
        }
    }

    @Test fun knownCloudflareOpensBeforeAnyDocumentCallbackAndCanBeCancelled() {
        instrumentation.runOnMainSync {
            activity.startWithKnownChallenge()
            assertTrue(activity.search.isChallengeShowing())
            assertSame(activity.localView, activity.search.getChallengeWebView())
            assertTrue(activity.localView.settings.blockNetworkLoads)
            assertFalse(activity.model.searchState.value.inProgress)
            assertTrue(activity.model.searchState.value.status.orEmpty().contains("Cloudflare"))
            activity.search.closeChallenge(true)
        }
        assertCancelled()
    }

    @Test fun hiddenChallengePausesThenDoneResumesTheSameDocument() {
        instrumentation.runOnMainSync {
            activity.loadLocalPage("<div id='challenge-stage'></div>", hidden = true)
        }
        awaitUi("No prompt for Cloudflare") { activity.search.getChallengeDoneButton()?.hasFocus() == true }
        press(KeyEvent.KEYCODE_DPAD_UP)
        awaitUi("Cloudflare controls still cover the page") {
            activity.localView.hasFocus() && activity.search.getChallengeDoneButton()?.isShown == false
        }
        press(KeyEvent.KEYCODE_BACK)
        awaitUi("Back did not restore Cloudflare controls") {
            activity.search.getChallengeDoneButton()?.hasFocus() == true
        }
        instrumentation.runOnMainSync {
            assertFalse(activity.model.searchState.value.inProgress)
            assertTrue(activity.model.searchState.value.status.orEmpty().contains("Cloudflare"))
            assertSame(activity.localView, activity.search.getChallengeWebView())
            activity.loadLocalPage("<title>Ready</title><script>window.BB = {IS_GUEST: !!''};</script>" +
                "<a href='tracker.php'>Search</a><table id='tor-tbl'></table>", hidden = false)
        }
        awaitUi("Local verification did not finish") { activity.localView.title == "Ready" && activity.localView.progress == 100 }
        instrumentation.runOnMainSync { activity.search.getChallengeDoneButton()!!.performClick() }
        awaitUi("Done did not return to results") { !activity.search.isChallengeShowing() }
        instrumentation.runOnMainSync {
            assertTrue(activity.search.isResultsShowing())
            assertTrue(activity.model.searchState.value.canResumeResults)
            assertFalse(activity.model.searchState.value.inProgress)
        }
    }

    @Test fun networkFailureOnPageTwoKeepsTheFirstPageWithoutReopeningVerification() {
        instrumentation.runOnMainSync {
            activity.loadLocalPage("""
                <title>First page</title><a href="login.php?logout">Logout</a>
                <a href="tracker.php?nm=offline&amp;start=50">2</a>
                <table id="tor-tbl"><tr><td><a href="viewforum.php?f=1105">Фильмы</a></td>
                <td><a href="viewtopic.php?t=12345">First local film WEB-DL 1080p</a></td>
                <td><a href="dl.php?t=12345">1 GB</a></td></tr></table>
                <script>window.fetch = function() { return Promise.reject(new Error('offline')); };</script>
            """.trimIndent(), hidden = false)
        }
        awaitUi("First page not ready") { activity.localView.title == "First page" && activity.localView.progress == 100 }
        instrumentation.runOnMainSync { activity.search.getChallengeDoneButton()!!.performClick() }
        awaitUi("Search did not finish with partial results") { activity.model.searchState.value.canResumeResults }
        instrumentation.runOnMainSync { assertFalse(activity.search.isChallengeShowing()) }
        compose.onNodeWithText("Показаны частичные результаты", substring = true).assertIsDisplayed()
        compose.onNodeWithText("First local film", substring = true).assertIsDisplayed()
    }

    @Test fun guestResultsRequireLoginAndCancellationKeepsSearchBlocked() {
        assertLoginBlocked("<a href='tracker.php'>Search</a><table id='tor-tbl'></table>")
    }

    @Test fun loginWithCaptchaAlsoBlocksSearchAfterBack() {
        assertLoginBlocked("<form action='login.php'><input name='login_username'>" +
            "<input name='login_password' type='password'><input name='captcha'></form>")
    }

    @Test fun standaloneCaptchaDoesNotMarkTheUserAsLoggedOut() {
        instrumentation.runOnMainSync {
            activity.model.updateAuth(ru.movieq.tv.data.SessionRepository.SessionData(cookies = "bb_session=fixture"))
            activity.model.setRuTrackerSiteCheckState(false, true)
            activity.loadLocalPage("<input name='captcha'>", hidden = true)
        }
        awaitUi("No captcha prompt") { activity.search.isChallengeShowing() }
        instrumentation.runOnMainSync {
            assertFalse(activity.model.authState.value.ruTrackerLoginRequired)
            activity.search.closeChallenge(true)
        }
        assertCancelled()
    }

    private fun assertLoginBlocked(html: String) {
        instrumentation.runOnMainSync {
            activity.model.updateAuth(ru.movieq.tv.data.SessionRepository.SessionData(cookies = "bb_session=fixture"))
            activity.model.setRuTrackerSiteCheckState(false, true)
            assertTrue(activity.model.authState.value.ruTrackerSearchAvailable)
            activity.loadLocalPage(html, hidden = true)
        }
        awaitUi("No login prompt") { activity.search.isChallengeShowing() }
        instrumentation.runOnMainSync {
            assertTrue(activity.model.authState.value.ruTrackerLoginRequired)
            activity.search.closeChallenge(true)
            val state = activity.model.sourceAuth(ru.movieq.tv.data.settings.SourceSearchMode.HTML)
            assertTrue(state.ruTrackerLoginRequired)
            assertFalse(state.ruTrackerSearchAvailable)
        }
        assertCancelled()
    }

    /** Opt-in session: the agent/user sends actual ADB remote keys while instrumentation holds the host. */
    @Test fun manualAdbSession() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("manualOffline") == "1")
        android.util.Log.i("OfflineDebug", "MANUAL_READY: local WebView and real search panel; network disabled")
        val deadline = SystemClock.uptimeMillis() + 180_000
        var open = true
        while (open && SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync { open = activity.search.isChallengeShowing() }
            if (open) Thread.sleep(100)
        }
        assertCancelled()
        android.util.Log.i("OfflineDebug", "MANUAL_CLOSED: no loading overlay, inactive search, root child count=1")
    }

    @Test fun shortOkClosesChallengeAndLoadingOverlay() {
        instrumentation.runOnMainSync { assertTrue(activity.search.getChallengeCloseButton()!!.requestFocus()) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertCancelled()
    }

    @Test fun longOkOnCloseButtonDoesNotSwitchBackToWebContent() {
        instrumentation.runOnMainSync { assertTrue(activity.search.getChallengeCloseButton()!!.requestFocus()) }
        press(KeyEvent.KEYCODE_DPAD_CENTER, long = true)
        assertCancelled()
    }

    @Test fun backReturnsToDoneAndUpReturnsToSameWebView() {
        instrumentation.runOnMainSync { activity.localView.requestFocus() }
        press(KeyEvent.KEYCODE_BACK)
        awaitUi("Back did not return to the panel") { activity.search.getChallengeDoneButton()?.hasFocus() == true }
        instrumentation.runOnMainSync {
            assertFalse(activity.isFinishing || activity.isDestroyed)
            assertTrue(activity.search.isChallengeShowing())
            assertTrue(activity.search.getChallengeDoneButton()!!.hasFocus())
            assertSame(activity.localView, activity.search.getChallengeWebView())
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        awaitUi("Up did not focus the original WebView") { activity.localView.hasFocus() }
        lateinit var hint: TextView
        instrumentation.runOnMainSync {
            assertFalse(activity.search.getChallengeDoneButton()!!.isShown)
            assertFalse(activity.search.getChallengeCloseButton()!!.isShown)
            hint = (activity.localView.parent as ViewGroup).descendants.filterIsInstance<TextView>()
                .single { it.text.toString() == "Нажмите Назад, чтобы вернуть кнопки" }
            assertTrue(hint.isShown)
        }
        press(KeyEvent.KEYCODE_BACK)
        awaitUi("Back did not restore the buttons") {
            !hint.isShown && activity.search.getChallengeDoneButton()?.hasFocus() == true
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrumentation.runOnMainSync { assertTrue(activity.search.getChallengeCloseButton()!!.hasFocus()) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertCancelled()
    }

    @Test fun longOkTogglesCursorBothWaysWithoutClosingDocument() {
        instrumentation.runOnMainSync { activity.localView.requestFocus(); assertTrue(activity.nativeNavigation()) }
        press(KeyEvent.KEYCODE_DPAD_CENTER, long = true)
        instrumentation.runOnMainSync { assertFalse(activity.nativeNavigation()); assertTrue(activity.search.isChallengeShowing()) }
        press(KeyEvent.KEYCODE_DPAD_CENTER, long = true)
        instrumentation.runOnMainSync { assertTrue(activity.nativeNavigation()); assertTrue(activity.search.isChallengeShowing()) }
    }
}
