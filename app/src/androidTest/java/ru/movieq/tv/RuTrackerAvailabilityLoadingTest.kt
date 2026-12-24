package ru.movieq.tv

import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import ru.movieq.tv.ui.settings.RuTrackerAvailabilityWebViewClient

class RuTrackerAvailabilityLoadingTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun realLoginAndForumDocumentsAreAvailableButBlockPagesAndForeignOriginsAreNot() {
        val login = """<title>Вход :: RuTracker.org</title><form action="login.php" method="post"><input name="login_username"><input name="login_password" type="password"></form>"""
        val forum = """<title>RuTracker.org</title><a href="tracker.php">Поиск</a><a href="viewforum.php?f=42">Форум</a>"""
        val mirror = requireNotNull(RuTrackerSite.fromInput("rutracker.org"))
        data class Page(
            val url: String, val html: String, val available: Boolean, val problem: String?,
            val site: RuTrackerSite = RuTrackerSite.DEFAULT
        )
        val tracker = "<a href='tracker.php'>Поиск</a><table id='tor-tbl'></table>"
        val member = "<script>window.BB = { IS_GUEST: !!'', };</script>"
        val guest = "<script>window.BB = { IS_GUEST: !!'1', };</script>"
        val pages = listOf(
            Page(RuTrackerAvailabilityPolicy.probeUrl, member + tracker, true, null),
            Page(RuTrackerSite.DEFAULT.indexUrl, member + forum, true, null),
            Page(RuTrackerAvailabilityPolicy.probeUrl, guest + tracker + "<a href='login.php?logout'>X</a>", true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerAvailabilityPolicy.probeUrl, member + login, true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerAvailabilityPolicy.probeUrl, tracker, true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerAvailabilityPolicy.probeUrl, tracker + "<a href='https://example.invalid/forum/login.php?logout'>X</a>", true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerAvailabilityPolicy.probeUrl, tracker + "<a href='login.php?logout'>Выход</a>", true, null),
            Page(RuTrackerAvailabilityPolicy.probeUrl, "<div id='challenge-stage'></div>", false, RuTrackerAvailabilityPolicy.CLOUDFLARE),
            Page(RuTrackerSite.DEFAULT.loginUrl, login, true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerAvailabilityPolicy.probeUrl, login, true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerSite.DEFAULT.loginUrl, login + "<input name='cap_code'>", true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerSite.DEFAULT.indexUrl, forum, true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED),
            Page(RuTrackerSite.DEFAULT.indexUrl, forum + "<a href='login.php?logout=true'>Выход</a>", true, null),
            Page("https://example.invalid/forum/login.php", login, false, "Перенаправление"),
            Page(RuTrackerSite.DEFAULT.loginUrl, login.replace("action=\"login.php\"", "action=\"https://example.invalid/forum/login.php\""), false, RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE),
            Page(RuTrackerAvailabilityPolicy.probeUrl, "<title>Blocked</title><input name='login_password' type='password'>", false, RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE),
            Page(RuTrackerAvailabilityPolicy.probeUrl, "<title>Access denied</title><p>Site blocked</p>", false, RuTrackerAvailabilityPolicy.UNEXPECTED_PAGE),
            Page(mirror.loginUrl, login.replace("action=\"login.php\"", "action=\"${mirror.loginUrl}\""),
                true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED, mirror),
            Page(mirror.indexUrl, forum.replace("RuTracker.org", mirror.host),
                true, RuTrackerAvailabilityPolicy.LOGIN_REQUIRED, mirror),
            Page(RuTrackerSite.DEFAULT.loginUrl, login, false, "Перенаправление", mirror)
        )
        for (page in pages) {
            val finished = CountDownLatch(1)
            val scope = MainScope()
            var view: WebView? = null
            var active = true
            var available: Boolean? = null
            var problem: String? = null
            try {
                compose.runOnUiThread {
                    val web = WebView(compose.activity)
                    view = web
                    web.settings.javaScriptEnabled = true
                    val probe = object : RuTrackerAvailabilityWebViewClient({ active && it === view }, { message, result ->
                        problem = message; available = result; active = false; finished.countDown()
                    }, page.site) {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                            if (request.isForMainFrame) WebResourceResponse("text/html", "UTF-8", page.html.byteInputStream())
                            else super.shouldInterceptRequest(view, request)
                    }
                    web.webViewClient = probe
                    compose.activity.addContentView(web, ViewGroup.LayoutParams(400, 400))
                    web.loadUrl(page.url)
                    scope.launch { while (active) { probe.inspect(web); delay(100) } }
                }
                assertTrue("Probe did not finish for ${page.url}", finished.await(5, TimeUnit.SECONDS))
                assertEquals("Availability for ${page.url}", page.available, available)
                assertEquals("Problem for ${page.url}", page.problem, problem)
            } finally {
                compose.runOnUiThread {
                    active = false; scope.cancel()
                    view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
                }
            }
        }
    }

    @Test fun automaticChallengeNavigationIsAllowedToReachTheSearchDocument() {
        val finished = CountDownLatch(1)
        val scope = MainScope()
        var view: WebView? = null
        var active = true
        var available: Boolean? = null
        try {
            compose.runOnUiThread {
                val web = WebView(compose.activity)
                view = web
                web.settings.javaScriptEnabled = true
                val probe = object : RuTrackerAvailabilityWebViewClient({ active && it === view }, { _, result ->
                    available = result
                    active = false
                    finished.countDown()
                }) {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (!request.isForMainFrame) return super.shouldInterceptRequest(view, request)
                        val html = if (request.url.getQueryParameter("done") == "1") {
                            "<a href='tracker.php'>Поиск</a><a href='login.php?logout'>Выход</a><table id='tor-tbl'></table>"
                        } else {
                            """<title>Just a moment...</title><script>setTimeout(function(){location.href='${RuTrackerAvailabilityPolicy.probeUrl}&done=1';},500);</script>"""
                        }
                        return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                    }
                }
                web.webViewClient = probe
                compose.activity.addContentView(web, ViewGroup.LayoutParams(400, 400))
                web.loadUrl(RuTrackerAvailabilityPolicy.probeUrl)
                scope.launch { while (active) { probe.inspect(web); delay(100) } }
            }
            assertTrue("Challenge was closed before its automatic redirect", finished.await(5, TimeUnit.SECONDS))
            assertEquals(true, available)
        } finally {
            compose.runOnUiThread {
                active = false
                scope.cancel()
                view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
            }
        }
    }

    @Test fun configuredWebViewSendsTheExistingCookieToItsHost() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/availability-fixture/"
        val request = CompletableFuture<List<String>>()
        val cookieManager = CookieManager.getInstance()
        var view: WebView? = null
        val worker = Thread {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    request.complete(generateSequence(input::readLine).takeWhile { it.isNotEmpty() }.toList())
                    socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                    )
                }
            } catch (error: IOException) {
                request.completeExceptionally(error)
            }
        }.apply { isDaemon = true; start() }
        try {
            compose.runOnUiThread {
                val web = WebView(compose.activity)
                view = web
                SessionRepository(AppPreferences(compose.activity))
                    .configureCookieManagerForWebView(web, acceptThirdPartyCookies = false)
                compose.activity.addContentView(web, ViewGroup.LayoutParams(400, 400))
                cookieManager.setCookie(url, "availability_fixture=passed; Path=/availability-fixture/") { stored ->
                    if (stored) web.loadUrl(url)
                    else request.completeExceptionally(AssertionError("Fixture cookie could not be stored"))
                }
            }
            val headers = request.get(10, TimeUnit.SECONDS)
            assertTrue(headers.any { it.startsWith("Cookie:", ignoreCase = true) && "availability_fixture=passed" in it })
            assertFalse(cookieManager.getCookie(url.replace("127.0.0.1", "localhost")).orEmpty().contains("availability_fixture"))
        } finally {
            compose.runOnUiThread {
                view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
                cookieManager.setCookie(url, "availability_fixture=; Max-Age=0; Path=/availability-fixture/")
            }
            server.close()
            worker.join(1_000)
        }
    }

    @Test fun usableDocumentIsRecognizedWhileAnImageIsStillLoading() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val imageRequested = CountDownLatch(1)
        val releaseImage = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val scope = MainScope()
        var view: WebView? = null
        var active = true
        var available: Boolean? = null
        var problem: String? = "not inspected"
        var progressAtResult = 100
        var snapshot = ""
        val worker = Thread {
            runCatching { server.accept().use { imageRequested.countDown(); releaseImage.await(10, TimeUnit.SECONDS) } }
        }.apply { isDaemon = true; start() }
        try {
            compose.runOnUiThread {
                val web = WebView(compose.activity)
                view = web
                web.settings.javaScriptEnabled = true
                val probe = object : RuTrackerAvailabilityWebViewClient({ active && it === view }, { resultProblem, resultAvailable ->
                    problem = resultProblem
                    available = resultAvailable
                    progressAtResult = web.progress
                    active = false
                    finished.countDown()
                }) {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (!request.isForMainFrame) return super.shouldInterceptRequest(view, request)
                        val html = """<html><head><title>Трекер</title><script src='https://static.rutracker.cc/unreachable.js'></script></head><body><a href='tracker.php'>Поиск</a><a href='login.php?logout'>Выход</a><table id='tor-tbl'></table><img src='https://127.0.0.1:${server.localPort}/pending'></body></html>"""
                        return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                    }
                }
                web.webViewClient = probe
                compose.activity.addContentView(web, ViewGroup.LayoutParams(400, 400))
                web.loadUrl(RuTrackerAvailabilityPolicy.probeUrl)
                scope.launch { while (active) {
                    probe.inspect(web)
                    web.evaluateJavascript(RuTrackerPagePolicy.inspectionScript()) { snapshot = "viewUrl=${web.url} progress=${web.progress} $it" }
                    delay(100)
                } }
            }
            assertTrue("Pending image request did not start", imageRequested.await(5, TimeUnit.SECONDS))
            val observed = finished.await(5, TimeUnit.SECONDS)
            assertTrue("Probe waited for all page resources: $snapshot", observed)
            assertEquals("Probe problem: $problem", true, available)
            assertNull(problem)
            assertTrue("Expected an unfinished page load", progressAtResult < 100)
        } finally {
            compose.runOnUiThread {
                active = false
                scope.cancel()
                view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
            }
            releaseImage.countDown()
            server.close()
            worker.join(1000)
        }
    }
}
