package ru.movieq.tv

import android.widget.FrameLayout
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.di.AppContainer
import ru.movieq.tv.data.torrserver.TorrServerClient
import ru.movieq.tv.ui.settings.SettingsController
import ru.movieq.tv.ui.state.MovieQViewModel

class TorrServerAvailabilityUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun savingAnAddressAndReturningFromTorrentHandoffRefreshTheHomeStatus() {
        val activityClass = MainActivity::class.java
        val modelField = activityClass.getDeclaredField("viewModel").apply { isAccessible = true }
        val model = modelField.get(compose.activity) as MovieQViewModel
        compose.waitUntil(20_000) { model.torrServerState.value.available != null }
        val preferences = AppPreferences(compose.activity)
        val originalSettings = runBlocking { preferences.getTorrServerSettingsAsync() }

        val reachable = AtomicBoolean(false)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true, name = "torrserver-availability-fixture") {
                while (!server.isClosed) {
                    try {
                        server.accept().use client@ { socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            if (reader.readLine()?.startsWith("GET /echo ") != true) return@client
                            while (!reader.readLine().isNullOrEmpty()) { }
                            val status = if (reachable.get()) "200 OK" else "503 Service Unavailable"
                            socket.getOutputStream().write(
                                ("HTTP/1.1 $status\r\nContent-Type: text/plain\r\n" +
                                    "Content-Length: 10\r\nConnection: close\r\n\r\nMatriX.150")
                                    .toByteArray(Charsets.US_ASCII)
                            )
                        }
                    } catch (error: IOException) {
                        if (!server.isClosed) throw error
                    }
                }
            }

            fun assertAvailability(available: Boolean) {
                compose.waitUntil(8_000) {
                    model.torrServerState.value.let { !it.testingConnection && it.available == available }
                }
                compose.onNodeWithTag("server-availability", useUnmergedTree = true)
                    .assertTextEquals(if (available) "TorrServer доступен" else "TorrServer недоступен")
                val recovery = compose.onNodeWithTag("server-recovery")
                if (available) recovery.assertDoesNotExist() else recovery.assertIsDisplayed().assertHasClickAction()
            }

            try {
                val address = "http://127.0.0.1:${server.localPort}"
                compose.runOnUiThread { compose.activity.onSettingsRequested() }
                compose.onNodeWithText("TorrServer").performClick()
                compose.onNodeWithText("Адрес сервера").performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement(address)
                compose.onNodeWithText("Сохранить").performClick()
                compose.onNodeWithText("Готово").performClick()
                compose.waitUntil(8_000) { model.torrServerState.value.url == address }
                assertAvailability(false)

                val scenario = compose.activityRule.scenario
                for (available in listOf(true, false)) {
                    scenario.onActivity { it.onTorrServerActivityStarted() }
                    scenario.moveToState(Lifecycle.State.STARTED)
                    reachable.set(available)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    assertAvailability(available)
                }
            } finally {
                runBlocking { preferences.saveTorrServerSettingsAsync(originalSettings) }
            }
        }
    }

    @Test fun changingAddressCancelsTheOldProbeAndTheLocalProbeRetriesARefusedConnection() {
        Thread.sleep(2500)
        val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }.get(compose.activity) as MovieQViewModel
        val container = MainActivity::class.java.getDeclaredField("appContainer").apply { isAccessible = true }.get(compose.activity) as AppContainer
        val firstStarted = CountDownLatch(1)
        val firstCancelled = CountDownLatch(1)
        val secondAttempts = AtomicInteger()
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { firstCancelled.countDown() }
        }).addInterceptor { chain ->
            if (chain.request().url.port == 12345) {
                firstStarted.countDown()
                firstCancelled.await(5, TimeUnit.SECONDS)
                throw IOException("cancelled")
            }
            if (secondAttempts.incrementAndGet() == 1) throw ConnectException("Server still starting")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("MatriX.150".toResponseBody()).build()
        }.build()
        val scope = MainScope()
        val client = TorrServerClient(object : TorrServerClient.BaseUrlProvider {
            override fun getTorrServerUrl() = model.torrServerState.value.url
        }, object : TorrServerClient.TimeoutProvider {
            override fun getConnectTimeoutMs() = 1000L
            override fun getReadTimeoutMs() = 1000L
        }) { _, _ -> http }
        lateinit var settings: SettingsController
        compose.runOnUiThread {
            settings = SettingsController(compose.activity, FrameLayout(compose.activity), scope, model,
                container.sessionRepository, client, object : SettingsController.Callback {
                    override fun onLoginRequestedFromSettings() = Unit
                    override fun onDomainChallengeRequested(site: RuTrackerSite) = Unit
                    override fun onCookieSettingsRequestedFromSettings() = Unit
                    override fun onSettingsClosed() = Unit
                    override fun onRuTrackerSiteChanged(site: RuTrackerSite, showSourceServers: Boolean) = Unit
                })
        }
        try {
            compose.runOnUiThread {
                model.updateTorrServerUrl("http://127.0.0.1:12345")
                settings.checkTorrServerAvailability(false)
            }
            assertTrue("Probe ignored the configured server address", firstStarted.await(5, TimeUnit.SECONDS))
            compose.runOnUiThread {
                model.updateTorrServerUrl("http://127.0.0.1:12346")
                settings.checkTorrServerAvailability(showToast = false, retryLocal = true)
            }
            assertTrue("Old HTTP call kept running", firstCancelled.await(5, TimeUnit.SECONDS))
            compose.waitUntil(5000) { !model.torrServerState.value.testingConnection && model.torrServerState.value.available == true }
            assertEquals(2, secondAttempts.get())
            assertEquals("http://127.0.0.1:12346", model.torrServerState.value.url)
        } finally {
            compose.runOnUiThread { scope.cancel() }
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }
}
