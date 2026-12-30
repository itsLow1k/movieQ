package ru.movieq.tv

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import ru.movieq.tv.config.JacRedServers
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.SavedTorrent
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.data.source.jacred.JacRedClient
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.search.SearchController

class JacRedModeUiTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: ServerSocket
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var holdCheck = false
    @Volatile private var rejectActive = false
    @Volatile private var trackerCatalogSupported = true
    private val checkStarted = CountDownLatch(1)
    private val releaseCheck = CountDownLatch(1)
    private val previous = mutableMapOf<String, String?>()
    private var previousHidden: Set<String>? = null
    private val key = "jacred-fixture-key"
    private val hash = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "").take(40).uppercase()
    private val magnet get() = "magnet:?xt=urn:btih:$hash"
    private val url get() = "http://127.0.0.1:${server.localPort}"
    private val seed = object : ExternalResource() {
        override fun before() {
            val prefs = context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
            listOf("interaction_mode", "jacred_url", "jacred_api_key", "jacred_servers", "jacred_profiles_v1").forEach { previous[it] = prefs.getString(it, null) }
            previousHidden = prefs.getStringSet("jacred_hidden_servers", null)?.toSet()
            server = ServerSocket(0)
            Thread {
                while (!server.isClosed) {
                    try { server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val first = reader.readLine().orEmpty()
                        val headers = StringBuilder(first)
                        while (true) { val line = reader.readLine(); if (line.isNullOrEmpty()) break; headers.append('\n').append(line) }
                        requests += headers.toString()
                        val query = first.substringAfter("query=", "").substringBefore(' ')
                        val discovery = first.contains("/api/v1.0/trackers") || first.contains("/api/v2.0/indexers ")
                        if (!discovery && query.isEmpty() && holdCheck) {
                            checkStarted.countDown()
                            releaseCheck.await(15, TimeUnit.SECONDS)
                        }
                        val record = """{"Title":"JacRed fixture 1080p","Details":"https://kinozal.example/topic?t=123","Tracker":"kinozal","Category":[2000],"Size":1073741824,"Seeders":5,"MagnetUri":"$magnet","info":{"relased":2010,"quality":1080,"videotype":"sdr"}}"""
                        val body = if (discovery) {
                            if (first.contains("/other/api/")) "[\"rutor\"]" else "[\"kinozal\",\"rutracker\"]"
                        } else when (query) {
                            "" -> """{"Results":[]}"""
                            "mixed" -> """{"Results":[$record,{"Title":"Broken 1080p","Category":[2000],"MagnetUri":""}]}"""
                            else -> """{"Results":[$record]}"""
                        }
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val status = when {
                            rejectActive && first.startsWith("GET /api/v2.0/indexers/all/results") -> "403 Forbidden"
                            first.contains("/blocked/api/") -> "403 Forbidden"
                            discovery && !trackerCatalogSupported -> "404 Not Found"
                            else -> "200 OK"
                        }
                        socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray() + bytes)
                    } } catch (_: java.io.IOException) {
                        // Closing or reloading a dialog can cancel requests before the reply.
                        if (server.isClosed) break
                    }
                }
            }.apply { isDaemon = true; start() }
            assertTrue(prefs.edit().remove("jacred_hidden_servers").remove("jacred_servers").remove("jacred_profiles_v1")
                .putString("interaction_mode", "JACRED").putString("jacred_url", url).putString("jacred_api_key", key).commit())
        }
        override fun after() {
            releaseCheck.countDown()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                androidx.test.runner.lifecycle.Stage.entries.flatMap { monitor.getActivitiesInStage(it) }
                    .filterIsInstance<MainActivity>().distinct().forEach { it.finish() }
            }
            server.close()
            context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE).edit().apply {
                previous.forEach { (name, value) -> putString(name, value) }
                if (previousHidden == null) remove("jacred_hidden_servers") else putStringSet("jacred_hidden_servers", previousHidden)
            }.commit()
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun awaitHome(label: String) {
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithTag("site-status").assertTextEquals(label) }.isSuccess
        }
    }

    private fun openServerList() {
        compose.onNodeWithText("Серверы JacRed", substring = false).performClick()
        // The encrypted profiles are loaded on IO before the dialog is composed.
        compose.waitUntil(5_000) {
            compose.onNodeWithText("Добавить сервер", substring = false).isDisplayed() ||
                compose.onNodeWithTag("source-delete-window").isDisplayed()
        }
    }

    private fun openServers() {
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
    }

    private fun useLocalServersOnly() {
        assertTrue(context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE).edit()
            .putStringSet("jacred_hidden_servers", JacRedServers.publicUrls.toSet()).commit())
    }

    private fun openUnavailableServerList() {
        awaitHome("Доступен")
        useLocalServersOnly()
        rejectActive = true
        compose.activityRule.scenario.recreate()
        awaitHome("Недоступен")
        compose.onNodeWithTag("search-input").assertDoesNotExist()
        openServers()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("✓ $url") and hasText("Недоступен", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun checkingTheRecoveredActiveProfileRestoresSearchWithoutChangingItsKey() {
        openUnavailableServerList()
        rejectActive = false
        compose.onNodeWithText("Проверить доступность").performClick()
        val active = hasText("✓ $url") and hasClickAction()
        compose.waitUntil(10_000) {
            compose.onAllNodes(active and hasText("Доступен ·", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(active).performClick()
        compose.onNodeWithText("Готово").performClick()
        awaitHome("Доступен")
        compose.onNodeWithTag("search-input").assertExists()
        assertEquals(key, AppPreferences(context).ruTrackerInteraction.jacRedApiKey)
    }

    @Test fun checkingTheActiveProfileContinuesAfterClosingTheList() {
        openUnavailableServerList()
        rejectActive = false
        holdCheck = true
        compose.onNodeWithText("Проверить доступность").performClick()
        compose.waitUntil(5_000) { checkStarted.count == 0L }
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Готово").performClick()
        try {
            compose.onNodeWithTag("site-status").assertTextEquals("Проверяем…")
        } finally {
            releaseCheck.countDown()
        }
        awaitHome("Доступен")
        compose.onNodeWithTag("search-input").assertExists()
        assertEquals(url, AppPreferences(context).ruTrackerInteraction.jacRedUrl)
    }

    @Test fun checkingTheListDoesNotReplaceAnUnavailableServerWithAnotherProfile() {
        awaitHome("Доступен")
        useLocalServersOnly()
        val prefs = AppPreferences(context)
        val other = JacRedServerProfile("$url/other", "other-key")
        prefs.saveJacRedServers(prefs.getJacRedServers() + other)
        rejectActive = true
        openServers()
        compose.onNodeWithText("Проверить доступность").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(other.url) and hasText("Доступен ·", substring = true)).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasText("✓ $url") and hasText("Недоступен", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Готово").performClick()
        awaitHome("Недоступен")
        assertEquals(url, prefs.ruTrackerInteraction.jacRedUrl)
        assertEquals(key, prefs.ruTrackerInteraction.jacRedApiKey)
    }

    @Test fun deletingTheActiveServerLeavesTheChoiceEmptyEvenWithAnAvailableBackupAfterRestart() {
        awaitHome("Доступен")
        useLocalServersOnly()
        val prefs = AppPreferences(context)
        val other = JacRedServerProfile("$url/other", "other-key")
        prefs.saveJacRedServers(prefs.getJacRedServers() + other)
        openServers()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(other.url) and hasText("Доступен ·", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("delete-server:$url").performClick()
        compose.onNodeWithText("Удалить сервер").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Выбрать сервер").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Готово").performClick()
        awaitHome("Недоступен")
        compose.activityRule.scenario.recreate()
        awaitHome("Недоступен")
        assertEquals("", prefs.ruTrackerInteraction.jacRedUrl)
        assertEquals("", prefs.ruTrackerInteraction.jacRedApiKey)
        assertEquals(listOf(other), prefs.getJacRedServers())
        compose.onNodeWithTag("search-input").assertDoesNotExist()
    }

    @Test fun unreadableProfilesRequireExplicitResetAndBackPreservesThem() {
        awaitHome("Доступен")
        useLocalServersOnly()
        val prefs = context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
        val protected = "jacred_profiles_v1"
        assertTrue(prefs.edit().putString(protected, "broken").commit())
        openServers()
        val dialog = compose.onNodeWithTag("source-delete-window")
        compose.waitUntil(5_000) { dialog.isDisplayed() }
        compose.onNode(hasText("Назад") and hasAnyAncestor(hasTestTag("source-delete-window"))).assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { !dialog.isDisplayed() }
        assertEquals("broken", prefs.getString(protected, null))
        openServerList()
        compose.waitUntil(5_000) { dialog.isDisplayed() }
        compose.onNodeWithText("Сбросить").performClick()
        compose.waitUntil(5_000) { !prefs.contains(protected) }
        assertEquals("", AppPreferences(context).jacRedUrl)
    }

    @Test fun availabilityUsesEachJacRedProfilesOwnKeyAndStopsAtTheFirstWorkingServer() {
        val available = compose.onNodeWithTag("site-status")
        compose.waitUntil(15_000) {
            runCatching { available.assertTextEquals("Доступен") }.isSuccess
        }
        val blocked = JacRedServerProfile("$url/blocked", "blocked-key")
        val working = JacRedServerProfile("$url/working", "working-key")
        val unused = JacRedServerProfile("$url/unused", "unused-key")
        val preferences = AppPreferences(context)
        preferences.saveApiServer(preferences.ruTrackerInteraction.copy(
            mode = SourceSearchMode.JACRED, jacRedUrl = blocked.url, jacRedApiKey = blocked.apiKey
        ))
        preferences.saveJacRedServers(listOf(working, unused))
        requests.clear()
        compose.runOnUiThread {
            val settings = MainActivity::class.java.getDeclaredField("settingsController").apply { isAccessible = true }
                .get(compose.activity) as ru.movieq.tv.ui.settings.SettingsController
            settings.checkRuTrackerAvailability(showToast = false)
        }
        compose.waitUntil(10_000) { preferences.ruTrackerInteraction.jacRedUrl == working.url }
        assertEquals(2, requests.size)
        assertTrue(requests[0].startsWith("GET /blocked/api/") && requests[0].contains("X-Api-Key: " + blocked.apiKey))
        assertTrue(requests[1].startsWith("GET /working/api/") && requests[1].contains("X-Api-Key: " + working.apiKey))
        assertEquals(working.apiKey, preferences.ruTrackerInteraction.jacRedApiKey)
        assertTrue(blocked in preferences.getJacRedServers())
    }

    @Test fun relatedSearchKeepsHomeModeAndReturnsToCard() {
        awaitHome("Доступен")
        val item = TorrentItem(title = "Other (2024) WEB-DL 1080p", url = "https://example.test/viewtopic.php?t=88")
        val prefs = AppPreferences(context)
        val remote = InstrumentationRegistry.getInstrumentation()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("search-input").performTextReplacement("Unchanged")
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.runOnIdle {
            val search = MainActivity::class.java.getDeclaredField("searchController").apply { isAccessible = true }
                .get(compose.activity) as SearchController
            search.searchResultsView.showResults("Original", listOf(item), null)
        }
        compose.onNodeWithText(item.title).performClick()
        compose.onNodeWithTag("title-more").performClick()
        compose.onNodeWithText("Искать в другом источнике").performClick()
        compose.onNodeWithTag("related-JacRed").assertIsFocused()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("JacRed fixture 1080p", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val queries = requests.map { it.substringAfter("query=", "").substringBefore(' ') }.filter { it.isNotBlank() }
        assertEquals(listOf("Original"), queries)
        compose.onNodeWithText("JacRed fixture 1080p", substring = true).performClick()
        compose.onNodeWithTag("title-card").assertIsDisplayed()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onNodeWithTag("title-card").isDisplayed() }
        compose.onNode(hasText("Other") and hasAnyAncestor(hasTestTag("title-card"))).assertIsDisplayed()
        assertEquals(SourceSearchMode.JACRED, prefs.selectedSource)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNode(hasText(item.title) and hasClickAction()).assertIsFocused()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("search-input").assertTextContains("Unchanged")
    }

    @Test fun failedSearchUsesBackupKeyAndKeepsResultsAfterRestart() {
        awaitHome("Доступен")
        val backup = JacRedServerProfile("$url/working", "backup-key")
        val preferences = AppPreferences(context)
        preferences.saveJacRedServers(listOf(backup))
        requests.clear()
        rejectActive = true
        compose.runOnUiThread { compose.activity.onSearchRequested("fallback") }
        compose.waitUntil(12_000) {
            compose.onAllNodesWithText("JacRed fixture 1080p", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val searches = requests.filter { it.contains("query=fallback") }
        assertEquals(2, searches.size)
        assertTrue(searches[0].startsWith("GET /api/") && searches[0].contains("X-Api-Key: $key"))
        assertTrue(searches[1].startsWith("GET /working/api/") && searches[1].contains("X-Api-Key: backup-key"))
        assertEquals(backup.url, preferences.ruTrackerInteraction.jacRedUrl)
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("JacRed fixture 1080p", substring = true).assertIsDisplayed()
    }

    @Test fun authenticatedJacRedSearchUsesTheSharedResultsScreen() {
        awaitHome("Доступен")
        compose.onNodeWithText("Войти в RuTracker").assertDoesNotExist()
        compose.onNodeWithTag("search-input").assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("search-input").performTextReplacement("JacRed fixture")
        compose.onNodeWithTag("search-input").performImeAction()
        compose.waitUntil(15_000) { requests.any { it.contains("query=JacRed") } }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("JacRed fixture 1080p", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("JacRed fixture 1080p", substring = true).assertIsDisplayed()
        compose.onNodeWithText("kinozal", substring = false).assertIsDisplayed()
        assertTrue(requests.all { it.contains("/api/v2.0/indexers/all/results") && it.contains("X-Api-Key: $key") })
        assertTrue(requests.none { it.contains("Cookie:", true) || it.contains("apikey=", true) })
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("JacRed fixture 1080p", substring = true).assertIsDisplayed()
        assertEquals(1, requests.count { it.contains("query=JacRed") })
    }

    @Test fun mixedResponseDisplaysPlayableVideoAndTheSkippedCount() {
        awaitHome("Доступен")
        compose.runOnIdle { compose.activity.onSearchRequested("mixed") }
        val warning = "Пропущено раздач без поддерживаемой magnet-ссылки — 1"
        compose.waitUntil(10_000) { compose.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(warning).assertIsDisplayed()
        compose.onNodeWithText("JacRed fixture 1080p", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Broken 1080p", substring = true).assertDoesNotExist()
    }

    @Test fun serverChooserChecksAvailabilityWithoutChangingTheSavedServer() {
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.onNodeWithText("Адрес и ключ", substring = false).assertDoesNotExist()
        JacRedServers.publicUrls.forEach { address ->
            compose.onNodeWithTag("delete-server:$address").assertExists()
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Доступен ·", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(key, substring = true).assertDoesNotExist()
        assertEquals(url, AppPreferences(context).ruTrackerInteraction.jacRedUrl)
        assertEquals(key, AppPreferences(context).ruTrackerInteraction.jacRedApiKey)
        compose.onNodeWithText("Закрыть", substring = false).performClick()
        compose.waitUntil(3_000) { compose.onAllNodes(hasText("Серверы JacRed") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(url, AppPreferences(context).ruTrackerInteraction.jacRedUrl)
    }

    @Test fun addServerUpdatesAnExistingProfileAndNeverCarriesItsKeyToAnotherAddress() {
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.onNodeWithText("Добавить сервер", substring = false).performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(url)
        compose.onNodeWithText("Сохранить и выбрать", substring = false).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Сохранить и выбрать", substring = false).fetchSemanticsNodes().isEmpty() }
        assertEquals(key, AppPreferences(context).ruTrackerInteraction.jacRedApiKey)
        compose.onNodeWithText("Добавить сервер", substring = false).performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(url)
        // Use the fixture so a network outage cannot trigger fallback to the original profile.
        val otherUrl = "$url/no-key"
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(otherUrl)
        compose.onNodeWithText("Сохранить и выбрать", substring = false).performClick()
        compose.waitUntil(10_000) { AppPreferences(context).ruTrackerInteraction.jacRedUrl == otherUrl }
        compose.waitUntil(10_000) { requests.any { it.startsWith("GET /no-key/api/") } }
        assertTrue(requests.filter { it.startsWith("GET /no-key/api/") }.none { it.contains("X-Api-Key:", true) })
        assertEquals("", AppPreferences(context).ruTrackerInteraction.jacRedApiKey)
        assertEquals(key, AppPreferences(context).getJacRedServers().single { it.url == url }.apiKey)
    }

    @Test fun deletingSavedAndPublicServersPersistsWithoutChangingTheActiveServer() {
        val prefs = AppPreferences(context)
        val other = JacRedServerProfile("$url/other", "other-secret")
        prefs.saveJacRedServers(prefs.getJacRedServers() + other)
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.onNodeWithTag("delete-server:${other.url}").performScrollTo().performClick()
        compose.onNodeWithText("Назад", substring = false).assertIsFocused().performClick()
        assertTrue(AppPreferences(context).getJacRedServers().any { it.url == other.url })
        compose.onNodeWithTag("delete-server:${other.url}").performClick()
        compose.onNodeWithText("Удалить сервер", substring = false).performClick()
        compose.waitUntil(5_000) { AppPreferences(context).getJacRedServers().none { it.url == other.url } }
        compose.onNodeWithTag("delete-server:${JacRedServers.DEFAULT_URL}").performScrollTo().performClick()
        compose.onNodeWithText("Удалить сервер", substring = false).performClick()
        compose.waitUntil(5_000) { JacRedServers.DEFAULT_URL in AppPreferences(context).getHiddenJacRedServers() }
        val last = JacRedServers.publicUrls.last()
        val previousHost = JacRedServers.publicUrls.dropLast(1).last().removePrefix("https://")
        compose.onNodeWithTag("delete-server:$last").performScrollTo().performClick()
        compose.onNodeWithText("Удалить сервер", substring = false).performClick()
        compose.waitUntil(5_000) { last in AppPreferences(context).getHiddenJacRedServers() }
        // Deleting the last row returns focus to the previous remaining row.
        compose.onNode(hasText(previousHost, substring = false) and hasClickAction()).assertIsFocused()
        compose.onNodeWithText("Закрыть", substring = false).performClick()
        openServerList()
        compose.onNodeWithTag("delete-server:${JacRedServers.DEFAULT_URL}").assertDoesNotExist()
        compose.onNodeWithTag("delete-server:${other.url}").assertDoesNotExist()
        assertEquals(url, AppPreferences(context).ruTrackerInteraction.jacRedUrl)
        assertEquals(key, AppPreferences(context).ruTrackerInteraction.jacRedApiKey)
    }

    @Test fun deletingTheActiveServerClearsCredentialsWithoutFallbackAndSupportsAnEmptyList() {
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.onNodeWithTag("delete-server:$url").performClick()
        compose.onNodeWithText("Этот сервер сейчас выбран.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Удалить сервер", substring = false).performClick()
        compose.waitUntil(10_000) { AppPreferences(context).ruTrackerInteraction.jacRedUrl.isEmpty() }
        val reloaded = AppPreferences(context)
        assertEquals(SourceSearchMode.JACRED, reloaded.ruTrackerInteraction.mode)
        assertEquals("", reloaded.ruTrackerInteraction.jacRedApiKey)
        assertFalse(reloaded.getJacRedServers().any { it.url == url })
        JacRedServers.publicUrls.forEach { reloaded.deleteJacRedServer(it) }
        assertEquals(emptyList<String>(), JacRedServerProfile.choices(reloaded.getJacRedServers(), reloaded.ruTrackerInteraction,
            reloaded.getHiddenJacRedServers()).map { it.url })
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Выбрать сервер", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(url, substring = true).fetchSemanticsNodes().isEmpty() }
        openServerList()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Серверов пока нет", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Серверов пока нет", substring = false).assertExists()
        compose.onNodeWithText("Серверов пока нет", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Добавить сервер", substring = false).assertIsFocused()
        reloaded.saveApiServer(reloaded.ruTrackerInteraction.copy(mode = SourceSearchMode.JACRED, jacRedUrl = JacRedServers.DEFAULT_URL))
        assertFalse(JacRedServers.DEFAULT_URL in AppPreferences(context).getHiddenJacRedServers())
    }

    @Test fun customServerAndKeyPersistAndPreviousServersKeyIsKeptSeparate() {
        awaitHome("Доступен")
        useLocalServersOnly()
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.onNodeWithText("Добавить сервер", substring = false).performClick()
        // Programmatic focus leaves the keyboard closed; arrows move between fields.
        compose.onAllNodes(hasSetTextAction())[0].assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasSetTextAction())[1].fetchSemanticsNode().config
                .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false }
        }
        compose.onAllNodes(hasSetTextAction())[1].assertIsFocused()
        val newUrl = "$url/saved"
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(newUrl)
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("second-key")
        compose.onNodeWithText("Сохранить и выбрать", substring = false).performClick()
        compose.waitUntil(15_000) { AppPreferences(context).ruTrackerInteraction.jacRedUrl == newUrl }
        val reloaded = AppPreferences(context)
        assertEquals("second-key", reloaded.ruTrackerInteraction.jacRedApiKey)
        assertEquals(key, reloaded.getJacRedServers().single { it.url == url }.apiKey)
        assertEquals("second-key", reloaded.getJacRedServers().single { it.url == newUrl }.apiKey)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(newUrl, substring = false) and hasAnyAncestor(hasTestTag("server-trackers-panel"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("server-trackers-panel").assertIsDisplayed()
    }

    @Test fun trackerPanelFollowsFocusWithoutSelectingTheServer() {
        val prefs = AppPreferences(context)
        val other = JacRedServerProfile("$url/other", "other-key")
        prefs.saveJacRedServers(prefs.getJacRedServers() + other)
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("• rutracker", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("delete-server:${other.url}").performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("• rutor", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("• rutracker", substring = false).assertDoesNotExist()
        assertEquals(url, AppPreferences(context).ruTrackerInteraction.jacRedUrl)
        assertTrue(requests.filter { it.contains("/other/api/v1.0/trackers") }.all { it.contains("X-Api-Key: other-key") && !it.contains(key) })
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("server-trackers-panel").assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag("delete-server:${other.url}").assertIsFocused()
        trackerCatalogSupported = false
        compose.onNodeWithText("Проверить доступность", substring = false).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Этот сервер не предоставляет список трекеров.", substring = false).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun missingTrackerDiscoveryDoesNotMarkTheSearchApiUnavailable() {
        trackerCatalogSupported = false
        compose.onNodeWithTag("main-settings").performClick()
        openServerList()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Этот сервер не предоставляет список трекеров.", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("• rutracker", substring = false).assertDoesNotExist()
        assertEquals(url, AppPreferences(context).ruTrackerInteraction.jacRedUrl)
        compose.onNodeWithText("Закрыть", substring = false).performClick()
        compose.onNodeWithText("Готово", substring = false).performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("site-status").assertTextEquals("Доступен") }.isSuccess
        }
    }

    @Test fun jacRedMetadataFiltersWorkAndRemoteMovesToDoneWithoutResettingThem() {
        awaitHome("Доступен")
        compose.onNodeWithTag("search-input").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("search-input").performTextReplacement("JacRed fixture")
        compose.onNodeWithTag("search-input").performImeAction()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("JacRed fixture 1080p", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Фильтры", substring = false).performClick()
        compose.onNodeWithTag("filter-YEAR:2010").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            .assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("filter-FORMAT:sdr").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            .assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("filter-FORMAT:sdr").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("filter-FORMAT:sdr").assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Готово", substring = false).assertIsFocused()
        compose.onNodeWithTag("filter-YEAR:2010").assertIsSelected()
        compose.onNodeWithText("Готово", substring = false).performClick()
        compose.onNodeWithText("JacRed fixture 1080p", substring = true).assertIsDisplayed()
    }

    @Test fun retryIsInTheServerListAndUpdatesItsAvailability() {
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNodeWithText("Проверить JacRed", substring = false).assertDoesNotExist()
        openServerList()
        val server = hasText("✓ $url") and hasClickAction()
        compose.waitUntil(10_000) {
            compose.onAllNodes(server and hasText("Доступен ·", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        holdCheck = true
        compose.onNodeWithText("Проверить доступность", substring = false).performClick()
        compose.waitUntil(5_000) { checkStarted.count == 0L }
        compose.onNode(server).assertTextContains("Проверяем…")
        releaseCheck.countDown()
        compose.waitUntil(10_000) {
            compose.onAllNodes(server and hasText("Доступен ·", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun ruTrackerSessionEditorReturnsToRuTrackerSettingsWhileJacRedStaysActive() {
        awaitHome("Доступен")
        val query = compose.onNodeWithTag("search-input")
        compose.waitUntil(15_000) { runCatching { query.assertIsFocused() }.isSuccess }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("search-input") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        query.performTextReplacement("Тестовый запрос")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        query.assertTextContains("Тестовый запрос")

        val sourcePicker = compose.onNodeWithTag("settings-source-picker")
        compose.onNodeWithTag("main-settings").performClick()
        sourcePicker.assertTextContains("JacRed", substring = true).performClick()
        compose.onNode(hasText("RuTracker") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()

        val cookies = compose.onNodeWithText("Cookies и User-Agent")
        cookies.performScrollTo().performClick()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        cookies.assertIsDisplayed().assertIsFocused()
        sourcePicker.assertTextContains("RuTracker", substring = true)

        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("search-source-selector").assertTextEquals("Источник поиска: JacRed")
        query.assertTextContains("Тестовый запрос")
        assertEquals(SourceSearchMode.JACRED, AppPreferences(context).selectedSource)
    }

    @Test fun modeSpecificSettingsReturnWithTheirValuesAndJacRedHelpIsAvailable() {
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNodeWithText("Серверы JacRed", substring = false).assertIsDisplayed()
        val torrServer = compose.onNodeWithText("TorrServer")
        torrServer.assertIsDisplayed().performClick()
        compose.onNodeWithText("Адрес сервера").assertIsDisplayed()
        compose.onNodeWithText("Подтверждать выход из плеера").assertDoesNotExist()
        compose.onNodeWithText("Источник поиска").performClick()
        compose.onNodeWithText("API-ключ JacRed", substring = false).assertDoesNotExist()
        compose.onNodeWithText(key, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Домен RuTracker").assertDoesNotExist()
        compose.onNodeWithText("Курсор").assertDoesNotExist()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("search-source-selector").performClick()
        compose.onNodeWithTag("search-source-HD_REZKA").performClick()
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNodeWithText("Домены HDRezka").assertIsDisplayed()
        compose.onNodeWithText("Серверы JacRed").assertDoesNotExist()
        torrServer.assertDoesNotExist()
        compose.onNodeWithText("Адрес сервера").assertDoesNotExist()
        compose.onNodeWithText("Подтверждать выход из плеера").assertDoesNotExist()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("search-source-selector").performClick()
        compose.onNodeWithTag("search-source-HTML").performClick()
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNodeWithText("Домен RuTracker").assertIsDisplayed()
        compose.onNodeWithText("Серверы JacRed").assertDoesNotExist()
        torrServer.assertIsDisplayed()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("search-source-selector").performClick()
        compose.onNodeWithTag("search-source-JACRED").performClick()
        compose.onNodeWithTag("main-settings").performClick()
        compose.onNodeWithText("Серверы JacRed").assertIsDisplayed()
        compose.onNodeWithText("Глубина поиска").assertDoesNotExist()
        compose.onNodeWithText(url, substring = true).assertExists()
        assertEquals(key, AppPreferences(context).ruTrackerInteraction.jacRedApiKey)
        compose.onNodeWithText("Поиск и история").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Глубина поиска").assertDoesNotExist()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("main-help").performClick()
        compose.onNode(hasText("JacRed") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Выберите JacRed в строке", substring = true).assertIsDisplayed()
    }

    @Test fun magnetAndSourceSurviveFavoriteReloadWithoutATorrentDownloadUrl() = runBlocking {
        val item = JacRedClient(url, key).search("fixture").single().copy(searchQuery = "fixture")
        val preferences = AppPreferences(context)
        val legacy = TorrentItem(title = "RuTracker history fixture", url = "https://rutracker.org/forum/viewtopic.php?t=${System.nanoTime()}")
        try {
            preferences.setTorrentFavoriteAsync(item, true)
            preferences.setTorrentFavoriteAsync(legacy, true)
            val reloaded = AppPreferences(context)
            val entries = reloaded.getTorrentLibraryAsync()
            val saved = entries.single { it.id == TorrentHistoryStore.itemKey(item) }.item
            assertEquals(TorrentSource.JACRED, saved.source)
            assertEquals(if (preferences.getSearchSettingsAsync().historyEnabled) "fixture" else "", saved.searchQuery)
            assertEquals(magnet, saved.magnetUrl)
            assertEquals("kinozal", saved.tracker)
            assertEquals(2010, saved.releaseYear)
            assertEquals("sdr", saved.videoFormat)
            assertTrue(entries.any { it.item.url == legacy.url })
            assertEquals(magnet, (reloaded.getSavedTorrentAsync(saved) as SavedTorrent.Magnet).value)
        } finally {
            preferences.removeTorrentAsync(item)
            preferences.removeTorrentAsync(legacy)
        }
    }
}
