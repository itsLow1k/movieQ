package ru.movieq.tv

import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.ui.auth.buildLoginPrefillScript
import ru.movieq.tv.config.RuTrackerSite

class AuthPrefillOriginTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val loginUrl = RuTrackerSite.DEFAULT.loginUrl

    @Test fun trustedLoginFormStillReceivesTheCredentials() = verify(loginUrl, loginUrl, true)
    @Test fun foreignDocumentNeverReceivesTheCredentials() = verify("https://example.org/forum/login.php", loginUrl, false)
    @Test fun navigationToAnotherDocumentInvalidatesPendingAutofill() = verify(RuTrackerSite.DEFAULT.indexUrl, loginUrl, false)
    @Test fun formPostingToAnotherOriginNeverReceivesTheCredentials() = verify(loginUrl, "https://example.org/collect", false)

    private fun verify(actualUrl: String, formAction: String, expectedFill: Boolean) {
        val loaded = CountDownLatch(1)
        val inspected = CountDownLatch(1)
        var values = ""
        lateinit var web: WebView
        var created = false
        try {
            compose.runOnUiThread {
                web = WebView(compose.activity)
                created = true
                web.settings.javaScriptEnabled = true
                web.settings.blockNetworkLoads = true
                web.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
                }
                compose.activity.addContentView(web, ViewGroup.LayoutParams(600, 300))
                web.loadDataWithBaseURL(actualUrl,
                    """<form action="$formAction"><input name="login_username"><input name="login_password" type="password"></form>""",
                    "text/html", "UTF-8", null)
            }
            assertTrue(loaded.await(5, TimeUnit.SECONDS))
            compose.runOnUiThread {
                val script = buildLoginPrefillScript(
                    RuTrackerSite.DEFAULT,
                    SessionRepository.RuTrackerCredentials("test-user", "test-password"),
                    loginUrl
                )
                web.evaluateJavascript(script) {
                    web.evaluateJavascript("Array.prototype.slice.call(document.querySelectorAll('input')).map(function(x){return x.value}).join('|')") { raw ->
                        values = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
                        inspected.countDown()
                    }
                }
            }
            assertTrue(inspected.await(5, TimeUnit.SECONDS))
            assertEquals(if (expectedFill) "test-user|test-password" else "|", values)
        } finally {
            compose.runOnUiThread { if (created) { (web.parent as? ViewGroup)?.removeView(web); web.destroy() } }
        }
    }
}
