package ru.movieq.tv

import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.network.ApiHttpException

class DiagnosticsTest {
    @Test fun boundedEnvironmentAndPlaybackNeverIncludeRawText() {
        val error = java.io.IOException("https://secret.example/private?token=hidden").apply {
            stackTrace = Array(5) { StackTraceElement("ru.movieq.tv.Player", "load", "Video$it.kt", 999999) }
        }
        val context = ".e35.tv.main.active.hlsend.popen.lhnx20s"
        val key = Diagnostics.key(FailureAt.PLAYER, error, media = 3001, context = context)
        assertTrue(Diagnostics.valid(key))
        assertTrue(key.contains(context))
        assertFalse(key.contains("secret"))
        assertTrue(key.length <= 145)
        assertFalse(Diagnostics.valid(key.replace("tv.main", "model.main")))
        assertFalse(Diagnostics.valid(key.replace("hlsend", "password")))
        assertFalse(Diagnostics.valid(key.replace("lhnx20s", "private")))
    }

    @Test fun noFreeTextOrPathInReport() {
        val secret = "user@host.invalid/?token=password"
        val error = SocketTimeoutException(secret).apply {
            stackTrace = arrayOf(StackTraceElement("com.vendor.Library", "method", "Hidden.kt", 11),
                StackTraceElement("ru.movieq.tv.MainActivity", "method", "/private/file.kt", 12),
                StackTraceElement("ru.movieq.tv.MainActivity", "open", "MainActivity.kt", 90))
        }
        val first = Diagnostics.key(FailureAt.RUTOR, IllegalStateException(secret, error).apply { stackTrace = emptyArray() })
        assertTrue(Diagnostics.valid(first))
        assertTrue(first.matches(Regex("""diag:${Regex.escape(BuildConfig.VERSION_NAME.substringBefore('-'))}d${BuildConfig.VERSION_CODE}\.rutor\.timeout\.0\.0\.[0-9a-f]{8}x90""")))
        assertFalse("password" in first)
        assertFalse("MainActivity" in first)
        assertFalse(Diagnostics.valid(first + ".user"))
        assertEquals(mapOf(first to 3), queuedCounters(mapOf(first to 3, "diag:$secret" to 4)))
    }

    @Test fun statusAndMediaCodeAreBounded() {
        val error = ApiHttpException(403, "https://private.example").apply { stackTrace = emptyArray() }
        val key = Diagnostics.key(FailureAt.PLAYER, error, media = 2004)
        assertTrue(key.endsWith(".player.http.403.2004"))
        assertTrue(Diagnostics.valid(key))
        assertTrue(Diagnostics.key(FailureAt.WEB, media = 99999, http = 712).endsWith(".0.0"))
    }

    @Test fun framesCappedAndReleaseLocationStable() {
        val failure = NullPointerException().apply {
            stackTrace = Array(40) { StackTraceElement("ru.movieq.tv.MainActivity", "x", "MainActivity.kt", it+1) }
        }
        val key = Diagnostics.key(FailureAt.CRASH, failure)
        assertTrue(Diagnostics.valid(key))
        assertEquals(5, Regex("""[a-f0-9]{8}x[0-9]+""").findAll(key).count())
        val frame = StackTraceElement("rz2", "a", "SourceFile", 82)
        assertEquals("e241131bx82", Diagnostics.frameCode(frame, false))
    }
}
