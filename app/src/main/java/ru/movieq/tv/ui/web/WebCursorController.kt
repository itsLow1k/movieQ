package ru.movieq.tv.ui.web

import ru.movieq.tv.ui.common.isTouchDevice
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.theme.TvStyleHelper
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.settings.CursorSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class WebCursorController(private val context: Context) {
    interface PanelFocusProvider {
        fun focusControlPanel(): Boolean
        fun focusWebContent(): Boolean
        fun focusSiblingPanelButton(forward: Boolean)
    }

    private val cursorView: View = buildCursorView(context)
    private val preferences = AppPreferences(context)
    private var settings = CursorSettings()
    private var settingsJob: Job? = null
    private var panelFocusProvider: PanelFocusProvider? = null
    private var targetWebView: WebView? = null
    private var host: FrameLayout? = null
    private var cursorX = 0f
    private var cursorY = 0f
    private var nativeNavigationMode = false
    private val inputState = CursorInputState()
    private var controlPanel: View? = null
    private var returnToPanelHint: TextView? = null
    private val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ ->
        updateVisibility()
    }

    fun bindNavigationHint(view: TextView) {
        val text = "Вверх — скрыть кнопки и перейти на сайт. Назад — вернуть кнопки.\nУдерживайте OK, чтобы переключить курсор."
        view.text = SpannableString(text).apply {
            listOf("OK", "Назад", "Вверх").forEach { key ->
                Regex(Regex.escape(key)).findAll(text).forEach { match ->
                    val start = match.range.first
                    val end = match.range.last + 1
                    setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(AppColors.TEXT_PRIMARY), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
    }

    private fun updateVisibility() {
        val onSite = targetWebView?.hasFocus() == true
        cursorView.visibility = if (onSite && !nativeNavigationMode) View.VISIBLE else View.INVISIBLE
        controlPanel?.visibility = if (onSite) View.GONE else View.VISIBLE
        returnToPanelHint?.visibility = if (onSite) View.VISIBLE else View.GONE
    }

    fun setPanelFocusProvider(panelFocusProvider: PanelFocusProvider?) {
        this.panelFocusProvider = panelFocusProvider
    }

    /** BACK leaves web content for the app controls without navigating or closing the page. */
    fun returnToPanelOnBack(): Boolean {
        val webView = targetWebView ?: return false
        if (host == null || !webView.hasFocus()) return false
        if (!focusControlPanel()) return false
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(webView.windowToken, 0)
        return true
    }

    fun attach(host: FrameLayout, target: WebView, panel: View? = null) {
        this.host?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(focusListener)
        inputState.reset()
        settingsJob?.cancel()
        settingsJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            preferences.cursorSettingsFlow.collect { settings = it }
        }
        this.host = host
        targetWebView = target
        nativeNavigationMode = true
        controlPanel = panel
        if (panel != null && context.isTouchDevice()) {
            // Reserve the panel's actual height so the last field on the page stays reachable.
            panel.addOnLayoutChangeListener { _, _, top, _, _, _, _, _, _ ->
                val params = target.layoutParams as FrameLayout.LayoutParams
                val bottom = (host.height - top).coerceAtLeast(0)
                if (params.bottomMargin != bottom) {
                    params.bottomMargin = bottom
                    target.layoutParams = params
                }
            }
        } else if (panel != null) addReturnHint(host)
        host.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        updateVisibility()
        (cursorView.parent as? ViewGroup)?.removeView(cursorView)
        host.addView(cursorView, FrameLayout.LayoutParams(CURSOR_SIZE, CURSOR_SIZE))
        host.post {
            if (this.host !== host || targetWebView !== target) return@post
            if (cursorX <= 0f || cursorY <= 0f) {
                cursorX = maxOf(CURSOR_SIZE.toFloat(), host.width / 2f)
                cursorY = maxOf(CURSOR_SIZE.toFloat(), host.height / 2f)
            }
            move(0f, 0f)
        }
    }

    private fun addReturnHint(host: FrameLayout) {
        returnToPanelHint = TextView(context).apply {
            text = SpannableString("Нажмите Назад, чтобы вернуть кнопки").apply {
                val start = indexOf("Назад")
                setSpan(StyleSpan(Typeface.BOLD), start, start + "Назад".length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = 14f
            setTextColor(AppColors.TEXT_SECONDARY)
            setPadding(UiUtils.dp(context, 12), UiUtils.dp(context, 6), UiUtils.dp(context, 12), UiUtils.dp(context, 6))
            background = TvStyleHelper.panelBackground(context)
            isFocusable = false
            isClickable = false
            visibility = View.GONE
        }
        host.addView(returnToPanelHint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = UiUtils.dp(context, 12) })
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (handleConfirmKey(event)) return true
        if (nativeNavigationMode) {
            inputState.resetMovement()
            return false
        }
        val webView = targetWebView ?: return false
        if (host == null || !webView.hasFocus()) {
            inputState.resetMovement()
            return false
        }
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val heldMs = inputState.arrowDown(
                    keyCode, event.downTime, event.eventTime, event.repeatCount > 0
                ) ?: return true
                val step = settings.movementStep(
                    heldMs, event.repeatCount > 0
                )
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> move(0f, -step)
                    KeyEvent.KEYCODE_DPAD_DOWN -> move(0f, step)
                    KeyEvent.KEYCODE_DPAD_LEFT -> move(-step, 0f)
                    else -> move(step, 0f)
                }
            } else if (event.action == KeyEvent.ACTION_UP) inputState.arrowUp(keyCode)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_UP) click()
            return true
        }
        return false
    }

    fun handleGlobalKey(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && targetWebView?.hasFocus() == false) {
            // Keep Android focus search from moving off the panel before key-up.
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) focusWebContent()
            return true
        }
        if (handleKey(event)) return true
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == KeyEvent.KEYCODE_MENU && focusControlPanel()) return true
        return false
    }

    fun detach(target: WebView?) {
        if (target != null && targetWebView !== target) return
        settingsJob?.cancel()
        settingsJob = null
        host?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(focusListener)
        controlPanel = null
        returnToPanelHint = null
        (cursorView.parent as? ViewGroup)?.removeView(cursorView)
        targetWebView = null
        host = null
        nativeNavigationMode = false
        inputState.reset()
        cursorView.visibility = View.VISIBLE
    }

    private fun buildCursorView(context: Context): View = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(AppColors.CURSOR_FILL)
            setStroke(UiUtils.dp(context, 3), AppColors.CURSOR_STROKE)
        }
        elevation = 24f
        isFocusable = false
        isClickable = false
    }

    private fun handleConfirmKey(event: KeyEvent): Boolean {
        if (targetWebView == null || host == null) return false
        val keyCode = event.keyCode
        val isEnter = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
        if (!isEnter) return false
        if (targetWebView?.hasFocus() != true) {
            return inputState.confirmOutsideContent(event.action == KeyEvent.ACTION_UP)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val longPress = event.isLongPress || event.repeatCount > 0
            if (inputState.confirmDown(longPress)) {
                nativeNavigationMode = !nativeNavigationMode
                updateVisibility()
            }
            // Consume every repeat, even if the mode changed on the first repeat.
            return longPress
        }
        if (event.action == KeyEvent.ACTION_UP) {
            return inputState.confirmUp() || event.isCanceled
        }
        return false
    }

    fun focusControlPanel(): Boolean {
        // A button inside a GONE panel cannot take focus.
        controlPanel?.visibility = View.VISIBLE
        val focused = panelFocusProvider?.focusControlPanel() == true
        inputState.resetMovement()
        updateVisibility()
        return focused
    }

    private fun focusWebContent(): Boolean {
        if (panelFocusProvider?.focusWebContent() != true) return false
        updateVisibility()
        return true
    }

    private fun move(dx: Float, dy: Float) {
        val h = host ?: return
        val webView = targetWebView ?: return
        val maxX = maxOf(CURSOR_SIZE.toFloat(), h.width - CURSOR_SIZE.toFloat())
        val maxY = maxOf(CURSOR_SIZE.toFloat(), h.height - CURSOR_SIZE.toFloat())
        val nextX = clamp(cursorX + dx, CURSOR_SIZE / 2f, maxX - CURSOR_SIZE / 2f)
        val nextY = clamp(cursorY + dy, CURSOR_SIZE / 2f, maxY - CURSOR_SIZE / 2f)
        if (dy < 0 && nextY <= CURSOR_SIZE && webView.scrollY > 0) webView.scrollBy(0, dy.toInt()) else if (dy > 0 && nextY >= maxY - CURSOR_SIZE) webView.scrollBy(0, dy.toInt())
        cursorX = nextX; cursorY = nextY
        cursorView.x = cursorX - CURSOR_SIZE / 2f
        cursorView.y = cursorY - CURSOR_SIZE / 2f
    }

    private fun clamp(value: Float, min: Float, max: Float): Float = maxOf(min, minOf(max, value))

    private fun click() {
        val webView = targetWebView ?: return
        val h = host ?: return
        val overlay = findClickableViewAt(h, cursorX, cursorY)
        if (overlay != null && overlay !== webView) { overlay.requestFocus(); overlay.performClick(); return }
        val now = SystemClock.uptimeMillis()
        val targetX = cursorX - webView.left
        val targetY = cursorY - webView.top
        webView.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, targetX, targetY, 0))
        webView.dispatchTouchEvent(MotionEvent.obtain(now, now + 80, MotionEvent.ACTION_UP, targetX, targetY, 0))
    }

    private fun findClickableViewAt(view: View, x: Float, y: Float): View? {
        if (view === cursorView || view.visibility != View.VISIBLE) return null
        if (view is ViewGroup) for (i in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(i)
            findClickableViewAt(child, x - child.x, y - child.y)?.let { return it }
        }
        val inside = x >= 0 && y >= 0 && x <= view.width && y <= view.height
        return if (inside && view !== targetWebView && (view.isClickable || view.isFocusable)) view else null
    }

    companion object {
        private const val CURSOR_SIZE = 34
    }
}
