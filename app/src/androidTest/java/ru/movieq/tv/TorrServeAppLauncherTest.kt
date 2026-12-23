package ru.movieq.tv

import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.pressKey
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.hasFocus
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.data.torrserver.TorrServeApk
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.ui.torrserver.TorrServeAppLauncher

class TorrServeAppLauncherTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()

    @Test fun installedVariantsOpenWithoutSendingATorrent() {
        compose.runOnUiThread {
            for (name in listOf(TorrServerDefaults.EXTERNAL_PACKAGE, TorrServerDefaults.SILO_PACKAGE)) {
                val app = Intent(Intent.ACTION_MAIN).setPackage(name)
                val launched = mutableListOf<Intent>()
                assertTrue(TorrServeAppLauncher(compose.activity,
                    findApp = { app.takeIf { intent -> intent.getPackage() == it } },
                    launch = { launched += it }
                ).open())
                assertSame(app, launched.single())
                assertNull(launched.single().data)
            }
        }
    }

    @Test fun missingAppOffersAnExplicitDownloadAndHandsTheApkToAndroid() {
        val apk = localApkFixture()
        val launched = mutableListOf<Intent>()
        try {
            compose.runOnUiThread {
                assertFalse(TorrServeAppLauncher(compose.activity, findApp = { null },
                    launch = { launched += it }, downloadApk = { apk }, canInstall = { true }).open())
            }
            onView(withText("Установить TorrServe")).inRoot(isDialog()).check(matches(isDisplayed()))
            assertTrue(launched.isEmpty())
            confirm("Скачать и установить")
            compose.waitForIdle()
            val intent = launched.single()
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertEquals("content", intent.data?.scheme)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        } finally {
            apk.delete()
        }
    }

    @Test fun grantingPermissionResumesInstallationWithTheAlreadyDownloadedApk() {
        val apk = localApkFixture()
        val launched = mutableListOf<Intent>()
        var allowed = false
        var downloads = 0
        lateinit var launcher: TorrServeAppLauncher
        try {
            compose.runOnUiThread {
                launcher = TorrServeAppLauncher(compose.activity, findApp = { null }, launch = { launched += it },
                    downloadApk = { downloads++; apk }, canInstall = { allowed })
                launcher.open()
            }
            confirm("Скачать и установить")
            confirm("Открыть настройки")
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, launched.single().action)
            compose.runOnUiThread {
                allowed = true
                launcher.onResume()
                launcher.onResume()
            }
            assertEquals(1, downloads)
            assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Intent.ACTION_VIEW), launched.map { it.action })
        } finally {
            apk.delete()
        }
    }

    @Test fun downloadsTheLatestMatrixReleaseAndPreparesItForAndroid() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("torrserveLiveDownload") == "true")
        val launched = AtomicReference<Intent>()
        val apk = TorrServeApk.cachedFile(compose.activity.cacheDir)
        if (apk.isFile) assertTrue(apk.delete())
        try {
            compose.runOnUiThread {
                TorrServeAppLauncher(compose.activity, findApp = { null }, launch = launched::set, canInstall = { true }).open()
            }
            confirm("Скачать и установить")
            compose.waitUntil(45_000) { launched.get() != null }
            val info = compose.activity.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            assertEquals(TorrServerDefaults.EXTERNAL_PACKAGE, info?.packageName)
            assertTrue(info?.versionName.orEmpty().startsWith("MatriX.", ignoreCase = true))
            assertEquals("application/vnd.android.package-archive", launched.get().type)
        } finally {
            apk.delete()
        }
    }

    private fun localApkFixture(): File {
        val directory = File(compose.activity.cacheDir, "torrserve-install").apply { mkdirs() }
        return File.createTempFile("test-installer-", ".apk", directory)
    }

    private fun confirm(text: String) {
        onView(withText(text)).inRoot(isDialog()).check(matches(hasFocus())).perform(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
    }
}
