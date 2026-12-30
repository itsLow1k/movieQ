package ru.movieq.tv.ui.settings

import android.graphics.Bitmap
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.json.JSONTokener
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerResourcePolicy
import ru.movieq.tv.ui.common.WebDocumentProbeGuard

/** Inspect the document independently of slow images and other pending resources. */
internal open class RuTrackerAvailabilityWebViewClient(
    private val isCurrent: (WebView) -> Boolean,
    private val finish: (problem: String?, available: Boolean?) -> Unit,
    private val site: RuTrackerSite = RuTrackerSite.DEFAULT
) : WebViewClient() {
    private val guard = WebDocumentProbeGuard()
    private val inspectionScript = RuTrackerPagePolicy.inspectionScript(site)
    private var navigation = 0L
    private var mainFrameUrl = RuTrackerAvailabilityPolicy.probeUrl(site)
    var networkError: Throwable? = null
        private set
    private var httpError: Int? = null
        private set
    var pendingProblem: String? = null
        private set

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (!request.isForMainFrame && RuTrackerResourcePolicy.isOptionalStaticAsset(request.url.toString())) {
            return WebResourceResponse("text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
        }
        return null
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        navigation++
        guard.invalidate()
        mainFrameUrl = url
        httpError = null
        networkError = null
        pendingProblem = null
        if (RuTrackerPagePolicy.isChallengeResponse(url, site)) waitForChallenge(view)
    }

    override fun onPageCommitVisible(view: WebView, url: String) = inspect(view)
    override fun onPageFinished(view: WebView, url: String) = inspect(view)

    fun inspect(view: WebView) {
        if (!isCurrent(view)) return
        val url = view.url ?: return
        val request = guard.begin(navigation, url, SystemClock.elapsedRealtime()) ?: return
        view.evaluateJavascript(inspectionScript) { raw ->
            if (!guard.complete(request) || !isCurrent(view) || navigation != request.generation || url != view.url) {
                return@evaluateJavascript
            }
            val page = runCatching { (JSONTokener(raw).nextValue() as? String)?.let(::JSONObject) }.getOrNull()
                ?: return@evaluateJavascript
            // The previous document (including about:blank) can survive until commit.
            if (!page.optBoolean("ready") || page.optString("url") != url) return@evaluateJavascript
            val loginRequired = page.optBoolean("normalLoginPage")
            val sessionProblem = page.optString("problem")
            val problem = RuTrackerAvailabilityPolicy.pageProblem(url, sessionProblem,
                page.optBoolean("normalTrackerPage") || page.optBoolean("normalForumPage"), httpError, loginRequired, site)
            if (problem == RuTrackerAvailabilityPolicy.CLOUDFLARE) waitForChallenge(view)
            if (pendingProblem != null) return@evaluateJavascript
            // An interactive document may still be assembling its search markup.
            if (problem == RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE && view.progress < 100) return@evaluateJavascript
            finishAfterCallback(view, problem, problem == null || problem == RuTrackerAvailabilityPolicy.LOGIN_REQUIRED)
        }
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        if (isCurrent(view) && error.url == mainFrameUrl) {
            networkError = javax.net.ssl.SSLException("TLS")
            finishAfterCallback(view, "Ошибка TLS", null)
        }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (!request.isForMainFrame || !isCurrent(view) || request.url.toString() != mainFrameUrl) return
        AppErrorLogger.log("SettingsController", "RuTracker availability WebView main frame error: ${error.errorCode} ${error.description}")
        networkError = when (error.errorCode) {
            ERROR_HOST_LOOKUP -> java.net.UnknownHostException()
            ERROR_CONNECT -> java.net.ConnectException()
            ERROR_TIMEOUT -> java.net.SocketTimeoutException()
            ERROR_FAILED_SSL_HANDSHAKE -> javax.net.ssl.SSLException("TLS")
            else -> java.io.IOException()
        }
        val problem = when (error.errorCode) {
            ERROR_HOST_LOOKUP -> "Ошибка DNS"
            ERROR_CONNECT -> "Нет соединения"
            ERROR_TIMEOUT -> "Таймаут соединения"
            ERROR_FAILED_SSL_HANDSHAKE -> "Ошибка TLS"
            ERROR_REDIRECT_LOOP -> "Цикл перенаправлений"
            ERROR_UNSAFE_RESOURCE -> "Страница заблокирована"
            else -> "Ошибка соединения"
        }
        finishAfterCallback(view, problem, null)
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (!request.isForMainFrame || !isCurrent(view) || request.url.toString() != mainFrameUrl) return
        httpError = response.statusCode
        networkError = ru.movieq.tv.data.network.ApiHttpException(response.statusCode, "HTTP")
        if (RuTrackerPagePolicy.isChallengeResponse(mainFrameUrl, site, response.responseHeaders)) {
            waitForChallenge(view)
        }
    }

    private fun waitForChallenge(view: WebView) {
        if (pendingProblem != null) return
        pendingProblem = RuTrackerAvailabilityPolicy.CLOUDFLARE
        // Allow automatic navigation, but promptly offer manual verification on a persistent challenge.
        val generation = navigation
        view.postDelayed({
            if (isCurrent(view) && generation == navigation) finish(RuTrackerAvailabilityPolicy.CLOUDFLARE, false)
        }, 2_000L)
    }

    private fun finishAfterCallback(view: WebView, problem: String?, available: Boolean?) {
        val generation = navigation
        view.post {
            if (isCurrent(view) && generation == navigation) finish(problem, available)
        }
    }
}
