package ru.movieq.tv.ui.search

import org.junit.Assert.*
import org.junit.Test

class SearchWebLoadingPolicyTest {
    @Test fun hiddenHtmlParsingDoesNotWaitForOptionalStaticHostAndChallengesRestoreIt() {
        val policy = SearchWebLoadingPolicy()
        val asset = "https://static.rutracker.cc/js/jquery.js"
        assertFalse(policy.skipStaticResource(asset))
        policy.beginHiddenSearch()
        assertTrue(policy.skipStaticResource(asset))
        assertFalse(policy.skipStaticResource("https://challenges.cloudflare.com/turnstile/api.js"))
        assertFalse(policy.skipStaticResource("https://rutracker.org/cdn-cgi/challenge-platform/script.js"))
        assertFalse(policy.skipStaticResource("https://static.rutracker.cc.example.org/script.js"))
        policy.requireFullPage()
        assertFalse(policy.skipStaticResource(asset))
    }

    @Test fun visiblePageStartsWithFullLoading() {
        assertFalse(SearchWebLoadingPolicy().blockNetworkImages)
    }

    @Test fun challengeRestoresImagesAndRemainsFullWhenHiddenAgain() {
        val policy = SearchWebLoadingPolicy()
        policy.beginHiddenSearch()
        assertTrue(policy.blockNetworkImages)
        policy.requireFullPage()
        assertFalse(policy.blockNetworkImages)
        policy.requireFullPage()
        assertFalse(policy.blockNetworkImages)
        policy.beginHiddenSearch()
        assertTrue(policy.blockNetworkImages)
    }

    @Test fun scopedRunCancellationCannotInvalidateNewRun() {
        val guard = RuTrackerFetchRunGuard()
        guard.activate("old")
        val cancelled = guard.currentRunId()
        guard.invalidate()
        guard.activate("new")
        assertFalse(guard.accepts(cancelled!!))
        assertTrue(guard.accepts("new"))
        assertEquals("new", guard.currentRunId())
    }
}
