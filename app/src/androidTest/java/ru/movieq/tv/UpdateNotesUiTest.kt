package ru.movieq.tv

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.update.MovieQRelease
import ru.movieq.tv.ui.settings.AppUpdateSettings

class UpdateNotesUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun updater(): AppUpdateSettings {
        val getter = MainActivity::class.java.getDeclaredMethod("getAppUpdate").apply { isAccessible = true }
        return getter.invoke(compose.activity) as AppUpdateSettings
    }

    @Test fun downloadShowsReceivedBytesAndKeepsCancelFocused() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val url = "http://127.0.0.1:${server.localPort}/update.apk".toHttpUrl()
            val asset = MovieQRelease.Asset("9.0.0", url, 2L * 1024 * 1024, "", "")
            compose.runOnIdle { updater().download(asset) }
            server.accept().use { socket ->
                socket.soTimeout = 5000
                val request = socket.getInputStream().bufferedReader()
                while (!request.readLine().isNullOrEmpty()) Unit
                val output = socket.getOutputStream()
                output.write("HTTP/1.1 200 OK\r\nContent-Length: ${asset.size}\r\n\r\n".toByteArray())
                output.write(ByteArray(1024 * 1024))
                output.flush()
                compose.waitUntil(5000) { compose.onAllNodesWithText("50%").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("1,0 из 2,0 МБ").assertExists()
                compose.onNodeWithText("Отмена").assertIsFocused()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.onNodeWithText("50%").assertDoesNotExist()
            }
        }
    }

    @Test fun scrollAndReturnToUpdateOffer() {
        val notes = (1..50).joinToString("\n") { "Изменение $it" }
        val asset = MovieQRelease.Asset("9.0.0", "https://example.com/".toHttpUrl(), 1L, "", notes)
        compose.runOnIdle { updater().showUpdate(asset) }
        fun press(key: Int) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        val button = compose.onNodeWithText("Что изменилось")
        compose.onNodeWithText("Изменение 1", substring = true).assertDoesNotExist()
        button.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        val scroll = compose.onNodeWithText(notes).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(scroll.value() > 0f)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Изменение 1", substring = true).assertDoesNotExist()
        button.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        button.assertIsFocused()
    }
}
