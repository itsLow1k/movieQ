package ru.movieq.tv

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class DiagnosticDeliveryTest {
    companion object {
        // Restoring the app can start a daily upload. Keep it outside all fake transports.
        @JvmStatic @org.junit.AfterClass fun restoreApp() {
            Metrics.start(InstrumentationRegistry.getInstrumentation().targetContext, false)
        }
    }

    private val version = BuildConfig.VERSION_NAME.substringBefore('-')

    @Test fun recoveryBatchContainsOnlyBoundedFieldsAndOneFinalResult() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("recovery_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val reports = LinkedBlockingQueue<String>()
        val previous = Metrics.post
        p.edit().clear().putBoolean("deviceReported", true)
            .putLong("last", TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()
                reports.add(body)
                204
            }
            Metrics.start(isolated, false)
            val operation = ru.movieq.tv.ui.hdrezka.PlaybackOperation("open")
            val context = ru.movieq.tv.ui.hdrezka.playbackContext("open", 'l', 'h', 'n', 'x', 2, 0, 3200)
            Metrics.failure(FailureAt.PLAYER, java.io.IOException("secret.example").apply { stackTrace = emptyArray() },
                media = 3001, point = "hlsend", playback = context)
            operation.retry()
            operation.ready()
            operation.cancel()
            kotlinx.coroutines.runBlocking { Metrics.retry(isolated) }
            val keys = reports.map { it.substringAfter('/') }
            assertEquals(5, keys.size)
            assertTrue(reports.all { it.length <= 192 && !it.contains("secret") })
            assertTrue(keys.single { it.startsWith("diag:") }.let {
                it.contains(".player.io.0.3001.e") && it.endsWith(".hlsend.popen.lhnx20s:1")
            })
            assertEquals(setOf("start", "retry", "attempt", "recovered").map { "playback:open.$it.$version:1" }.toSet(),
                keys.filter { it.startsWith("playback:") }.toSet())
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }

    @Test fun deviceRetriesIndependentlyAndReusesReceipt() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("device_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val reports = LinkedBlockingQueue<String>()
        val previous = Metrics.post
        p.edit().clear().putLong("last", TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())).commit()
        try {
            Metrics.post = { request ->
                reports.add(Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8())
                503
            }
            Metrics.start(isolated, false)
            val first = requireNotNull(reports.poll(3, TimeUnit.SECONDS))
            assertTrue(first.matches(Regex("[a-f0-9]{32}/device:(phone|tablet|tv|box|tvunknown|other):1")))
            await { p.contains("retry_DEVICE") }
            assertFalse(p.getBoolean("deviceReported", false))
            p.edit().remove("DEVICE").commit()
            Metrics.post = { request ->
                reports.add(Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8())
                204
            }
            kotlinx.coroutines.runBlocking { Metrics.retry(isolated) }
            assertEquals(first, reports.poll(2, TimeUnit.SECONDS))
            assertTrue(p.getBoolean("deviceReported", false))
            p.edit().putInt("version", BuildConfig.VERSION_CODE - 1).commit()
            Metrics.start(isolated, false)
            assertEquals("upgrade:$version:1", reports.poll(2, TimeUnit.SECONDS)?.substringAfter('/'))
            await { !p.contains("upgrade:$version") }
            assertTrue(reports.isEmpty())
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 3000
        while (!condition() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
        assertTrue(condition())
    }

    @Test fun newDayUpgradeSendsOneVersionEvenIfDailyRequestsFail() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("daily_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val reports = LinkedBlockingQueue<String>()
        val previous = Metrics.post
        p.edit().clear().putInt("version", BuildConfig.VERSION_CODE - 1).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8().substringAfter('/')
                reports.add(body)
                if (body.startsWith("region:") || body.startsWith("android:")) 503 else 204
            }
            Metrics.start(isolated, true)
            await { p.getBoolean("deviceReported", false) && p.contains("retry_DAILY") &&
                !p.contains("upgrade:$version") && !p.contains("actions:launch") }
            assertEquals(1, reports.count { it == "upgrade:$version:1" })
            assertFalse(reports.any { it.startsWith("version:") })
            assertTrue(p.all.keys.any { it.startsWith("android:") })
            assertTrue("actions:launch:1" in reports)
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }

    @Test fun twoPendingUpgradesPreserveTargetsAndBadCounterDoesNotBlockOthers() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("multi_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val reports = LinkedBlockingQueue<String>()
        val previous = Metrics.post
        p.edit().clear().putBoolean("deviceReported", true)
            .putLong("last", TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()))
            .putInt("version", BuildConfig.VERSION_CODE - 1).putInt("upgrade:1.0.0", 1)
            .putInt("stage:start.1.0.0", 1).putInt("stage:done.1.0.0", 1).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8().substringAfter('/')
                reports.add(body)
                if (body.startsWith("stage:start")) 400 else 204
            }
            Metrics.start(isolated, false)
            await { queuedCounters(p.all).isEmpty() }
            assertEquals(setOf("upgrade:1.0.0:1", "upgrade:$version:1", "stage:start.1.0.0:1",
                "stage:done.1.0.0:1"), reports.toSet())
            assertEquals(4, reports.size)
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }

    @Test fun burstIsGroupedAndInFlightErrorsWaitForCooldown() {
        org.junit.Assume.assumeTrue(BuildConfig.REPORT_KEY.isNotEmpty())
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("burst_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val reports = LinkedBlockingQueue<String>()
        val previous = Metrics.post
        val today = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())
        p.edit().clear().putBoolean("deviceReported", true).putLong("last", today).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8().substringAfter('/')
                if (body.startsWith("errors:")) Metrics.hit(Metric.PLAYER_ERROR)
                reports.add(body)
                204
            }
            Metrics.start(isolated, true)
            repeat(20) {
                Metrics.hit(Metric.PLAYER_ERROR)
                Metrics.failure(FailureAt.PLAYER, reason = FailureKind.TIMEOUT)
            }
            assertNull(reports.poll(1, TimeUnit.SECONDS))
            val batch = List(2) { requireNotNull(reports.poll(7, TimeUnit.SECONDS)) }
            assertTrue("errors:player:20" in batch)
            assertTrue(batch.any { it.startsWith("diag:") && it.contains(".player.timeout.0.0.e") && it.endsWith(":20") })
            Metrics.start(isolated, false)
            assertNull(reports.poll(6, TimeUnit.SECONDS))
            assertEquals(1, p.getInt("errors:player", 0))
            assertEquals(1, p.getInt("actions:launch", 0))
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }

    @Test fun failedUpgradeStaysQueuedAcrossLaunches() {
        org.junit.Assume.assumeTrue(BuildConfig.REPORT_KEY.isNotEmpty())
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("offline_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val previous = Metrics.post
        val reports = LinkedBlockingQueue<String>()
        p.edit().clear().putBoolean("deviceReported", true).putLong("last", TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()))
            .putInt("version", BuildConfig.VERSION_CODE - 1).commit()
        try {
            Metrics.post = { request ->
                reports.add(Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8().substringAfter('/'))
                503
            }
            Metrics.start(isolated, false)
            assertEquals("upgrade:$version:1", reports.poll(2, TimeUnit.SECONDS))
            Metrics.start(isolated, false)
            assertNull(reports.poll(1, TimeUnit.SECONDS))
            assertEquals(1, p.getInt("upgrade:$version", 0))
            assertEquals(60_000L, p.getLong("retry_UPGRADE", 0))
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }

    @Test fun queuedCrashSurvivesUpgradeWithoutSendingExceptionText() {
        org.junit.Assume.assumeTrue(BuildConfig.REPORT_KEY.isNotEmpty())
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("diagnostic_fixture", 0)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = p
        }
        val reports = LinkedBlockingQueue<String>()
        val previous = Metrics.post
        val today = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())
        p.edit().clear().putBoolean("deviceReported", true).putLong("last", today).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer()
                requireNotNull(request.body).writeTo(body)
                reports.add(body.readUtf8().substringAfter('/'))
                204
            }
            Metrics.start(isolated, false)
            repeat(2) {
                val failure = SocketTimeoutException("user@example.org?token=hidden").apply {
                    stackTrace = arrayOf(StackTraceElement("ru.movieq.tv.MainActivity", "method", "MainActivity.kt", 90))
                }
                Metrics.failure(FailureAt.CRASH, failure)
            }
            assertTrue(reports.isEmpty())
            p.edit().putLong("last", today).putInt("version", BuildConfig.VERSION_CODE - 1).commit()
            Metrics.start(isolated, false)
            assertEquals("upgrade:$version:1", reports.poll(2, TimeUnit.SECONDS))
            Metrics.start(isolated, false)
            val deadline = android.os.SystemClock.elapsedRealtime() + 8000
            while (p.all.keys.any { it.startsWith("diag:") || it == "upgrade:$version" } &&
                android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(25)
            val crash = reports.single { it.startsWith("diag:") }
            assertTrue(crash.contains(".crash.timeout.0.0."))
            assertTrue(crash.endsWith("x90:2"))
            assertFalse(reports.any { "hidden" in it || "example" in it || "MainActivity" in it })
            assertEquals(listOf(crash), reports.toList())
            assertFalse(p.all.keys.any { it.startsWith("diag:") })
        } finally {
            Metrics.post = previous
            p.edit().clear().commit()
        }
    }
}
