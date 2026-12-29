package ru.movieq.tv

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Button
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run only on a clean, disposable debug installation with -e firstLaunch true. */
class FirstLaunchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun launch() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun awaitScreen(expected: Class<out Activity>?, button: String? = null) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var actual = ""
        do {
            var matches = false
            instrumentation.runOnMainSync {
                val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                val current = resumed.singleOrNull()
                val focused = (current?.currentFocus as? Button)?.text?.toString()
                actual = "${resumed.map { it.javaClass.simpleName }} / $focused"
                matches = if (expected == null) resumed.isEmpty() else
                    current != null && expected.isInstance(current) && !current.isFinishing &&
                        current.hasWindowFocus() && (button == null || focused == button)
            }
            if (matches) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Expected ${expected?.simpleName} / $button, found $actual")
    }

    @Test fun declineAcceptRelaunchAndChangedDocuments() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("firstLaunch") == "true")
        check(app.packageName == "ru.movieq.tv.debug")
        val marker = File(app.noBackupFilesDir, "movieq-terms")
        check(!marker.exists()) { "Use a clean debug installation" }
        val reports = java.util.concurrent.LinkedBlockingQueue<String>()
        val previousPost = Metrics.post
        val counts = app.getSharedPreferences("daily_counts", 0)
        check(counts.all.isEmpty()) { "Use a clean debug installation" }
        Metrics.post = { request ->
            val bytes = okio.Buffer()
            requireNotNull(request.body).writeTo(bytes)
            reports.add(bytes.readUtf8().substringAfter('/'))
            204
        }
        try {
            launch()
            awaitScreen(TermsActivity::class.java)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitScreen(TermsActivity::class.java, "Отказаться и выйти")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitScreen(null)
            assertFalse(marker.exists())
            assertTrue(counts.all.isEmpty())
            assertTrue(reports.isEmpty())

            launch()
            awaitScreen(TermsActivity::class.java)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            awaitScreen(TermsActivity::class.java, "Принимаю условия")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitScreen(MainActivity::class.java)
            assertEquals(32L, marker.length())
            val until = SystemClock.elapsedRealtime() + 5000
            while ((!counts.getBoolean("deviceReported", false) || "actions:launch:1" !in reports) && SystemClock.elapsedRealtime() < until) SystemClock.sleep(25)
            assertTrue("Expected automatic launch counter", "actions:launch:1" in reports)
            assertEquals(1, reports.count { it.startsWith("device:") })
            val normalized = listOf("LICENSE", "PRIVACY.md").joinToString("\n\n") { name ->
                app.assets.open(name).bufferedReader().use { it.readText() }
                    .removePrefix("\uFEFF").replace("\r\n", "\n")
            }
            val legacyHash = java.security.MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray())
            org.junit.Assert.assertArrayEquals(legacyHash, marker.readBytes())
            finishScreen()
            launch()
            awaitScreen(MainActivity::class.java)
            finishScreen()

            marker.writeBytes(ByteArray(32))
            launch()
            awaitScreen(TermsActivity::class.java)
        } finally {
            try {
                finishScreen()
            } finally {
                Metrics.post = previousPost
                counts.edit().clear().commit()
                check(!marker.exists() || marker.delete())
            }
        }
    }

    private fun finishScreen() {
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .toList().forEach { it.finish() }
        }
        awaitScreen(null)
    }
}
