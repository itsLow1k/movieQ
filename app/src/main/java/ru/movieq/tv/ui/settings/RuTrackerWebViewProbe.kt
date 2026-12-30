package ru.movieq.tv.ui.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerRequestPolicy

internal class RuTrackerWebViewProbe(
    private val activity: Activity,
    private val root: FrameLayout,
    private val sessionRepository: SessionRepository
) {
    data class Result(val problem: String?, val available: Boolean?, val error: Throwable? = null)

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun check(
        site: RuTrackerSite,
        timeoutMillis: Long,
        userAgent: String? = null,
        restrictRedirects: Boolean = false
    ): Result = coroutineScope {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        try {
            withTimeoutOrNull(timeoutMillis) { ExternalNetwork.awaitWebViewProxy() }
                ?: return@coroutineScope Result("Таймаут подключения прокси", null, java.net.SocketTimeoutException())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return@coroutineScope Result(error.message ?: "Не удалось применить прокси", null, error)
        }
        val view = try {
            WebView(activity)
        } catch (error: RuntimeException) {
            AppErrorLogger.log("RuTrackerWebViewProbe", "Failed to create probe WebView", error)
            return@coroutineScope Result("Ошибка WebView", null, error)
        }
        val outcome = CompletableDeferred<Result>()
        var rendererGone = false
        val client = object : RuTrackerAvailabilityWebViewClient(
            isCurrent = { it === view && !outcome.isCompleted },
            finish = { problem, available -> outcome.complete(Result(problem, available)) },
            site = site
        ) {
            @Suppress("OVERRIDE_DEPRECATION") // API 23
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                restrictRedirects && outsideDomain(view, url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                restrictRedirects && request.isForMainFrame && outsideDomain(view, request.url.toString())

            private fun outsideDomain(view: WebView, target: String): Boolean {
                val url = target.toHttpUrlOrNull()
                if (url != null && url.host == site.host && RuTrackerRequestPolicy.isTrusted(url, site)) return false
                view.post { outcome.complete(Result("Перенаправление за пределы домена", false)) }
                return true
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                rendererGone = true
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                outcome.complete(Result("Ошибка WebView", null))
                return true
            }
        }
        try {
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                userAgent?.takeIf { it.isNotBlank() && !it.startsWith("Dalvik/") }?.let { userAgentString = it }
                loadWithOverviewMode = true
                useWideViewPort = true
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                loadsImagesAutomatically = true
                blockNetworkImage = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { safeBrowsingEnabled = true }.onFailure { error ->
                        AppErrorLogger.log("RuTrackerWebViewProbe", "Failed to enable safe browsing", error)
                    }
                }
            }
            sessionRepository.configureCookieManagerForWebView(view, acceptThirdPartyCookies = !restrictRedirects)
            view.webViewClient = client
            root.addView(view, 0, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            view.loadUrl(RuTrackerAvailabilityPolicy.probeUrl(site))
            val monitor = launch {
                while (!outcome.isCompleted) {
                    client.inspect(view)
                    delay(500L)
                }
            }
            try {
                val result = withTimeoutOrNull(deadline - SystemClock.elapsedRealtime()) { outcome.await() }
                    ?: Result(client.pendingProblem ?: "Таймаут проверки", if (client.pendingProblem != null) false else null)
                result.copy(error = client.networkError ?: if (result.available == null && !outcome.isCompleted)
                    java.net.SocketTimeoutException() else null)
            } finally {
                monitor.cancel()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: RuntimeException) {
            AppErrorLogger.log("RuTrackerWebViewProbe", "Failed to run probe WebView", error)
            Result("Ошибка WebView", null, error)
        } finally {
            outcome.cancel()
            if (!rendererGone) {
                view.stopLoading()
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
        }
    }
}
