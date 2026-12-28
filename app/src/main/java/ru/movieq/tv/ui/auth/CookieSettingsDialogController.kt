package ru.movieq.tv.ui.auth

import ru.movieq.tv.ui.common.isTouchDevice
import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import ru.movieq.tv.R
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.ui.common.ClipboardTextProvider
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.TvStyleHelper

class CookieSettingsDialogController(
    private val activity: Activity,
    private val root: FrameLayout,
    private val sessionRepository: SessionRepository,
    private val clipboardTextProvider: ClipboardTextProvider,
    private val scope: CoroutineScope,
    private val callback: Callback
) {
    interface Callback {
        fun onAuthCompleted(cookies: String?, userAgent: String?)
        fun onAuthCleared()
        fun onClosed()
    }

    private var cookieSettingsContainer: FrameLayout? = null

    fun show(currentCookies: String?, currentUserAgent: String?) {
        if (cookieSettingsContainer != null) return
        val container = FrameLayout(activity).also {
            it.setBackgroundColor(TvScreenColors.background.toArgb())
            cookieSettingsContainer = it
        }
        val settingsScroll = ScrollView(activity).apply { isFillViewport = true; clipChildren = false; clipToPadding = false }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val horizontal = UiUtils.dp(activity, if (activity.isTouchDevice()) 12 else TvLayout.screenHorizontal.value.toInt())
            val vertical = UiUtils.dp(activity, TvLayout.screenVertical.value.toInt())
            setPadding(horizontal, vertical, horizontal, vertical)
            clipChildren = false
            clipToPadding = false
        }
        val title = TextView(activity).apply {
            text = "Настройки Cookies"
            setTextColor(AppColors.TEXT_PRIMARY)
            textSize = if (activity.isTouchDevice()) 24f else 34f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val hint = TextView(activity).apply { text = "Изменения применяются только после кнопки «Сохранить». «Назад» закрывает без сохранения."; setTextColor(AppColors.TEXT_SECONDARY); textSize = 14f; setSingleLine(false); setPadding(0, UiUtils.dp(activity, 6), 0, UiUtils.dp(activity, 10)) }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val inset = UiUtils.dp(activity, if (activity.isTouchDevice()) 10 else TvLayout.panelPadding.value.toInt())
            setPadding(inset, inset, inset, inset)
            background = TvStyleHelper.panelBackground(activity)
            clipChildren = false
            clipToPadding = false
        }

        val cookiesInput = EditText(activity).apply { this.hint = activity.getString(R.string.cookie_input_hint); setSingleLine(false); minLines = 4; maxLines = 5; setText(currentCookies.orEmpty()); TvStyleHelper.styleTvEditText(this) }
        val userAgentInput = EditText(activity).apply { this.hint = "User-Agent"; setSingleLine(false); minLines = 2; maxLines = 3; setText(currentUserAgent.orEmpty()); TvStyleHelper.styleTvEditText(this) }
        loadSavedAuthSettingsIfNeeded(currentCookies, currentUserAgent, cookiesInput, userAgentInput)
        val saveButton = button("Сохранить", 18f).also { TvStyleHelper.stylePrimaryButton(it) }

        saveButton.setOnClickListener {
            val userAgent = userAgentInput.text.toString().trim()
            val editedCookies = cookiesInput.text.toString().trim()
            if (editedCookies.isEmpty()) callback.onAuthCleared()
            else callback.onAuthCompleted(editedCookies, userAgent)
            close()
        }
        val pasteCookiesButton = secondaryButton("Вставить", 15f).apply { setOnClickListener { pasteTo(cookiesInput, "Текст вставлен. Нажмите «Сохранить», чтобы применить.") } }
        val clearCookiesButton = secondaryButton("Очистить", 15f).apply { setOnClickListener { cookiesInput.setText(""); Toast.makeText(activity, "Поле очищено. Нажмите «Сохранить», чтобы применить.", Toast.LENGTH_SHORT).show(); cookiesInput.requestFocus() } }
        val pasteUserAgentButton = secondaryButton("Вставить", 15f).apply { setOnClickListener { pasteTo(userAgentInput, "User-Agent вставлен. Нажмите «Сохранить», чтобы применить.") } }
        val clearUserAgentButton = secondaryButton("Очистить", 15f).apply { setOnClickListener { userAgentInput.setText(""); Toast.makeText(activity, "User-Agent очищен. Нажмите «Сохранить», чтобы применить.", Toast.LENGTH_SHORT).show(); userAgentInput.requestFocus() } }
        val cancelButton = secondaryButton("Назад", 18f).apply { setOnClickListener { close() } }
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; clipChildren = false; clipToPadding = false; setPadding(UiUtils.dp(activity, 4), 0, UiUtils.dp(activity, 4), UiUtils.dp(activity, 4)) }
        val saveParams = LinearLayout.LayoutParams(0, UiUtils.dp(activity, 48), 1f).apply { setMargins(0, UiUtils.dp(activity, 18), UiUtils.dp(activity, 8), 0) }
        val cancelParams = LinearLayout.LayoutParams(0, UiUtils.dp(activity, 48), 1f).apply { setMargins(UiUtils.dp(activity, 8), UiUtils.dp(activity, 18), 0, 0) }
        buttons.addView(saveButton, saveParams); buttons.addView(cancelButton, cancelParams)
        configureNavigation(cookiesInput, userAgentInput, pasteCookiesButton, clearCookiesButton, pasteUserAgentButton, clearUserAgentButton, saveButton, cancelButton)

        layout.addView(label("Cookies RuTracker"))
        layout.addView(buildCookieFieldRow(cookiesInput, pasteCookiesButton, clearCookiesButton, UiUtils.dp(activity, 128)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout.addView(label("User-Agent"))
        layout.addView(buildCookieFieldRow(userAgentInput, pasteUserAgentButton, clearUserAgentButton, UiUtils.dp(activity, 82)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(title); content.addView(hint); content.addView(layout)
        settingsScroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(settingsScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cookiesInput.requestFocus()
    }

    private fun loadSavedAuthSettingsIfNeeded(currentCookies: String?, currentUserAgent: String?, cookiesInput: EditText, userAgentInput: EditText) {
        if (!currentCookies.isNullOrEmpty() && !currentUserAgent.isNullOrEmpty()) return
        scope.launch {
            if (cookieSettingsContainer == null) return@launch
            if (currentCookies.isNullOrEmpty()) {
                try {
                    val saved = sessionRepository.getSavedCookiesAsync()
                    if (cookiesInput.text.isEmpty()) cookiesInput.setText(saved)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(activity, "Не удалось прочитать cookies RuTracker", Toast.LENGTH_LONG).show()
                }
            }
            if (currentUserAgent.isNullOrEmpty()) userAgentInput.setText(sessionRepository.getSavedUserAgentAsync())
        }
    }

    // focusable-параметр убран: единственный вызов (secondaryButton) всегда
    // передавал true — параметр был мёртвым и никогда не варьировался.
    private fun button(text: String, textSize: Float): Button = Button(activity).apply { this.text = text; this.textSize = textSize; isAllCaps = false; isFocusable = true }
    private fun secondaryButton(text: String, textSize: Float): Button = button(text, textSize).also { TvStyleHelper.styleSecondaryButton(it) }

    private fun pasteTo(input: EditText, message: String) { val text = clipboardTextProvider.getText(); if (text.isEmpty()) { Toast.makeText(activity, "Буфер обмена пуст", Toast.LENGTH_SHORT).show(); return }; input.setText(text.trim()); input.setSelection(input.text.length); Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() }

    private fun configureNavigation(cookiesInput: EditText, userAgentInput: EditText, pasteCookiesButton: Button, clearCookiesButton: Button, pasteUserAgentButton: Button, clearUserAgentButton: Button, saveButton: Button, cancelButton: Button) {
        cookiesInput.nextFocusDownId = View.NO_ID
        cookiesInput.setOnKeyListener { _, keyCode, event -> when { event.action == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK -> { close(); true }; event.action == KeyEvent.ACTION_UP && isConfirmKey(keyCode) -> { showKeyboard(cookiesInput); true }; event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> { moveFocusFromInput(cookiesInput, pasteCookiesButton); true }; event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { moveFocusFromInput(cookiesInput, userAgentInput); true }; else -> false } }
        userAgentInput.setOnKeyListener { _, keyCode, event -> when { event.action == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK -> { close(); true }; event.action == KeyEvent.ACTION_UP && isConfirmKey(keyCode) -> { showKeyboard(userAgentInput); true }; event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP -> { moveFocusFromInput(userAgentInput, cookiesInput); true }; event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> { moveFocusFromInput(userAgentInput, pasteUserAgentButton); true }; event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { moveFocusFromInput(userAgentInput, saveButton); true }; else -> false } }
        pasteCookiesButton.setOnKeyListener { view, keyCode, event -> handleButtonNavigation(view, event, keyCode, left = cookiesInput, right = clearCookiesButton, down = pasteUserAgentButton) }
        clearCookiesButton.setOnKeyListener { view, keyCode, event -> handleButtonNavigation(view, event, keyCode, left = pasteCookiesButton, up = cookiesInput, down = clearUserAgentButton) }
        pasteUserAgentButton.setOnKeyListener { view, keyCode, event -> handleButtonNavigation(view, event, keyCode, left = userAgentInput, right = clearUserAgentButton, up = pasteCookiesButton, down = saveButton) }
        clearUserAgentButton.setOnKeyListener { view, keyCode, event -> handleButtonNavigation(view, event, keyCode, left = pasteUserAgentButton, up = clearCookiesButton, down = saveButton) }
        saveButton.setOnKeyListener { view, keyCode, event -> handleButtonNavigation(view, event, keyCode, right = cancelButton, up = pasteUserAgentButton) }
        cancelButton.setOnKeyListener { view, keyCode, event -> handleButtonNavigation(view, event, keyCode, left = saveButton, up = clearUserAgentButton) }
    }

    private fun handleButtonNavigation(view: View, event: KeyEvent, keyCode: Int, left: View? = null, right: View? = null, up: View? = null, down: View? = null): Boolean = when {
        event.action == KeyEvent.ACTION_UP && isConfirmKey(keyCode) -> true.also { view.performClick() }
        event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT && left != null -> true.also { left.requestFocus() }
        event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && right != null -> true.also { right.requestFocus() }
        event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP && up != null -> true.also { up.requestFocus() }
        event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && down != null -> true.also { down.requestFocus() }
        else -> false
    }

    private fun moveFocusFromInput(input: EditText, target: View) {
        hideKeyboard(input)
        target.requestFocus()
    }

    private fun hideKeyboard(view: View) {
        val inputMethodManager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        inputMethodManager?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun showKeyboard(input: EditText) {
        input.requestFocus()
        input.post {
            val inputMethodManager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            inputMethodManager?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun isConfirmKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER

    private fun buildCookieFieldRow(input: EditText, pasteButton: Button, clearButton: Button, inputHeight: Int): LinearLayout {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP; clipChildren = false; clipToPadding = false }
        val actions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP; clipChildren = false; clipToPadding = false }
        actions.addView(pasteButton, LinearLayout.LayoutParams(0, UiUtils.dp(activity, 54), 1f).apply { setMargins(0, 0, UiUtils.dp(activity, 6), 0) })
        actions.addView(clearButton, LinearLayout.LayoutParams(0, UiUtils.dp(activity, 54), 1f).apply { setMargins(UiUtils.dp(activity, 6), 0, 0, 0) })
        if (activity.isTouchDevice()) {
            row.orientation = LinearLayout.VERTICAL
            row.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, inputHeight))
            row.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(activity, 54)))
            return row
        }
        row.addView(input, LinearLayout.LayoutParams(0, inputHeight, 1f))
        row.addView(actions, LinearLayout.LayoutParams(UiUtils.dp(activity, 272), UiUtils.dp(activity, 54)).apply { setMargins(UiUtils.dp(activity, 14), 0, 0, 0) })
        return row
    }

    private fun label(text: String): TextView = TextView(activity).apply { this.text = text; setTextColor(AppColors.TEXT_PRIMARY); textSize = 16f; setPadding(0, UiUtils.dp(activity, 12), 0, UiUtils.dp(activity, 4)) }
    fun isShowing(): Boolean = cookieSettingsContainer != null
    fun close() { cookieSettingsContainer?.let { root.removeView(it); cookieSettingsContainer = null; callback.onClosed() } }
}
