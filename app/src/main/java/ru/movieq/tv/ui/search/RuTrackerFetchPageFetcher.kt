package ru.movieq.tv.ui.search

import android.annotation.SuppressLint
import android.app.Activity
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.os.SystemClock
import android.util.Log
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.data.source.rutracker.RuTrackerParser
import ru.movieq.tv.config.AppConfig
import java.util.UUID

class RuTrackerFetchPageFetcher(
    private val activity: Activity,
    private val parser: RuTrackerParser,
    private val maxConcurrentRequests: Int = DEFAULT_MAX_CONCURRENT_REQUESTS,
    private val pageTimeoutMs: Long = PAGE_TIMEOUT_MS
) {
    interface Callback {
        fun onPageItems(items: List<TorrentItem>, pagesDone: Int, totalPages: Int)
        fun onChallengeDetected(message: String, pendingPageUrls: List<String>, pagesDone: Int, totalPages: Int)
        fun onPageFailure()
        fun onComplete()
    }

    private data class ActivePagination(
        val allPageUrls: List<String>,
        val completedPageUrls: MutableSet<String>,
        val pagesDoneBeforeRun: Int,
        val totalPages: Int
    )

    private val runGuard = RuTrackerFetchRunGuard()
    private var activeWebView: WebView? = null
    private var callback: Callback? = null
    private var activePagination: ActivePagination? = null
    private var challengeReported = false

    /**
     * Вызывается до первой навигации WebView: Android публикует новый
     * JavascriptInterface в JavaScript только после reload/navigation.
     */
    @SuppressLint("AddJavascriptInterface")
    fun attachTo(webView: WebView) {
        runCatching { webView.removeJavascriptInterface(BRIDGE_NAME) }
        webView.addJavascriptInterface(Bridge(), BRIDGE_NAME)
    }

    fun start(
        webView: WebView,
        firstPageUrl: String,
        knownNextUrl: String,
        maxPages: Int,
        knownMaxStart: Int,
        callback: Callback
    ) {
        cancel()
        if (!RuTrackerPagePlanner.isTrustedSearchUrl(firstPageUrl, parser.site) || !isTrustedCurrentPage(webView)) {
            callback.onComplete()
            return
        }

        val starts = RuTrackerPagePlanner.resolvePageStarts(firstPageUrl, knownNextUrl, maxPages, knownMaxStart)
        val remainingStarts = starts.drop(1)
        callback.onPageItems(emptyList(), 1, starts.size)
        if (remainingStarts.isEmpty()) {
            callback.onComplete()
            return
        }

        val urls = remainingStarts.map { RuTrackerPagePlanner.buildPageUrl(firstPageUrl, it) }
        startUrls(webView, urls, pagesDoneBeforeRun = 1, totalPages = starts.size, callback = callback)
    }

    fun resume(
        webView: WebView,
        pendingPageUrls: List<String>,
        pagesDone: Int,
        totalPages: Int,
        callback: Callback
    ) {
        startUrls(webView, pendingPageUrls, pagesDone, totalPages, callback)
    }

    private fun startUrls(
        webView: WebView,
        pageUrls: List<String>,
        pagesDoneBeforeRun: Int,
        totalPages: Int,
        callback: Callback
    ) {
        cancel()
        val trustedUrls = pageUrls.filter { RuTrackerPagePlanner.isTrustedSearchUrl(it, parser.site) }
        if (trustedUrls.isEmpty() || !isTrustedCurrentPage(webView)) {
            callback.onComplete()
            return
        }
        val runId = UUID.randomUUID().toString()
        runGuard.activate(runId)
        activeWebView = webView
        this.callback = callback
        challengeReported = false
        val script = parser.buildPaginatedFetchScript(
            runId = runId,
            pageUrls = trustedUrls,
            totalPages = totalPages,
            maxConcurrentRequests = maxConcurrentRequests.coerceIn(1, 3),
            pageTimeoutMs = pageTimeoutMs
        )
        activePagination = ActivePagination(trustedUrls, LinkedHashSet(), pagesDoneBeforeRun, totalPages)
        // Old TV WebViews may reject the worker script before the bridge can report a failure.
        runCatching {
            webView.evaluateJavascript(script) { started ->
                if (started != "true" && runGuard.accepts(runId)) {
                    cancel()
                    callback.onPageFailure()
                }
            }
        }
            .onFailure {
                AppErrorLogger.log(TAG, "Failed to start paginated fetch", it)
                cancel()
                callback.onPageFailure()
            }
    }

    fun cancel() {
        val view = activeWebView
        val cancelledRunId = runGuard.currentRunId()
        runGuard.invalidate()
        callback = null
        activeWebView = null
        activePagination = null
        challengeReported = false
        if (view != null && cancelledRunId != null) {
            // Generated UUIDs contain no script metacharacters. A delayed cancel cannot stop a newer run.
            runCatching { view.evaluateJavascript("window.__ruTrackerFetchCancel&&window.__ruTrackerFetchCancel('$cancelledRunId');", null) }
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onPageResults(runId: String, pageUrl: String, itemsJson: String, pagesDone: Int, totalPages: Int) {
            if (itemsJson.length > AppConfig.MAX_TOPIC_HTML_SIZE_BYTES) {
                onPageError(runId, pageUrl, "response-too-large", pagesDone, totalPages)
                return
            }
            // JavascriptInterface runs on WebView's bridge thread. Keep JSON parsing
            // here and post only the result; run/origin guards remain on the UI thread.
            val started = SystemClock.elapsedRealtimeNanos()
            val items = parser.parseTorrentItemsFromJson(itemsJson)
            Log.d("SearchPerf", "json_processing_ms=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0}")
            dispatch(runId) {
                val pagination = activePagination ?: return@dispatch
                if (pageUrl !in pagination.allPageUrls || pageUrl in pagination.completedPageUrls) return@dispatch
                markPageCompleted(pageUrl)
                callback?.onPageItems(items, currentPagesDone(), pagination.totalPages)
            }
        }

        @JavascriptInterface
        fun onPageMetrics(runId: String, networkMs: Double, processingMs: Double, byteCount: Int) {
            dispatch(runId) {
                if (networkMs.isFinite() && processingMs.isFinite() && networkMs >= 0 && processingMs >= 0 && byteCount >= 0) {
                    Log.d("SearchPerf", "fetch_network_ms=$networkMs js_processing_ms=$processingMs response_bytes=$byteCount")
                }
            }
        }

        @JavascriptInterface
        fun onPageError(runId: String, pageUrl: String, message: String, pagesDone: Int, totalPages: Int) {
            dispatch(runId) {
                if (pageUrl !in activePagination?.allPageUrls.orEmpty()) return@dispatch
                AppErrorLogger.log(TAG, "Background page failed: $message")
                val listener = callback
                cancel()
                listener?.onPageFailure()
            }
        }

        @JavascriptInterface
        fun onChallenge(runId: String, pageUrl: String, message: String) {
            dispatch(runId) {
                pauseForPage(pageUrl, message)
            }
        }

        @JavascriptInterface
        fun onComplete(runId: String) {
            activity.runOnUiThread { finishRun(runId) }
        }
    }

    private fun pauseForPage(pageUrl: String, message: String) {
        if (challengeReported || pageUrl !in activePagination?.allPageUrls.orEmpty()) return
        challengeReported = true
        val activeCallback = callback
        val pagination = activePagination
        val pendingUrls = pagination?.let {
            RuTrackerPagePlanner.remainingPageUrls(it.allPageUrls, it.completedPageUrls).sortedBy { url -> url != pageUrl }
        } ?: listOf(pageUrl)
        val pagesDone = currentPagesDone()
        val totalPages = pagination?.totalPages ?: pagesDone + pendingUrls.size
        cancel()
        activeCallback?.onChallengeDetected(message, pendingUrls, pagesDone, totalPages)
    }

    private fun dispatch(runId: String, action: () -> Unit) {
        activity.runOnUiThread {
            if (!runGuard.accepts(runId) || !isTrustedCurrentPage(activeWebView)) return@runOnUiThread
            action()
        }
    }

    private fun finishRun(runId: String) {
        if (!runGuard.accepts(runId)) return
        val completedCallback = callback
        runGuard.invalidate()
        callback = null
        activeWebView = null
        activePagination = null
        completedCallback?.onComplete()
    }

    private fun markPageCompleted(pageUrl: String) {
        activePagination?.completedPageUrls?.add(pageUrl)
    }

    private fun currentPagesDone(): Int {
        val pagination = activePagination ?: return 1
        return pagination.pagesDoneBeforeRun + pagination.completedPageUrls.size
    }

    private fun isTrustedCurrentPage(webView: WebView?): Boolean =
        RuTrackerPagePlanner.isTrustedSearchUrl(webView?.url, parser.site)

    companion object {
        private const val TAG = "RuTrackerFetchPageFetcher"
        private const val BRIDGE_NAME = "RuTrackerSearchBridge"
        const val DEFAULT_MAX_CONCURRENT_REQUESTS = 1
        private const val PAGE_TIMEOUT_MS = 30_000L
    }
}
