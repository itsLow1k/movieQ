package ru.movieq.tv

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.update.MovieQRelease
import ru.movieq.tv.ui.settings.AppUpdateSettings

class UpdateNotesUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun scrollAndReturnToUpdateOffer() {
        val notes = (1..50).joinToString("\n") { "Изменение $it" }
        val asset = MovieQRelease.Asset("9.0.0", "https://example.com/".toHttpUrl(), 1L, "", notes)
        compose.runOnIdle {
            val getter = MainActivity::class.java.getDeclaredMethod("getAppUpdate").apply { isAccessible = true }
            (getter.invoke(compose.activity) as AppUpdateSettings).showUpdate(asset)
        }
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
