package ru.movieq.tv.ui.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.RenderProcessGoneDetail
import ru.movieq.tv.ui.ChallengeChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerRequestPolicy
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.common.WebDocumentProbeGuard
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvStyleHelper
import ru.movieq.tv.ui.web.WebCursorController

class AuthWebViewController(
    private val activity: Activity,
    private val root: FrameLayout,
    private val webCursorController: WebCursorController,
    private val sessionRepository: SessionRepository,
    private val scope: CoroutineScope,
    private val callback: Callback
) {
    interface Callback {
        fun onAuthCompleted(cookies: String?, userAgent: String?)
        fun onAuthCancelled()
    }

    private var webContainer: FrameLayout? = null
    private var webView: WebView? = null
    private var progressBar: ProgressBar? = null
    private var doneButton: Button? = null
    private var prefillButton: Button? = null
    private var backButton: Button? = null
    private var userAgent: String? = null
    private var loginFinished = false
    private var openedSessionProbe = false
    private var pageGeneration = 0L
    private var pageLoading = true
    private val inspectionGuard = WebDocumentProbeGuard()
    private var loginProbeJob: Job? = null
    private var statusText: TextView? = null
    private var blockedGeneration: Long? = null
    private var controlPanel: View? = null
    private var returnToPanelHint: TextView? = null
    private val panelFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ ->
        val onSite = webView?.hasFocus() == true
        controlPanel?.visibility = if (onSite) View.GONE else View.VISIBLE
        returnToPanelHint?.visibility = if (onSite) View.VISIBLE else View.GONE
    }
    private var credentials = SessionRepository.RuTrackerCredentials()

    @SuppressLint("SetJavaScriptEnabled")
    fun openLoginWebView(challengeSite: RuTrackerSite? = null, verifySearch: Boolean = false) {
        if (webView != null) return
        loginFinished = false
        openedSessionProbe = false
        credentials = SessionRepository.RuTrackerCredentials()
        val container = FrameLayout(activity).also { it.setBackgroundColor(AppColors.black(activity)); webContainer = it }
        val view = try {
            WebView(activity).also { webView = it }
        } catch (e: Throwable) {
            AppErrorLogger.log(TAG, "Failed to create auth WebView", e)
            webContainer = null
            Toast.makeText(activity, "Не удалось открыть WebView для входа: ${e.localizedMessage ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            callback.onAuthCancelled()
            return
        }
        progressBar = ProgressBar(activity)
        val settings: WebSettings = view.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.loadsImagesAutomatically = true
        settings.blockNetworkImage = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { view.settings.safeBrowsingEnabled = true }
        }
        userAgent = settings.userAgentString
        sessionRepository.configureCookieManagerForWebView(view)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.webChromeClient = object : ChallengeChromeClient() {
            override fun onChallengeBlocked() {
                if (webView !== view) return
                blockedGeneration = pageGeneration
                progressBar?.visibility = View.GONE
                statusText?.text = ChallengeChromeClient.BLOCKED
                view.visibility = View.INVISIBLE
                doneButton?.isEnabled = false
                backButton?.requestFocus()
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (webView !== view) return
                progressBar?.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                if (newProgress >= 100 && challengeSite == null) checkLoginState(view)
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (webView !== view) return
                pageGeneration++
                if (blockedGeneration != null) {
                    blockedGeneration = null
                    view.visibility = View.VISIBLE
                    doneButton?.isEnabled = true
                }
                pageLoading = true
                inspectionGuard.invalidate()
                Log.d(TAG, "onPageStarted document=$pageGeneration")
                statusText?.text = "Загружаю страницу входа…"
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (challengeSite != null && challengeSite.host != sessionRepository.ruTrackerSite.host &&
                    request.isForMainFrame && !RuTrackerRequestPolicy.isTrusted(request.url.toString(), challengeSite)
                ) {
                    statusText?.text = "Сайт перенаправил запрос за пределы ${challengeSite.host}."
                    focusControlPanel()
                    return true
                }
                return shouldBlockUrl(request.url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    Log.w(TAG, "Auth WebView main frame error: ${error.errorCode} ${error.description}")
                    if (webView === view && challengeSite != null) {
                        statusText?.text = "Страница ${challengeSite.host} не загрузилась: ${error.description}."
                        focusControlPanel()
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (webView === view) {
                    close(false, notify = false, rendererGone = true)
                    root.post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            callback.onAuthCancelled()
                            Toast.makeText(activity, "WebView закрылся при загрузке страницы. Откройте сайт снова.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (webView !== view) return
                Log.d(TAG, "onPageFinished document=$pageGeneration urlMatches=${url == view.url}")
                if (challengeSite == null) checkLoginState(view)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (webView !== view) return
                Log.d(TAG, "onPageCommitVisible document=$pageGeneration")
                if (challengeSite == null) checkLoginState(view)
                else if (blockedGeneration != pageGeneration) statusText?.text = challengeInstructions(challengeSite)
            }
        }
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        controlPanel = buildTvControlPanel(challengeSite)
        container.addView(controlPanel, buildTvControlPanelParams())
        returnToPanelHint = TextView(activity).apply {
            text = SpannableString("Нажмите Назад, чтобы вернуть кнопки").apply {
                val start = indexOf("Назад")
                setSpan(StyleSpan(Typeface.BOLD), start, start + "Назад".length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = 14f
            setTextColor(AppColors.TEXT_SECONDARY)
            setPadding(UiUtils.dp(activity, 12), UiUtils.dp(activity, 6), UiUtils.dp(activity, 12), UiUtils.dp(activity, 6))
            background = TvStyleHelper.panelBackground(activity)
            isFocusable = false
            isClickable = false
            visibility = View.GONE
        }
        container.addView(returnToPanelHint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = UiUtils.dp(activity, 12) })
        container.viewTreeObserver.addOnGlobalFocusChangeListener(panelFocusListener)
        webCursorController.attach(container, view)
        webCursorController.useNativeNavigationByDefault()
        val progressParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        progressParams.topMargin = UiUtils.dp(activity, 24)
        container.addView(progressBar, progressParams)
        root.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        container.post { doneButton?.requestFocus() }
        if (challengeSite == null) {
            loginProbeJob = scope.launch {
                while (webView === view && !loginFinished) {
                    checkLoginState(view)
                    delay(1_000L)
                }
            }
        }
        scope.launch {
            if (challengeSite == null) credentials = withContext(Dispatchers.IO) {
                runCatching { sessionRepository.getRuTrackerCredentialsAsync() }
                    .getOrElse { error ->
                        AppErrorLogger.log(TAG, "Cannot load RuTracker credentials", error)
                        Log.w(TAG, "Cannot load RuTracker credentials", error)
                        SessionRepository.RuTrackerCredentials()
                    }
            }
            try {
                ExternalNetwork.awaitWebViewProxy()
                if (webView !== view) return@launch
                updatePrefillButtonState()
                val site = challengeSite ?: sessionRepository.ruTrackerSite
                view.loadUrl(if (verifySearch || challengeSite != null) RuTrackerAvailabilityPolicy.probeUrl(site) else site.loginUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (webView !== view) return@launch
                AppErrorLogger.log(TAG, "Failed to open login page", e)
                Toast.makeText(activity, "Ошибка открытия страницы входа: ${e.localizedMessage ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                close(false)
                return@launch
            }
        }
    }

    private fun shouldBlockUrl(uri: Uri?): Boolean {
        val scheme = uri?.scheme ?: return true
        if ("http".equals(scheme, true) || "https".equals(scheme, true)) return false
        Toast.makeText(activity, "Внешняя ссылка заблокирована — вход остаётся внутри приложения", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun buildTvControlPanel(challengeSite: RuTrackerSite?): LinearLayout {
        val panel = LinearLayout(activity)
        panel.orientation = LinearLayout.VERTICAL
        panel.gravity = Gravity.CENTER
        panel.setPadding(UiUtils.dp(activity, 20), UiUtils.dp(activity, 14), UiUtils.dp(activity, 20), UiUtils.dp(activity, 14))
        panel.background = TvStyleHelper.panelBackground(activity)
        val buttonsRow = LinearLayout(activity)
        buttonsRow.orientation = LinearLayout.HORIZONTAL
        buttonsRow.gravity = Gravity.CENTER
        doneButton = if (challengeSite == null) panelButton("Готово — забрать cookies") { finishAuthManually() }
            else panelButton("Готово") { close(false) }
        prefillButton = if (challengeSite == null) panelButton("Заполнить и войти") { prefillLoginFormManually() } else null
        backButton = panelButton("Назад") { goBackOrClose() }
        updatePrefillButtonState()
        val params = LinearLayout.LayoutParams(0, UiUtils.dp(activity, 52), 1f)
        params.setMargins(UiUtils.dp(activity, 8), 0, UiUtils.dp(activity, 8), 0)
        buttonsRow.addView(doneButton, params)
        prefillButton?.let { buttonsRow.addView(it, params) }
        buttonsRow.addView(backButton, params)
        panel.addView(buttonsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val hint = TextView(activity).apply {
            textSize = 15f
            setTextColor(AppColors.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setLineSpacing(UiUtils.dp(activity, 4).toFloat(), 1f)
            minLines = 2
            isFocusable = false
            webCursorController.bindNavigationHint(this)
        }
        statusText = TextView(activity).apply {
            text = if (challengeSite == null) "Войдите на сайте. Если появится капча — сначала пройдите её."
                else "Загружаю страницу входа…"
            textSize = 14f
            setTextColor(AppColors.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setLineSpacing(UiUtils.dp(activity, 3).toFloat(), 1f)
        }
        val statusParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(UiUtils.dp(activity, 8), UiUtils.dp(activity, 10), UiUtils.dp(activity, 8), 0)
        }
        panel.addView(statusText, statusParams)
        val hintParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        hintParams.setMargins(UiUtils.dp(activity, 8), UiUtils.dp(activity, 10), UiUtils.dp(activity, 8), 0)
        panel.addView(hint, hintParams)
        return panel
    }

    private fun challengeInstructions(site: RuTrackerSite): String =
        "Пройдите проверку на ${site.host}, если она появится, и нажмите «Готово»."

    private fun panelButton(textValue: String, action: () -> Unit): Button = Button(activity).apply {
        text = textValue
        textSize = 16f
        isAllCaps = false
        isFocusable = true
        isFocusableInTouchMode = true
        TvStyleHelper.styleFocusableButton(this)
        setOnClickListener { action() }
        setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_UP && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                action()
                true
            } else {
                false
            }
        }
    }

    private fun updatePrefillButtonState() {
        val enabled = credentials.login.isNotBlank() && credentials.password.isNotBlank()
        prefillButton?.apply {
            isEnabled = enabled
            isFocusable = enabled
            isClickable = enabled
            alpha = if (enabled) 1f else DISABLED_BUTTON_ALPHA
        }
    }

    private fun buildTvControlPanelParams(): FrameLayout.LayoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(UiUtils.dp(activity, 24), 0, UiUtils.dp(activity, 24), UiUtils.dp(activity, 24)) }

    private fun checkLoginState(view: WebView, manual: Boolean = false) {
        if (blockedGeneration == pageGeneration) {
            if (manual) Toast.makeText(activity, ChallengeChromeClient.BLOCKED, Toast.LENGTH_LONG).show()
            return
        }
        if (loginFinished || webView !== view) return
        // Probe the DOM even before onPageFinished: redirects and pending resources can
        // leave that callback behind a page that is already visible and usable.
        if (!sessionRepository.isRuTrackerUrl(view.url)) {
            if (manual) Toast.makeText(activity, "Дождитесь загрузки страницы RuTracker", Toast.LENGTH_SHORT).show()
            return
        }
        val generation = pageGeneration
        val url = view.url ?: return
        val request = inspectionGuard.begin(generation, url, SystemClock.elapsedRealtime()) ?: return
        runCatching {
            val hasCookies = sessionRepository.hasAuthorizedSession(sessionRepository.getCurrentCookies())
            view.evaluateJavascript(RuTrackerPagePolicy.authInspectionScript(hasCookies, sessionRepository.ruTrackerSite)) { value ->
                if (!inspectionGuard.complete(request) || webView !== view || generation != pageGeneration || loginFinished) return@evaluateJavascript
                if (url != view.url || blockedGeneration == generation) return@evaluateJavascript
                val state = runCatching { JSONObject(JSONTokener(value).nextValue() as String) }.getOrNull()
                if (state == null || state.optString("url") != url) return@evaluateJavascript
                val problem = state.optString("problem")
                val ready = state.optBoolean("ready")
                if (ready) {
                    if (pageLoading) Log.d(TAG, "DOM ready document=$pageGeneration problem=${problem.isNotEmpty()}")
                    pageLoading = false
                    progressBar?.visibility = View.GONE
                }
                if (ready && state.optBoolean("manualVerification") && !openedSessionProbe) {
                    openedSessionProbe = true
                    statusText?.text = problem
                    // Show the protected request in this cookie jar. Never navigate to a URL from JS.
                    view.loadUrl(sessionRepository.ruTrackerSite.origin + RuTrackerPagePolicy.SESSION_PROBE_PATH)
                    return@evaluateJavascript
                }
                val cookies = sessionRepository.getCurrentCookies()
                if (ready &&
                    problem.isEmpty() && state.optBoolean("sessionVerified") && sessionRepository.hasAuthorizedSession(cookies)) {
                    loginFinished = true
                    sessionRepository.flushCookies()
                    callback.onAuthCompleted(cookies, userAgent)
                    close(true)
                } else {
                    val message = problem.ifEmpty {
                        if (state.optBoolean("verifyingSession")) "Проверяю сессию…"
                        else if (ready) "Войдите на сайте. После входа сессия проверится автоматически."
                        else "Загружаю страницу входа…"
                    }
                    statusText?.text = message
                    if (manual) Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                }
            }
        }.onFailure {
            inspectionGuard.complete(request)
            AppErrorLogger.log(TAG, "Cannot inspect login page", it)
        }
    }

    private fun prefillLoginFormManually() {
        val view = webView ?: return
        scope.launch {
            credentials = withContext(Dispatchers.IO) {
                runCatching { sessionRepository.getRuTrackerCredentialsAsync() }
                    .getOrElse { error ->
                        AppErrorLogger.log(TAG, "Cannot reload RuTracker credentials", error)
                        Log.w(TAG, "Cannot reload RuTracker credentials", error)
                        credentials
                    }
            }
            updatePrefillButtonState()
            debugAndPrefillLoginForm(view)
        }
    }

    private fun debugAndPrefillLoginForm(view: WebView) {
        val currentCredentials = credentials
        view.postDelayed({ evaluateLoginPage(view, currentCredentials) }, 250L)
    }

    private fun evaluateLoginPage(view: WebView, credentials: SessionRepository.RuTrackerCredentials) {
        if (webView !== view || loginFinished || pageLoading || !sessionRepository.isRuTrackerUrl(view.url)) return
        if (!credentials.hasAnyValue()) {
            Log.w(TAG, "RuTracker credentials are empty")
            return
        }
        val script = buildLoginPrefillScript(sessionRepository.ruTrackerSite, credentials, view.url.orEmpty())
        runCatching {
            view.evaluateJavascript(script, null)
        }.onFailure { error ->
            AppErrorLogger.log(TAG, "RuTracker login prefill failed", error)
            Log.w(TAG, "RuTracker login prefill failed", error)
        }
    }

    private fun finishAuthManually() { webView?.let { checkLoginState(it, manual = true) } }
    fun destroy() { close(authCompleted = false, notify = false) }
    fun focusControlPanel(): Boolean {
        val button = doneButton ?: return false
        // Hidden descendants cannot receive focus: reveal the panel first.
        controlPanel?.visibility = View.VISIBLE
        returnToPanelHint?.visibility = View.GONE
        return button.requestFocus()
    }
    fun handleBackPressed(): Boolean { if (webView == null) return false; goBackOrClose(); return true }
    private fun goBackOrClose() { val view = webView; if (view != null && view.canGoBack()) view.goBack() else close(false) }
    private fun close(authCompleted: Boolean, notify: Boolean = true, rendererGone: Boolean = false) {
        val view = webView ?: return
        webView = null
        pageGeneration++
        inspectionGuard.invalidate()
        pageLoading = true
        loginProbeJob?.cancel()
        loginProbeJob = null
        statusText = null
        webContainer?.viewTreeObserver?.takeIf { it.isAlive }
            ?.removeOnGlobalFocusChangeListener(panelFocusListener)
        controlPanel = null
        returnToPanelHint = null
        webCursorController.detach(view)
        val parent = view.parent as? ViewGroup
        if (!rendererGone) view.stopLoading()
        parent?.removeView(view)
        view.destroy()
        webContainer?.let { root.removeView(it); webContainer = null; doneButton = null; prefillButton = null; backButton = null }
        if (notify) {
            if (!authCompleted) callback.onAuthCancelled()
            Toast.makeText(activity, if (authCompleted) "Cookies получены" else "WebView закрыт", Toast.LENGTH_SHORT).show()
        }
    }
    fun isShowing(): Boolean = webView != null
    fun getWebView(): WebView? = webView
    fun getDoneButton(): Button? = doneButton
    fun getPrefillButton(): Button? = prefillButton
    fun getBackButton(): Button? = backButton

    private companion object {
        private const val TAG = "AuthWebViewController"
        private const val DISABLED_BUTTON_ALPHA = 0.45f
    }
}
