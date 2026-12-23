package ru.movieq.tv

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.config.JacRedServers
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.settings.RuTrackerInteraction
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.data.source.jacred.JacRedTrackerCatalog
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus.Kind
import ru.movieq.tv.ui.settings.*
import ru.movieq.tv.ui.state.AuthUiState
import java.io.File

class SourceDialogsConsistencyTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()
    private var mode by mutableIntStateOf(0)
    private var visible by mutableStateOf(false)
    private val url = "https://fixture.example"

    private fun host() {
        compose.runOnUiThread {
            compose.activity.root.addView(ComposeView(compose.activity).apply { setContent {
                if (visible) when (mode) {
                    0 -> RuTrackerDomainsDialog(RuTrackerSite.DEFAULT, emptyList(), emptySet(), onSave = {}, onDelete = { false },
                        onSelect = {}, onDismiss = { visible = false },
                        check = { RuTrackerDomainStatus(Kind.AVAILABLE, "Доступен · требуется вход") },
                        auth = AuthUiState(ruTrackerSiteAvailable = true), onRetryCurrent = {}, onChallenge = {})
                    1 -> HdRezkaDomainsDialog(url, listOf(url), AuthUiState(ruTrackerSiteAvailable = true),
                        onRetryCurrent = {}, onCheckLoginPage = {}, onSelect = {}, onDelete = {}, onDismiss = { visible = false })
                    else -> JacRedServersDialog(RuTrackerInteraction(jacRedUrl = url, jacRedApiKey = "fixture-key"), emptyList(), JacRedServers.publicUrls.toSet(),
                        onSave = {}, onDelete = { false }, onSelect = {}, onAdded = {}, onDismiss = { visible = false },
                        checkAvailability = { true }, loadTrackers = { JacRedTrackerCatalog(listOf("rutracker", "rutor")) })
                }
            } }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun open(index: Int) {
        compose.runOnUiThread { visible = false }
        compose.waitForIdle()
        compose.runOnUiThread { mode = index; visible = true }
        compose.waitForIdle()
    }

    private fun addLabel(index: Int) = if (index == 2) "Добавить сервер" else "Добавить домен"
    private fun deleteTag(index: Int) = when (index) {
        0 -> "delete-domain:rutracker.net"
        1 -> "delete-hdrezka-domain:$url"
        else -> "delete-server:$url"
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun button(label: String) = compose.onNode(hasText(label, substring = false) and hasClickAction())
    private fun waitForFocus(node: SemanticsNodeInteraction) {
        compose.waitUntil(5_000) { runCatching { node.assertIsFocused() }.isSuccess }
    }

    private fun assertLabelFits(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        button(label).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals("Button label is clipped: $label", label.length,
            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    private fun actionGeometry(window: Rect, labels: List<String>) = labels.map { label ->
        val rect = button(label).fetchSemanticsNode().boundsInRoot
        listOf(rect.left - window.left, rect.width, rect.height)
    }

    @Test fun allSourcesUseTheSameManagerActionsEditorAndDeleteLayout() {
        host()
        var manager: Rect? = null
        var managerActions: List<Rect>? = null
        var editorActions: List<List<Float>>? = null
        var deleteActions: List<List<Float>>? = null
        for (index in 0..2) {
            open(index)
            val frame = bounds("source-manager-window")
            screenshot("manager-$index", "source-manager-window")
            val actions = listOf(addLabel(index), "Проверить доступность", "Закрыть").map {
                assertLabelFits(it)
                button(it).fetchSemanticsNode().boundsInRoot
            }
            if (index == 0) { manager = frame; managerActions = actions }
            else { assertEquals(manager, frame); assertEquals(managerActions, actions) }
            button(addLabel(index)).performClick()
            val editor = bounds("source-editor-window")
            assertLabelFits("Сохранить и выбрать")
            val geometry = actionGeometry(editor, listOf("Сохранить и выбрать", "Назад"))
            if (index == 0) editorActions = geometry else assertEquals(editorActions, geometry)
            screenshot("editor-$index", "source-editor-window")
            button("Назад").performClick()
            waitForFocus(button(addLabel(index)))
            compose.onNodeWithTag(deleteTag(index)).performClick()
            waitForFocus(button("Назад"))
            val deletion = bounds("source-delete-window")
            val deleteGeometry = actionGeometry(deletion, listOf("Назад", if (index == 2) "Удалить сервер" else "Удалить домен"))
            if (index == 0) deleteActions = deleteGeometry else assertEquals(deleteActions, deleteGeometry)
            button("Назад").performClick()
            waitForFocus(compose.onNodeWithTag(deleteTag(index)))
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun okOpensAndReopensTheRuTrackerDomainKeyboard() {
        openEditor(0)
        assertKeyboardOpens(KeyEvent.KEYCODE_DPAD_CENTER)
        pressKey(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5000) { !isKeyboardVisible() }
        assertKeyboardOpens(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun okOpensTheHdRezkaDomainKeyboard() {
        openEditor(1)
        assertKeyboardOpens(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun okOpensTheJacRedAddressAndApiKeyKeyboards() {
        openEditor(2)
        assertKeyboardOpens(KeyEvent.KEYCODE_DPAD_CENTER)
        pressKey(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5000) { !isKeyboardVisible() }
        pressKey(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNode(isFocused() and isEditable() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertExists()
        assertKeyboardOpens(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    private fun openEditor(index: Int) {
        host()
        open(index)
        button(addLabel(index)).performClick()
        compose.onNode(isFocused() and isEditable() and hasAnyAncestor(hasTestTag("source-editor-window"))).assertExists()
        assertFalse(isKeyboardVisible())
    }

    private fun assertKeyboardOpens(keyCode: Int) {
        pressKey(keyCode)
        compose.waitUntil("the keyboard is visible", 5000) { isKeyboardVisible() }
    }

    private fun isKeyboardVisible(): Boolean = compose.runOnUiThread {
        WindowInspector.getGlobalWindowViews().any { view ->
            view.hasWindowFocus() && ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
    }

    private fun pressKey(keyCode: Int) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(automation.injectInputEvent(KeyEvent(downTime, SystemClock.uptimeMillis(), action, keyCode, 0), true))
        }
    }

    private fun screenshot(name: String, windowTag: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = compose.onNodeWithTag(windowTag).captureToImage().asAndroidBitmap()
        File(instrumentation.targetContext.filesDir, "review-source-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
