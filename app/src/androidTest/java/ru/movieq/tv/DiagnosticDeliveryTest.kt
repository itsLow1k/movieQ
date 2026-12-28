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

    @Test fun deviceRetriesUntilAcknowledgedAndSurvivesUpgrade() {
        org.junit.Assume.assumeTrue(BuildConfig.REPORT_KEY.isNotEmpty())
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = app.getSharedPreferences("device_fixture", 0)
        val reports = mutableListOf<String>()
        val previous = Metrics.post
        p.edit().clear().commit()
        try {
            Metrics.post = { request ->
                reports.add(Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8())
                if (reports.size == 1) 503 else 204
            }
            Metrics.reportDevice(p, app)
            assertTrue(p.all.isEmpty())
            Metrics.reportDevice(p, app)
            assertEquals(mapOf("deviceReported" to true), p.all)
            p.edit().putInt("version", BuildConfig.VERSION_CODE - 1).commit()
            Metrics.reportDevice(p, app)
            assertEquals(2, reports.size)
            assertTrue(reports.all { it.matches(Regex("device:(phone|tablet|tv|box|tvunknown|other):1")) })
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
        p.edit().clear().putLong("last", today).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()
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
            assertTrue(batch.any { it.startsWith("diag:") && it.endsWith(".player.timeout.0.0:20") })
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
        p.edit().clear().putLong("last", TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()))
            .putInt("version", BuildConfig.VERSION_CODE - 1).commit()
        try {
            Metrics.post = { request ->
                reports.add(Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8())
                503
            }
            Metrics.start(isolated, false)
            assertEquals("update:upgraded:1", reports.poll(2, TimeUnit.SECONDS))
            Metrics.start(isolated, false)
            assertNull(reports.poll(1, TimeUnit.SECONDS))
            assertEquals(1, p.getInt("update:upgraded", 0))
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
        p.edit().clear().putLong("last", today).commit()
        try {
            Metrics.post = { request ->
                val body = Buffer()
                requireNotNull(request.body).writeTo(body)
                reports.add(body.readUtf8())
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
            assertEquals("update:upgraded:1", reports.poll(2, TimeUnit.SECONDS))
            Metrics.start(isolated, false)
            val deadline = android.os.SystemClock.elapsedRealtime() + 8000
            while (p.all.keys.any { it.startsWith("diag:") || it == "update:upgraded" } &&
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
