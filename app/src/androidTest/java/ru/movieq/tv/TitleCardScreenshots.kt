package ru.movieq.tv

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

internal fun captureTitleCard(name: String) {
    val run = InstrumentationRegistry.getArguments().getString("titleCardScreenshots") ?: return
    require(run in setOf("before", "after"))
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.waitForIdleSync()
    // Let the Android TV activity/window transition finish before sampling the physical display.
    Thread.sleep(450)
    val directory = File(instrumentation.targetContext.filesDir, "title-card-screenshots/$run")
    check(directory.isDirectory || directory.mkdirs())
    val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        File(directory, "$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        screenshot.recycle()
    }
}
