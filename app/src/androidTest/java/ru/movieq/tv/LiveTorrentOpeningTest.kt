package ru.movieq.tv

import android.content.Intent
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.ui.search.SearchController
import ru.movieq.tv.domain.model.TorrentItem
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import java.net.Proxy
import java.util.concurrent.TimeUnit
import ru.movieq.tv.ui.torrserver.TorrServerController
import ru.movieq.tv.domain.torrserver.TorrServerUseCase
import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient

/** Opt-in real network reproduction. Uses the account already configured on the emulator. */
class LiveTorrentOpeningTest {
    @Test fun emperorSeasonThreeCompletedReleaseOpensInTorrServe() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveTorrent") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model = MainActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }.get(activity) as MovieQViewModel
        fun waitUntil(seconds: Int, condition: () -> Boolean): Boolean {
            val deadline = System.nanoTime() + seconds * 1_000_000_000L
            while (System.nanoTime() < deadline) { if (condition()) return true; Thread.sleep(250) }
            return condition()
        }
        Thread.sleep(4000)
        assertTrue(waitUntil(50) { !model.authState.value.ruTrackerSiteChecking })
        Log.i("LiveTorrent", "AVAILABILITY ${model.authState.value.ruTrackerSiteStatus}")
        if (model.authState.value.ruTrackerChallengeRequired) {
            instrumentation.runOnMainSync { activity.onRuTrackerChallengeRequested() }
            Log.i("LiveTorrent", "CHALLENGE_OPEN: waiting for automatic or manual completion")
            assertTrue("Cloudflare still requires completion", waitUntil(180) { model.authState.value.ruTrackerSiteAvailable == true })
        }
        assertTrue("Search unavailable: ${model.authState.value.ruTrackerSiteStatus}", model.authState.value.ruTrackerSearchAvailable)
        instrumentation.runOnMainSync { activity.onSearchRequested("Сокровища императора 3 сезон") }
        assertTrue("Search did not finish", waitUntil(180) { !model.searchState.value.inProgress })
        val search = MainActivity::class.java.getDeclaredField("searchController").apply { isAccessible = true }.get(activity)
        val webSearch = SearchController::class.java.getDeclaredField("webSearch").apply { isAccessible = true }.get(search)
        @Suppress("UNCHECKED_CAST")
        val items = (webSearch.javaClass.getDeclaredField("collectedSearchItems").apply {
            isAccessible = true
        }.get(webSearch) as List<TorrentItem>).toList()
        items.take(10).forEachIndexed { index, item -> Log.i("LiveTorrent", "RESULT ${index + 1}: ${item.title} ${item.url}") }
        assertTrue("No results: ${model.searchState.value.status}", items.isNotEmpty())
        // Seed counts can change the order of a live tracker response.
        val selected = items.firstOrNull {
            RuTrackerTorrentClient.extractTopicId(it.url) == "6848172" &&
                Regex("(?:^|\\s)13\\s+из\\s+13").containsMatchIn(it.title)
        }
        assertNotNull("Completed 13/13 release not found", selected)
        val torrentController = MainActivity::class.java.getDeclaredField("torrServerController").apply { isAccessible = true }.get(activity)
        val useCase = TorrServerController::class.java.getDeclaredField("useCase").apply { isAccessible = true }.get(torrentController) as TorrServerUseCase
        val freshPayload = runBlocking { useCase.prepareTorrentPayload(selected!!) }
        assertEquals("6848172", freshPayload.topicId)
        assertTrue("Fresh network response is not valid metainfo", RuTrackerTorrentClient.looksLikeTorrent(freshPayload.bytes))
        Log.i("LiveTorrent", "FRESH_DOWNLOAD_VALID bytes=${freshPayload.bytes.size}")
        Log.i("LiveTorrent", "OPEN ${selected!!.title} ${selected.url}")
        instrumentation.runOnMainSync { activity.onTorrentSelected(selected) }
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("Opening did not finish", waitUntil(185) {
            !model.torrServerState.value.addingTorrent && runBlocking { model.getSavedTorrent(selected!!) } != null
        })
        assertNotNull("Torrent preparation failed; no saved payload", runBlocking { model.getSavedTorrent(selected) })
        Log.i("LiveTorrent", "PREPARED_AND_HANDOFF_COMPLETE")
        // Keep the sender alive until the receiver has read the URI. Finishing an
        // instrumentation session force-stops its app and revokes temporary grants.
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
        assertTrue("TorrServer did not receive the selected torrent", waitUntil(60) {
            runCatching {
                val request = Request.Builder().url("http://127.0.0.1:8090/torrents")
                    .post("""{"action":"list"}""".toRequestBody("application/json".toMediaType())).build()
                http.newCall(request).execute().use { response ->
                    val list = JSONArray(response.body.string())
                    (0 until list.length()).any { list.getJSONObject(it).optString("hash") == "53dfc441aa688b099c1152dfd2b77ffe57bde2eb" }
                }
            }.getOrDefault(false)
        })
        Log.i("LiveTorrent", "SERVER_CONFIRMED_53dfc441aa688b099c1152dfd2b77ffe57bde2eb")
        Thread.sleep(10000)
    }
}
