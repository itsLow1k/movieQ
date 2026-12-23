package ru.movieq.tv

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem

@RunWith(AndroidJUnit4::class)
class SearchMenuFocusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun press(key: Int, held: Boolean = false) {
        val start = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(start, start, KeyEvent.ACTION_DOWN, key, 0))
        if (held) repeat(5) { repeat ->
            instrumentation.sendKeySync(KeyEvent(start, start + 100L * (repeat + 1), KeyEvent.ACTION_DOWN, key, repeat + 1))
        }
        instrumentation.sendKeySync(KeyEvent(start, start + 650, KeyEvent.ACTION_UP, key, 0))
        settle()
    }

    private fun settle() {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(350) // Includes subsequent Compose frames and button animation.
        instrumentation.waitForIdleSync()
    }

    private fun text(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        return node.text?.toString().orEmpty() + (0 until node.childCount).joinToString { text(node.getChild(it)) }
    }

    private fun assertFocused(label: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        var actual = ""
        do {
            val focused = instrumentation.uiAutomation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            actual = text(focused)
            if (actual.contains(label)) return
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Expected focus on $label, found $actual")
    }

    @Test fun menusReturnToTheirButtonsAcrossFramesAndRepeatedKeys() {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, OfflineSearchDebugActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as OfflineSearchDebugActivity
        try {
            val deadline = SystemClock.uptimeMillis() + 10_000
            var windowFocused = false
            while (!windowFocused && SystemClock.uptimeMillis() < deadline) {
                instrumentation.runOnMainSync { windowFocused = activity.hasWindowFocus() }
                SystemClock.sleep(50)
            }
            assertTrue("Offline host window did not gain focus", windowFocused)
            instrumentation.runOnMainSync {
                activity.search.searchResultsView.showResults("Offline focus", List(30) { TorrentItem(title = "Offline result $it [DUB]", url = "local:$it", seeds = "${30-it}") }, null)
            }
            settle()
            press(KeyEvent.KEYCODE_DPAD_UP)
            assertFocused("\u041e\u0437\u0432\u0443\u0447\u043a\u0430:")
            for (label in listOf("\u041e\u0437\u0432\u0443\u0447\u043a\u0430:", "\u0421\u043e\u0440\u0442\u0438\u0440\u043e\u0432\u043a\u0430:")) {
                if (label == "\u0421\u043e\u0440\u0442\u0438\u0440\u043e\u0432\u043a\u0430:") press(KeyEvent.KEYCODE_DPAD_RIGHT)
                assertFocused(label)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                // Sorting initially selects Seeds, one below the first option.
                if (label == "\u0421\u043e\u0440\u0442\u0438\u0440\u043e\u0432\u043a\u0430:") press(KeyEvent.KEYCODE_DPAD_UP)
                press(KeyEvent.KEYCODE_DPAD_UP, held = true)
                assertFocused(label)
                settle()
                assertFocused(label)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                press(KeyEvent.KEYCODE_BACK)
                assertFocused(label)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                assertFocused(label)
                val chosenLabel = text(instrumentation.uiAutomation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                press(KeyEvent.KEYCODE_BACK)
                assertFocused(chosenLabel)
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                assertFocused("Offline result")
                press(KeyEvent.KEYCODE_DPAD_UP)
                if (label == "\u0421\u043e\u0440\u0442\u0438\u0440\u043e\u0432\u043a\u0430:") press(KeyEvent.KEYCODE_DPAD_RIGHT)
                assertFocused(label)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
