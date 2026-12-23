package ru.movieq.tv

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.ui.state.MovieQViewModel

class TorrServerStartupTest {
    @Test fun startupChecksTheSavedTorrServerWithoutUserInteraction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = AppPreferences(context)
        val previous = runBlocking { preferences.getTorrServerSettingsAsync() }
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val url = "http://127.0.0.1:" + server.localPort
            val received = FutureTask {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val requestLine = reader.readLine()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                            "Content-Length: 10\r\nConnection: close\r\n\r\nMatriX.150").toByteArray(Charsets.US_ASCII)
                    )
                    requestLine
                }
            }
            thread(isDaemon = true, name = "torrserver-startup-fixture") { received.run() }
            try {
                runBlocking { preferences.saveTorrServerSettingsAsync(previous.copy(url = url)) }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    assertEquals("GET /echo HTTP/1.1", received.get(10, TimeUnit.SECONDS))
                    lateinit var model: MovieQViewModel
                    scenario.onActivity { activity ->
                        model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
                            .get(activity) as MovieQViewModel
                    }
                    val status = runBlocking {
                        withTimeout(5_000) { model.torrServerState.first { !it.testingConnection && it.available == true } }
                    }
                    assertEquals(url, status.url)
                }
            } finally {
                runBlocking { preferences.saveTorrServerSettingsAsync(previous) }
            }
        }
    }
}
