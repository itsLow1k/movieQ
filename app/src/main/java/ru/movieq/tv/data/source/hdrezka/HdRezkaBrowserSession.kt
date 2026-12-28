package ru.movieq.tv.data.source.hdrezka

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.RenderProcessGoneDetail
import android.view.View
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Cookie
import okhttp3.HttpUrl
import org.json.JSONTokener
import org.json.JSONObject
import org.jsoup.Jsoup
import ru.movieq.tv.data.network.ExternalNetwork
import kotlin.coroutines.resume

internal data class HdRezkaRenderedPage(val url: HttpUrl, val problem: String?)

/** Shares the browser's domain-scoped cookies with catalogue and player requests. */
internal object HdRezkaBrowserSession {
    @Volatile private var context: Context? = null

    // Do not start Chromium in Application.onCreate, including before the terms screen.
    // Publication avoids holding a lock while a WebView provider waits for the main thread.
    private val cookies: CookieManager? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        try {
            context?.let { CookieManager.getInstance().apply { setAcceptCookie(true) } }
        } catch (_: RuntimeException) {
            null
        }
    }
    private val probePermit = Semaphore(1)
    private var visibleBrowsers = 0
    private var pendingProbe: CompletableDeferred<HdRezkaRenderedPage?>? = null
    val userAgent: String? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        try {
            context?.let(WebSettings::getDefaultUserAgent)
        } catch (_: RuntimeException) {
            null
        }
    }

    fun initialize(context: Context) {
        this.context = context.applicationContext
    }

    fun load(url: HttpUrl): List<Cookie>? = cookies?.getCookie(url.toString())?.split(';')?.mapNotNull {
        Cookie.parse(url, it.trim())
    } ?: emptyList<Cookie>().takeIf { cookies != null }

    fun save(url: HttpUrl, values: List<Cookie>): Boolean {
        val manager = cookies ?: return false
        values.forEach { manager.setCookie(url.toString(), it.toString()) }
        return true
    }

    fun flush() { cookies?.flush() }

    val hasCookieStore: Boolean get() = cookies != null

    suspend fun persistLoginCookies(url: HttpUrl, setCookieHeaders: List<String>) {
        val manager = cookies ?: return
        withContext(Dispatchers.Main) {
            for (header in setCookieHeaders) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    manager.setCookie(url.toString(), header) { continuation.resume(Unit) }
                }
            }
        }
        withContext(Dispatchers.IO) { manager.flush() }
    }

    fun hasAccountCookies(url: HttpUrl): Boolean {
        val names = load(url).orEmpty().filter { it.value.isNotBlank() && it.value != "0" }.map { it.name }
        return "dle_user_id" in names && "dle_password" in names
    }

    fun beginVisibleBrowser() {
        visibleBrowsers++
        pendingProbe?.complete(null)
    }

    fun endVisibleBrowser() {
        visibleBrowsers = (visibleBrowsers - 1).coerceAtLeast(0)
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun inspectPage(page: HttpUrl): HdRezkaRenderedPage? {
        val app = context ?: return null
        return withContext(Dispatchers.Main) {
            probePermit.withPermit {
                if (visibleBrowsers > 0) return@withPermit null
                withTimeoutOrNull(3_500) {
                    ExternalNetwork.awaitWebViewProxy()
                    val result = CompletableDeferred<HdRezkaRenderedPage?>()
                    pendingProbe = result
                    val view = WebView(app)
                    var rendererGone = false
                    try {
                        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
                        view.layout(0, 0, 1920, 1080)
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            blockNetworkImage = true
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        view.webViewClient = object : WebViewClient() {
                            @Suppress("OVERRIDE_DEPRECATION") // API 23
                            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                                HdRezkaSite.pageOrigin(url) == null

                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                return request.isForMainFrame && HdRezkaSite.pageOrigin(request.url.toString()) == null
                            }
    
                            override fun onPageFinished(view: WebView, url: String) {
                                val address = page.resolve(url) ?: return
                                if (HdRezkaSite.pageOrigin(url) == null) return
                                launch {
                                    repeat(7) { attempt ->
                                        delay(350)
                                        if (result.isCompleted || view.url != url) return@launch
                                        val script = """
                                            JSON.stringify({
                                                html: document.documentElement.outerHTML.substring(0, 2000000),
                                                password: Array.from(document.querySelectorAll('input[type=password]')).some(e => e.getClientRects().length > 0),
                                                catalogue: Array.from(document.querySelectorAll('.b-content__inline_item, .b-post__title')).some(e => e.getClientRects().length > 0)
                                            })
                                        """.trimIndent()
                                        val encoded = suspendCancellableCoroutine<String?> { continuation ->
                                            view.evaluateJavascript(script) { continuation.resume(it) }
                                        } ?: return@repeat
                                        if (result.isCompleted || view.url != url) return@launch
                                        val (problem, catalogue) = withContext(Dispatchers.Default) parse@{
                                            val snapshot = runCatching { JSONObject(JSONTokener(encoded).nextValue() as String) }
                                                .getOrNull() ?: return@parse null
                                            val catalogue = snapshot.optBoolean("catalogue")
                                            HdRezkaParser.renderedAccessProblem(
                                                Jsoup.parse(snapshot.optString("html"), url),
                                                snapshot.optBoolean("password"), catalogue
                                            ) to catalogue
                                        } ?: return@repeat
                                        if (result.isCompleted || view.url != url) return@launch
                                        if (problem == HdRezkaSite.LOGIN_REQUIRED ||
                                            problem == null && catalogue || attempt == 6
                                        ) {
                                            result.complete(HdRezkaRenderedPage(address, problem))
                                            return@launch
                                        }
                                    }
                                }
                            }
    
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) result.complete(null)
                            }
    
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                rendererGone = true
                                view.destroy()
                                result.complete(null)
                                return true
                            }
                        }
                        view.loadUrl(page.toString())
                        result.await()
                    } finally {
                        if (pendingProbe === result) pendingProbe = null
                        if (!rendererGone) {
                            view.stopLoading()
                            view.removeAllViews()
                            view.destroy()
                        }
                    }
                }
            }
        }
    }
}
