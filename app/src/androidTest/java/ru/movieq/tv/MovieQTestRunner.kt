package ru.movieq.tv

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import java.io.File
import java.security.MessageDigest

/** Only the instrumentation APK prepares a returning-user fixture for UI tests. */
class MovieQTestRunner : AndroidJUnitRunner() {
    private var original: ByteArray? = null
    private var fixture: File? = null

    override fun onStart() {
        // Instrumentation events must not contribute to production totals.
        Metrics.post = { 204 }
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("firstLaunch") != "true") {
            val app = targetContext
            check(app.packageName == "ru.movieq.tv.debug")
            val marker = File(app.noBackupFilesDir, "movieq-terms")
            val documents = listOf("LICENSE", "PRIVACY.md").joinToString("\n\n") { name ->
                app.assets.open(name).bufferedReader().use { it.readText() }
                    .removePrefix("\uFEFF").replace("\r\n", "\n")
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(documents.toByteArray())
            original = marker.takeIf { it.isFile }?.readBytes()
            if (!hash.contentEquals(original)) {
                fixture = marker
                marker.writeBytes(hash)
            }
        }
        super.onStart()
    }

    override fun finish(resultCode: Int, results: Bundle?) {
        fixture?.let { marker -> original?.let(marker::writeBytes) ?: marker.delete() }
        super.finish(resultCode, results)
    }
}
