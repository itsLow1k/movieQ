package ru.movieq.tv

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.ui.auth.AuthWebViewController
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AuthPanelVisibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun settle() {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(250)
        instrumentation.waitForIdleSync()
    }

    private fun press(key: Int) {
        instrumentation.sendKeyDownUpSync(key)
        settle()
    }

    private fun holdConfirm() {
        val time = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(time, time, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        instrumentation.sendKeySync(KeyEvent(time, time + 600, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
        instrumentation.sendKeySync(KeyEvent(time, time + 650, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        settle()
    }

    private fun field(controller: AuthWebViewController, name: String): View =
        controller.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(controller) as View

    private fun script(web: WebView, expression: String): String {
        val completed = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync {
            web.evaluateJavascript(expression) { result = it; completed.countDown() }
        }
        assertTrue("JavaScript callback timed out", completed.await(5, TimeUnit.SECONDS))
        return result
    }

    @Test fun siteFocusHidesPanelAndBackRestoresItWithoutReloading() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var controller: AuthWebViewController
            scenario.onActivity { activity ->
                activity.onLoginRequestedFromSettings()
                controller = activity.javaClass.getDeclaredField("authController")
                    .apply { isAccessible = true }.get(activity) as AuthWebViewController
                controller.getWebView()!!.settings.blockNetworkLoads = true
            }
            settle()
            val web = controller.getWebView()!!
            // Wait for the asynchronous initial load to be scheduled, then replace it
            // with a local form. This test never needs a live account or network response.
            val deadline = SystemClock.uptimeMillis() + 5_000
            var initialLoadStarted = false
            while (!initialLoadStarted && SystemClock.uptimeMillis() < deadline) {
                instrumentation.runOnMainSync { initialLoadStarted = web.url != null }
                SystemClock.sleep(50)
            }
            assertTrue(initialLoadStarted)
            instrumentation.runOnMainSync {
                web.stopLoading()
                web.loadDataWithBaseURL("https://example.invalid/auth-test", "<html><body><input id='saved' value='unchanged'><div style='height:3000px'></div></body></html>", "text/html", "UTF-8", null)
            }
            val formDeadline = SystemClock.uptimeMillis() + 5_000
            val savedValue = "(document.getElementById('saved') || {}).value"
            var value = script(web, savedValue)
            while (value == "null" && SystemClock.uptimeMillis() < formDeadline) {
                SystemClock.sleep(50)
                value = script(web, savedValue)
            }
            assertEquals("Local form did not load", "\"unchanged\"", value)
            run {
                instrumentation.runOnMainSync {
                    assertTrue(controller.getDoneButton()!!.hasFocus())
                    assertEquals(View.VISIBLE, field(controller, "controlPanel").visibility)
                    assertEquals(View.GONE, field(controller, "returnToPanelHint").visibility)
                }
                repeat(3) { mode ->
                    press(KeyEvent.KEYCODE_DPAD_UP)
                    if (mode > 0) holdConfirm() // Native -> cursor -> native.
                    instrumentation.runOnMainSync {
                        assertTrue("Mode $mode: focus=${web.rootView.findFocus()}, panel=${field(controller, "controlPanel").visibility}", web.hasFocus())
                        assertEquals(View.GONE, field(controller, "controlPanel").visibility)
                        val hint = field(controller, "returnToPanelHint") as TextView
                        assertEquals(View.VISIBLE, hint.visibility)
                        assertEquals("Нажмите Назад, чтобы вернуть кнопки", hint.text.toString())
                        assertFalse(hint.isFocusable)
                        assertFalse(hint.isClickable)
                    }
                    assertEquals("\"unchanged\"", script(web, "document.getElementById('saved').value = 'unchanged'; window.marker = 42; window.scrollTo(0, 200); document.getElementById('saved').value"))
                    press(KeyEvent.KEYCODE_BACK)
                    instrumentation.runOnMainSync {
                        assertSame(web, controller.getWebView())
                        assertTrue(controller.getDoneButton()!!.hasFocus())
                        assertEquals(View.VISIBLE, field(controller, "controlPanel").visibility)
                        assertEquals(View.GONE, field(controller, "returnToPanelHint").visibility)
                    }
                    assertEquals("42", script(web, "window.marker"))
                    assertEquals("200", script(web, "window.scrollY"))
                    assertEquals("\"unchanged\"", script(web, "document.getElementById('saved').value"))
                }
                instrumentation.runOnMainSync {
                    controller.destroy()
                    assertFalse(controller.isShowing())
                    controller.openLoginWebView()
                    controller.getWebView()!!.settings.blockNetworkLoads = true
                }
                settle()
                instrumentation.runOnMainSync {
                    assertTrue(controller.getDoneButton()!!.hasFocus())
                    assertEquals(View.VISIBLE, field(controller, "controlPanel").visibility)
                    assertEquals(View.GONE, field(controller, "returnToPanelHint").visibility)
                }
            }
        }
    }
}
