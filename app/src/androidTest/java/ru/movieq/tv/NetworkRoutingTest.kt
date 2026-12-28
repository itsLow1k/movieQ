package ru.movieq.tv

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.ext.junit.rules.ActivityScenarioRule
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import okhttp3.Request
import ru.movieq.tv.data.network.ProxyCredentials
import ru.movieq.tv.data.settings.SearchSourcePreferences
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.source.jacred.JacRedClient
import ru.movieq.tv.debug.OfflineSearchDebugActivity

class NetworkRoutingTest {
    @get:Rule val activityRule = ActivityScenarioRule(OfflineSearchDebugActivity::class.java)

    @Test fun unreadableProxyCredentialsBlockBothClientsUntilExplicitRecovery() {
        val base = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val id = java.util.UUID.randomUUID().toString()
        val context = object : android.content.ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences("$name-$id", mode)
        }
        val preferences = context.getSharedPreferences("external_network", 0)
        check(preferences.edit().putString("proxy_address", "127.0.0.1:1").putBoolean("proxy_enabled", true)
            .putString("proxy_credentials", "broken").commit())
        val factory = ExternalNetwork.calls { }
        try {
            ExternalNetwork.initialize(context)
            val blocked = ExternalNetwork.settings.value
            assertTrue(blocked.blocked)
            val request = Request.Builder().url("https://127.0.0.1:1/").build()
            val api = runCatching { factory.newCall(request).execute().close() }.exceptionOrNull()
            val web = runCatching { runBlocking { ExternalNetwork.awaitWebViewProxy() } }.exceptionOrNull()
            assertEquals(ru.movieq.tv.data.network.NetworkSettings.CREDENTIALS_ERROR, api?.message)
            assertEquals(api?.message, web?.message)
            runBlocking { ExternalNetwork.save(context, blocked.copy(proxyEnabled = false)).await() }
            assertEquals("broken", preferences.getString("proxy_credentials", null))
            val disabled = ExternalNetwork.settings.value
            runBlocking {
                ExternalNetwork.awaitWebViewProxy()
                ExternalNetwork.save(context, disabled.copy(credentialsUnavailable = false)).await()
            }
            assertFalse(preferences.contains("proxy_credentials"))
        } finally {
            ExternalNetwork.initialize(base)
            preferences.edit().clear().commit()
        }
    }

    @Test fun changingTheProxyRoutesExistingApiClientsAndWebView() {
        val previous = ExternalNetwork.settings.value
        val requests = LinkedBlockingQueue<List<String>>()
        val jacRed = JacRedClient("http://jacred.proxy-test.example", "fixture-key")
        lateinit var activity: OfflineSearchDebugActivity
        var webView: WebView? = null
        activityRule.scenario.onActivity { activity = it }
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { proxy ->
            val worker = Thread {
                while (!proxy.isClosed) {
                    try {
                        proxy.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val reader = socket.getInputStream().bufferedReader()
                            val headers = generateSequence(reader::readLine).takeWhile { it.isNotEmpty() }.toList()
                            requests.put(headers)
                            val body = when {
                                headers.firstOrNull()?.contains("jacred.proxy-test.example") == true -> """{"Results":[]}"""
                                else -> "[]"
                            }
                            val bytes = body.toByteArray()
                            socket.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                write(bytes)
                                flush()
                            }
                        }
                    } catch (_: java.io.IOException) {
                        if (!proxy.isClosed) return@Thread
                    }
                }
            }.apply { isDaemon = true; start() }
            try {
                runBlocking {
                    withTimeout(20_000) {
                        ExternalNetwork.save(activity, previous.copy(
                            proxyEnabled = true, proxyAddress = "127.0.0.1:${proxy.localPort}", proxyCredentials = null
                        )).await()
                        assertTrue(jacRed.checkAvailability())
                    }
                }
                val jacRequest = requireNotNull(requests.poll(5, TimeUnit.SECONDS))
                assertTrue(jacRequest.first().startsWith("GET http://jacred.proxy-test.example/"))
                assertTrue(jacRequest.any { it.equals("X-Api-Key: fixture-key", ignoreCase = true) })
                activityRule.scenario.onActivity {
                    val web = WebView(it).also { view -> webView = view }
                    it.root.addView(web, FrameLayout.LayoutParams(400, 400))
                    web.loadUrl("http://webview.proxy-test.example/check")
                }
                val webRequest = requireNotNull(requests.poll(5, TimeUnit.SECONDS))
                assertTrue(webRequest.first().startsWith("GET http://webview.proxy-test.example/check"))
            } finally {
                activityRule.scenario.onActivity {
                    webView?.let { view -> (view.parent as? ViewGroup)?.removeView(view); view.destroy() }
                }
                runBlocking { withTimeout(10_000) { ExternalNetwork.save(activity, previous).await() } }
                proxy.close()
                worker.join(1_000)
            }
        }
    }

    @Test fun authenticatesApiRequestsAndWebViewConnectThroughTheConfiguredProxy() {
        val previous = ExternalNetwork.settings.value
        val requests = LinkedBlockingQueue<List<String>>()
        val credentials = ProxyCredentials("tv-user", "fixture:password")
        lateinit var activity: OfflineSearchDebugActivity
        var webView: WebView? = null
        activityRule.scenario.onActivity { activity = it }
        val site = SearchSourcePreferences(activity).ruTrackerSite
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { proxy ->
            val worker = Thread {
                while (!proxy.isClosed) {
                    try {
                        proxy.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val input = socket.getInputStream().buffered()
                            val headers = input.readHeaderLines()
                            requests.put(headers)
                            val output = socket.getOutputStream()
                            if ("Proxy-Authorization: ${credentials.authorization}" !in headers) {
                                output.write(("HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                    "Proxy-Authenticate: Basic realm=fixture\r\n" +
                                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                            } else if (headers.first().startsWith("CONNECT ")) {
                                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                                requests.put(listOf("TLS record type: ${input.read()}"))
                            } else {
                                output.write(("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n" +
                                    "Connection: close\r\n\r\n{}").toByteArray())
                            }
                        }
                    } catch (_: java.io.IOException) {
                        if (proxy.isClosed) return@Thread
                    }
                }
            }.apply { isDaemon = true; start() }
            try {
                runBlocking {
                    withTimeout(10_000) {
                        ExternalNetwork.save(activity, previous.copy(
                            proxyEnabled = true, proxyAddress = "127.0.0.1:${proxy.localPort}",
                            proxyCredentials = credentials
                        )).await()
                    }
                }
                val calls = ExternalNetwork.calls { }
                val http = Request.Builder().url("http://api.proxy-test.example/").build()
                calls.newCall(http).execute().use {
                    assertEquals(200, it.code)
                    assertNull(it.request.header("Proxy-Authorization"))
                }
                val httpHeaders = requireNotNull(requests.poll(5, TimeUnit.SECONDS))
                assertEquals("GET http://api.proxy-test.example/ HTTP/1.1", httpHeaders.first())
                assertTrue("Proxy-Authorization: ${credentials.authorization}" in httpHeaders)

                val https = Request.Builder().url("https://api.proxy-test.example/").build()
                val failure = runCatching { calls.newCall(https).execute().close() }.exceptionOrNull()
                assertTrue(failure is java.io.IOException)
                assertConnect(requests, "api.proxy-test.example", credentials)

                activityRule.scenario.onActivity {
                    val web = WebView(it).also { view -> webView = view }
                    it.root.addView(web, FrameLayout.LayoutParams(400, 400))
                    web.loadUrl(site.loginUrl)
                }
                assertConnect(requests, site.host, credentials)
            } finally {
                activityRule.scenario.onActivity {
                    webView?.let { view -> (view.parent as? ViewGroup)?.removeView(view); view.destroy() }
                }
                runBlocking { withTimeout(10_000) { ExternalNetwork.save(activity, previous).await() } }
                proxy.close()
                worker.join(1_000)
            }
        }
    }

    private fun assertConnect(requests: LinkedBlockingQueue<List<String>>, host: String, credentials: ProxyCredentials) {
        val headers = requireNotNull(requests.poll(5, TimeUnit.SECONDS))
        assertEquals("CONNECT $host:443 HTTP/1.1", headers.first())
        assertTrue("Proxy-Authorization: ${credentials.authorization}" in headers)
        assertEquals(listOf("TLS record type: 22"), requests.poll(5, TimeUnit.SECONDS))
    }

    private fun java.io.BufferedInputStream.readHeaderLines(): List<String> {
        val bytes = java.io.ByteArrayOutputStream()
        var ending = 0
        while (ending != 0x0d0a0d0a) {
            val byte = read()
            if (byte < 0) throw java.io.EOFException()
            bytes.write(byte)
            ending = (ending shl 8) or byte
        }
        return bytes.toString(Charsets.US_ASCII.name()).trimEnd().split("\r\n")
    }
}
