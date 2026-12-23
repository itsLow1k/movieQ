package ru.movieq.tv.ui.common

import org.junit.Assert.*
import org.junit.Test

class WebDocumentProbeGuardTest {
    @Test fun probingDoesNotNeedPageFinished() {
        val guard = WebDocumentProbeGuard()
        val request = guard.begin(1, "https://rutracker.org/forum/login.php", 0)!!
        assertTrue(guard.complete(request))
        assertNotNull(guard.begin(1, request.url, 1000))
    }

    @Test fun lostJavascriptCallbackDoesNotBlockPollingForever() {
        val guard = WebDocumentProbeGuard(3000)
        val old = guard.begin(1, "url", 0)!!
        assertNull(guard.begin(1, "url", 1000))
        val retry = guard.begin(1, "url", 3000)!!
        assertFalse(guard.complete(old))
        assertTrue(guard.complete(retry))
    }

    @Test fun redirectWithoutStartCallbackReleasesPreviousUrl() {
        val guard = WebDocumentProbeGuard()
        val old = guard.begin(1, "login.php", 0)!!
        val redirected = guard.begin(1, "index.php", 100)!!
        assertFalse(guard.complete(old))
        assertTrue(guard.complete(redirected))
    }

    @Test fun lateResponseFromSameUrlBeforeReloadIsIgnored() {
        val guard = WebDocumentProbeGuard()
        val old = guard.begin(1, "url", 0)!!
        guard.invalidate()
        val current = guard.begin(2, "url", 100)!!
        assertFalse(guard.complete(old))
        assertNull(guard.begin(2, "url", 200))
        assertTrue(guard.complete(current))
    }
    @Test fun reloadOrRedirectDuringHtmlParsingRejectsThePendingDocument() {
        val guard = WebDocumentProbeGuard()
        val pending = guard.begin(5, "tracker.php", 0)!!
        assertTrue(guard.accepts(pending, 5, "tracker.php"))
        assertFalse(guard.accepts(pending, 6, "tracker.php"))
        assertFalse(guard.accepts(pending, 5, "login.php"))
        val next = guard.begin(6, "tracker.php", 1)!!
        assertFalse(guard.accepts(pending, 5, "tracker.php"))
        assertTrue(guard.complete(next))
    }
}
