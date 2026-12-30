package ru.movieq.tv.ui.search

import ru.movieq.tv.ui.common.isTouchDevice
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import ru.movieq.tv.ui.ChallengeChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import ru.movieq.tv.FailureAt
import ru.movieq.tv.FailureKind
import ru.movieq.tv.Metrics
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerSessionManager
import ru.movieq.tv.data.source.rutracker.RuTrackerUrlBuilder
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvStyleHelper
import ru.movieq.tv.ui.web.WebCursorController

class SearchChallengeWebViewController(
    private val activity: Activity,
    private val root: FrameLayout,
    private val webCursorController: WebCursorController,
    private val sessionManager: RuTrackerSessionManager,
    private val urlBuilder: RuTrackerUrlBuilder,
    private val onWebViewCreated: (WebView) -> Unit,
    private val callback: Callback
) {
    interface Callback {
        fun onVisibilityChanged(showing: Boolean) = Unit
        fun onChallengeRequired()
        fun onPageLoaded(view: WebView?, query: String?)
        fun onParseVisibleRequested(view: WebView?, query: String?)
        fun onClosed(cancelled: Boolean)
        fun onError(query: String?, error: String?)
        fun onNetworkError(query: String?, error: String)
    }

    private var webView: WebView? = null
    private var container: FrameLayout? = null
    private var doneButton: Button? = null
    private var closeButton: Button? = null
    private var currentQuery: String? = null
    private var searchSortMode: Int = ru.movieq.tv.domain.search.TorrentSortMode.SEEDS
    var documentGeneration = 0L
        private set
    private var resultsProbe: Runnable? = null
    private val loadingPolicy = SearchWebLoadingPolicy()
    private var navigationStartedAt = 0L
    private var mainFrameUrl: String? = null

    private fun offerChallenge(view: WebView) {
        requireFullPage()
        val document = documentGeneration
        view.post {
            if (webView === view && document == documentGeneration && !isShowing()) callback.onChallengeRequired()
        }
    }

    private fun requireFullPage() {
        loadingPolicy.requireFullPage()
        // Android fetches previously blocked images automatically, without resetting a POST/captcha.
        webView?.settings?.blockNetworkImage = false
    }

    private fun notifyPageChanged(view: WebView) {
        if (webView !== view) return
        callback.onPageLoaded(view, currentQuery)
        if (isShowing() && resultsProbe != null && RuTrackerPagePlanner.isTrustedSearchUrl(view.url, urlBuilder.site)) {
            callback.onParseVisibleRequested(view, currentQuery)
        }
    }

    private fun pageClient(): WebViewClient = object : WebViewClient() {
        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            if (view === webView) {
                destroyWebView(rendererGone = true)
                Metrics.failure(FailureAt.WEB, point = "render")
                callback.onError(currentQuery, "WebView закрылся. Повторите поиск.")
            }
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
            if (!request.isForMainFrame && loadingPolicy.skipStaticResource(request.url.toString())) {
                return android.webkit.WebResourceResponse("text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (view !== webView) return
            documentGeneration++
            navigationStartedAt = SystemClock.elapsedRealtime()
            mainFrameUrl = url
            if (RuTrackerPagePolicy.isChallengeResponse(url, urlBuilder.site)) offerChallenge(view)
            else if (url?.contains("/login.php", ignoreCase = true) == true) requireFullPage()
            Log.d("SearchWebView", "onPageStarted document=$documentGeneration")
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== webView) return
            Log.d("SearchWebView", "onPageFinished document=$documentGeneration urlMatches=${url == view.url}")
            Log.d("SearchPerf", "webview_load_ms=${SystemClock.elapsedRealtime() - navigationStartedAt}")
            notifyPageChanged(view)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (view !== webView) return
            Log.d("SearchWebView", "onPageCommitVisible document=$documentGeneration")
            Log.d("SearchPerf", "webview_to_commit_ms=${SystemClock.elapsedRealtime() - navigationStartedAt}")
            notifyPageChanged(view)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: android.webkit.WebResourceResponse) {
            if (view !== webView || !request.isForMainFrame) return
            val url = request.url.toString()
            if (url != mainFrameUrl) return
            if (RuTrackerPagePolicy.isChallengeResponse(url, urlBuilder.site, errorResponse.responseHeaders)) {
                offerChallenge(view)
            } else if (errorResponse.statusCode == 403 || errorResponse.statusCode == 503) {
                requireFullPage()
            } else if (errorResponse.statusCode in 500..599 || errorResponse.statusCode in listOf(408, 429)) {
                Metrics.failure(FailureAt.WEB, http = errorResponse.statusCode, point = "load")
                reportMainFrameError(view, "RuTracker: HTTP ${errorResponse.statusCode}", network = true)
            }
            if (errorResponse.statusCode == 414 || errorResponse.statusCode == 431) {
                Metrics.failure(FailureAt.WEB, http = errorResponse.statusCode, point = "load")
                reportMainFrameError(view, "Сервер отклонил слишком большой запрос (HTTP ${errorResponse.statusCode}).")
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view !== webView || !request.isForMainFrame) return
            val reason = when (error.errorCode) {
                ERROR_HOST_LOOKUP -> FailureKind.DNS
                ERROR_CONNECT -> FailureKind.CONNECT
                ERROR_TIMEOUT -> FailureKind.TIMEOUT
                ERROR_FAILED_SSL_HANDSHAKE -> FailureKind.TLS
                else -> FailureKind.IO
            }
            Metrics.failure(FailureAt.WEB, reason = reason, point = "load")
            reportMainFrameError(view, "Не удалось загрузить страницу поиска: ${error.description} (${error.errorCode}).",
                network = error.errorCode in listOf(ERROR_CONNECT, ERROR_HOST_LOOKUP, ERROR_TIMEOUT, ERROR_IO))
        }
    }

    private fun reportMainFrameError(view: WebView, message: String, network: Boolean = false) {
        val document = documentGeneration
        stopResultProbes()
        // Leave the WebView callback before its owner stops and destroys the failed view.
        view.post {
            if (webView === view && documentGeneration == document) {
                if (network && !isShowing()) callback.onNetworkError(currentQuery, message)
                else callback.onError(currentQuery, message)
            }
        }
    }

    fun isShowing(): Boolean = container != null
    fun getWebView(): WebView? = webView
    fun getDoneButton(): Button? = doneButton
    fun getCloseButton(): Button? = closeButton

    private fun createSearchView(query: String?, userAgent: String?): WebView? = try {
        WebView(activity).also { view ->
            webView = view
            onWebViewCreated(view)
            configureWebView(userAgent)
            view.webViewClient = pageClient()
        }
    } catch (failure: RuntimeException) {
        Metrics.failure(FailureAt.WEB, failure, point = "create")
        AppErrorLogger.log("SearchChallengeWebViewController", "Cannot initialize WebView", failure)
        destroyWebView()
        callback.onError(query, "Не удалось открыть WebView. Проверьте системный WebView.")
        null
    }

    fun startHiddenSearch(query: String?, userAgent: String?, sortMode: Int = ru.movieq.tv.domain.search.TorrentSortMode.SEEDS) {
        destroyWebView()
        loadingPolicy.beginHiddenSearch()
        searchSortMode = sortMode
        currentQuery = query
        val view = createSearchView(query, userAgent) ?: return
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        root.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        try {
            view.loadUrl(urlBuilder.buildSearchUrl(query.orEmpty(), searchSortMode))
        } catch (e: Exception) {
            Metrics.failure(FailureAt.WEB, e, point = "load")
            AppErrorLogger.log("SearchChallengeWebViewController", "Failed to start hidden search", e)
            destroyWebView()
            callback.onError(query, e.message)
        }
    }

    fun showChallenge(
        query: String?, userAgent: String?, message: String?, reloadSearch: Boolean = false,
        pageUrl: String? = null, sortMode: Int = searchSortMode
    ) {
        searchSortMode = sortMode
        requireFullPage()
        currentQuery = query
        val hadWebView = webView != null
        if (webView == null) {
            val view = createSearchView(query, userAgent) ?: return
            try {
                view.loadUrl(urlBuilder.buildSearchUrl(query.orEmpty(), searchSortMode))
            } catch (e: Exception) {
                Metrics.failure(FailureAt.WEB, e, point = "webview")
                AppErrorLogger.log("SearchChallengeWebViewController", "Failed to open challenge page", e)
                destroyWebView()
                callback.onError(query, message.orEmpty() + "\n" + e.message)
                return
            }
        }
        if (container != null) return
        stopResultProbes()
        // Fetch может обнаружить challenge без навигации основного WebView.
        // Загружаем страницу с обычным клиентом, а разбор продолжаем только
        // после явного нажатия пользователем кнопки «Готово».
        webView?.webViewClient = pageClient()
        // Preserve an existing login POST/captcha document. Fetch challenges, in contrast,
        // need a navigation because their HTML is not the current WebView document.
        if (hadWebView && reloadSearch) {
            val targetUrl = pageUrl?.takeIf { RuTrackerPagePlanner.isTrustedSearchUrl(it, urlBuilder.site) }
                ?: urlBuilder.buildSearchUrl(query.orEmpty(), searchSortMode)
            runCatching { webView?.loadUrl(targetUrl) }
                .onFailure { AppErrorLogger.log("SearchChallengeWebViewController", "Failed to reload challenge page", it) }
        }
        val c = FrameLayout(activity).also { container = it }
        c.setBackgroundColor(AppColors.black(activity))
        (webView?.parent as? ViewGroup)?.removeView(webView)
        webView?.visibility = View.VISIBLE
        webView?.alpha = 1f
        webView?.isFocusable = true
        webView?.isFocusableInTouchMode = true
        val panel = buildPanel(message.orEmpty())
        c.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        c.addView(panel, buildTvControlPanelParams())
        webView?.let { webCursorController.attach(c, it, panel) }
        root.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        callback.onVisibilityChanged(true)
        c.post { if (container === c) webCursorController.focusControlPanel() }
        Toast.makeText(activity, "При необходимости пройдите проверку и нажмите \"Готово — показать результаты\"", Toast.LENGTH_LONG).show()
    }

    fun close(cancelled: Boolean) {
        destroyWebView()
        container?.let { root.removeView(it); container = null; doneButton = null; closeButton = null }
        callback.onClosed(cancelled)
    }

    fun loadSearchResults(query: String?) {
        val view = webView ?: return
        stopResultProbes()
        currentQuery = query
        view.webViewClient = pageClient()
        // A login redirect may finish without another useful load callback. Poll only
        // after the user's explicit request to return to the search results.
        val probe = object : Runnable {
            override fun run() {
                if (webView !== view || !isShowing() || resultsProbe !== this) return
                if (RuTrackerPagePlanner.isTrustedSearchUrl(view.url, urlBuilder.site)) {
                    callback.onParseVisibleRequested(view, query)
                }
                if (resultsProbe === this) view.postDelayed(this, 1_000L)
            }
        }
        resultsProbe = probe
        view.loadUrl(urlBuilder.buildSearchUrl(query.orEmpty(), searchSortMode))
        view.postDelayed(probe, 1_000L)
    }

    fun stopResultProbes() {
        resultsProbe?.let { webView?.removeCallbacks(it) }
        resultsProbe = null
    }

    fun hideChallengeAndKeepWebView() {
        stopResultProbes()
        val view = webView ?: return
        webCursorController.detach(view)
        (view.parent as? ViewGroup)?.removeView(view)
        container?.let(root::removeView)
        container = null
        callback.onVisibilityChanged(false)
        doneButton = null
        closeButton = null
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        root.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    fun destroyWebView(rendererGone: Boolean = false) {
        callback.onVisibilityChanged(false)
        stopResultProbes()
        val view = webView ?: return
        // Обнуляем ссылку СРАЗУ, до самого уничтожения — колбэки WebView (onPageFinished,
        // evaluateJavascript) диспетчеризуются через Handler.post на главный поток и могут
        // быть уже поставлены в очередь ДО вызова destroyWebView(). Если такой колбэк
        // сработает уже после этого метода, он получит null из webView и не станет повторно
        // обращаться к уничтоженному объекту (см. проверки callback.onPageLoaded(view, ...) —
        // сам view передаётся напрямую в колбэк, поэтому дополнительно оборачиваем сами
        // операции над WebView в runCatching: destroy() второй раз или после detach иногда
        // бросает исключение на некоторых прошивках Android TV, что раньше приводило к крашу).
        webView = null
        documentGeneration++
        container?.let(root::removeView)
        container = null
        doneButton = null
        closeButton = null
        runCatching {
            val parent = view.parent as? ViewGroup
            webCursorController.detach(view)
            if (!rendererGone) {
                view.stopLoading()
                view.webViewClient = WebViewClient()
            }
            parent?.removeView(view)
            view.destroy()
        }.onFailure { AppErrorLogger.log("SearchChallengeWebViewController", "Failed to destroy search webview", it) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(userAgent: String?) {
        val view = webView ?: return
        val settings: WebSettings = view.settings
        view.webChromeClient = object : ChallengeChromeClient() {
            override fun onChallengeBlocked() {
                if (webView === view) reportMainFrameError(view, BLOCKED)
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (newProgress == 100) notifyPageChanged(view)
            }
        }
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.loadsImagesAutomatically = true
        settings.blockNetworkImage = loadingPolicy.blockNetworkImages
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { view.settings.safeBrowsingEnabled = true }
        }
        userAgent?.takeIf { it.isNotBlank() && !it.startsWith("Dalvik/") }?.let { settings.userAgentString = it }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        // Keep WebView's cookie store intact, including Cloudflare clearance and its attributes.
    }

    private fun buildPanel(message: String): LinearLayout {
        val panel = LinearLayout(activity)
        panel.orientation = LinearLayout.VERTICAL
        panel.gravity = Gravity.CENTER
        if (activity.isTouchDevice()) panel.setPadding(0, UiUtils.dp(activity, 6), 0, UiUtils.dp(activity, 6))
        else panel.setPadding(UiUtils.dp(activity, 20), UiUtils.dp(activity, 14), UiUtils.dp(activity, 20), UiUtils.dp(activity, 14))
        panel.background = TvStyleHelper.panelBackground(activity)
        val info = TextView(activity).apply {
            text = message
            setTextColor(AppColors.TEXT_SECONDARY)
            textSize = 14f
            gravity = Gravity.CENTER
            includeFontPadding = false
            setLineSpacing(UiUtils.dp(activity, 3).toFloat(), 1f)
            setSingleLine(false)
        }
        val infoParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(UiUtils.dp(activity, 8), 0, UiUtils.dp(activity, 8), UiUtils.dp(activity, 10))
        }
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        doneButton = panelButton(if (activity.isTouchDevice()) "Результаты" else "Готово — показать результаты") {
            callback.onParseVisibleRequested(webView, currentQuery)
        }
        closeButton = panelButton(if (activity.isTouchDevice()) "Закрыть" else "Закрыть поиск") {
            close(true)
        }
        val buttonParams = LinearLayout.LayoutParams(0, UiUtils.dp(activity, 52), 1f).apply {
            setMargins(UiUtils.dp(activity, 8), 0, UiUtils.dp(activity, 8), 0)
        }
        buttons.addView(doneButton, buttonParams)
        buttons.addView(closeButton, buttonParams)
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
        val hintParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(UiUtils.dp(activity, 8), UiUtils.dp(activity, 10), UiUtils.dp(activity, 8), 0)
        }
        panel.addView(info, infoParams)
        panel.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (!activity.isTouchDevice()) panel.addView(hint, hintParams)
        return panel
    }

    private fun panelButton(textValue: String, action: () -> Unit): Button = Button(activity).apply {
        text = textValue
        textSize = if (activity.isTouchDevice()) 14f else 16f
        isAllCaps = false
        isFocusable = true
        isFocusableInTouchMode = !activity.isTouchDevice()
        TvStyleHelper.styleFocusableButton(this)
        setOnClickListener { action() }
        setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_UP && isConfirmKey(keyCode)) {
                action()
                true
            } else {
                false
            }
        }
    }

    private fun buildTvControlPanelParams(): FrameLayout.LayoutParams = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM
    ).apply {
        setMargins(UiUtils.dp(activity, 24), UiUtils.dp(activity, 12), UiUtils.dp(activity, 24), UiUtils.dp(activity, 24))
    }

    private fun isConfirmKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
}
