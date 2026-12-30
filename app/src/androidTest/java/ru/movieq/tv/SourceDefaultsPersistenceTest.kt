package ru.movieq.tv

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import ru.movieq.tv.config.JacRedServers
import ru.movieq.tv.data.settings.JacRedServerProfile
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.TorrentLibraryCodec
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.NetworkEndpoint
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.security.CredentialCipher
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentials
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentialsStore
import java.io.File
import java.util.UUID

class SourceDefaultsPersistenceTest {
    @Test fun concurrentMigrationSurvivesReopeningTheDataStoreFile() = isolated { context, _ ->
        val file = File(context.filesDir, "migration.preferences_pb")
        suspend fun open(block: suspend (DataStore<Preferences>) -> Unit) {
            val job = SupervisorJob()
            try {
                block(PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file })
            } finally {
                job.cancelAndJoin()
            }
        }

        val fields = mapOf(
            "rutracker_login:rutracker.net" to "fixture-disk-login",
            "rutracker_password:rutracker.net" to "fixture-disk-password",
            "rutracker_cookies:rutracker.net" to "bb_session=fixture-disk-cookie",
            "rutracker_password" to "fixture-disk-legacy"
        )
        val unrelated = stringPreferencesKey("other-setting")
        open { store ->
            store.edit { prefs ->
                fields.forEach { (name, value) -> prefs[stringPreferencesKey(name)] = value }
                prefs[unrelated] = "preserve"
            }
        }
        assertTrue(file.readBytes().decodeToString().contains("fixture-disk-"))
        open { store ->
            coroutineScope {
                val login = async(Dispatchers.IO) { AppPreferences(context, store).getRuTrackerLoginAsync() }
                val cookies = async(Dispatchers.IO) { AppPreferences(context, store).getSavedCookiesAsync() }
                assertEquals("fixture-disk-login", login.await())
                assertEquals("bb_session=fixture-disk-cookie", cookies.await())
            }
        }
        assertFalse(file.readBytes().decodeToString().contains("fixture-disk-"))
        open { store ->
            val saved = store.data.first()
            assertEquals("preserve", saved[unrelated])
            fields.keys.forEach { name ->
                assertNull(saved[stringPreferencesKey(name)])
                assertFalse(saved[stringPreferencesKey("secure.v1.$name")].isNullOrEmpty())
            }
            val prefs = AppPreferences(context, store)
            assertEquals("fixture-disk-password", prefs.getRuTrackerPasswordAsync())
            prefs.saveRuTrackerSite(RuTrackerSite.LEGACY)
            assertEquals("fixture-disk-legacy", AppPreferences(context, store).getRuTrackerPasswordAsync())
        }
    }

    @Test fun missingKeyDoesNotGenerateAReplacementDuringRead() {
        val alias = "movieq.test.missing." + UUID.randomUUID()
        val cipher = CredentialCipher(alias)
        val data = android.util.Base64.encodeToString(ByteArray(32), android.util.Base64.NO_WRAP)
        assertTrue(runCatching { cipher.decrypt(data) }.isFailure)
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(store.containsAlias(alias))
    }

    @Test fun legacyCredentialsMigrateAcrossDomainsAndCannotBeSwapped() = isolated { context, store ->
        val prefs = AppPreferences(context, store)
        val password = stringPreferencesKey("rutracker_password:rutracker.net")
        val login = stringPreferencesKey("rutracker_login:rutracker.net")
        val cookie = stringPreferencesKey("rutracker_cookies")
        store.edit {
            it[password] = "test-pass"
            it[login] = "test-user"
            it[cookie] = "bb_session=test-cookie"
        }
        assertEquals("test-pass", prefs.getRuTrackerPasswordAsync())
        assertEquals("test-user", prefs.getRuTrackerLoginAsync())
        val migrated = store.data.value
        for (old in listOf(password, login, cookie)) assertNull(migrated[old])
        assertTrue(migrated.asMap().values.none { it.toString().contains("test-") })
        prefs.saveRuTrackerSite(RuTrackerSite.LEGACY)
        assertEquals("bb_session=test-cookie", AppPreferences(context, store).getSavedCookiesAsync())
        val secured = stringPreferencesKey("secure.v1.${password.name}")
        store.edit { it[secured] = checkNotNull(it[stringPreferencesKey("secure.v1.${login.name}")]) }
        val damaged = store.data.value
        assertTrue(runCatching { prefs.getRuTrackerPasswordAsync() }.isFailure)
        assertEquals(damaged, store.data.value)
        prefs.updateRuTrackerCredentialsAsync(null, "new-pass")
        assertEquals("new-pass", prefs.getRuTrackerPasswordAsync())
        assertEquals("test-user", prefs.getRuTrackerLoginAsync())
    }

    @Test fun conflictingRuTrackerValuesCancelTheEntireMigration() = isolated { context, store ->
        val prefs = AppPreferences(context, store)
        store.edit {
            it[stringPreferencesKey("rutracker_login")] = "keep"
            it[stringPreferencesKey("rutracker_password")] = "original"
            it[stringPreferencesKey("secure.v1.rutracker_password")] = "broken"
        }
        val previous = store.data.value
        assertTrue(runCatching { prefs.getSavedCookiesAsync() }.isFailure)
        assertEquals(previous, store.data.value)
    }

    @Test fun legacyJacRedKeysMigrateTogetherAndStayBoundToTheSelectedUrl() = isolated { context, store ->
        val raw = context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
        val first = JacRedServerProfile("https://example.test/a", "first-secret")
        val second = JacRedServerProfile("https://example.test/b", "second-secret")
        val profiles = listOf(first, second)
        check(raw.edit().putString("jacred_url", first.url).putString("jacred_api_key", first.apiKey)
            .putString("jacred_servers", JacRedServerProfile.encode(profiles)).commit())
        val prefs = AppPreferences(context, store)
        prefs.migrateJacRed()
        assertFalse(raw.contains("jacred_api_key"))
        assertFalse(raw.contains("jacred_servers"))
        assertFalse(raw.all.values.any { it.toString().contains("-secret") })
        assertEquals(profiles, AppPreferences(context, store).getJacRedServers())
        assertEquals(first.apiKey, prefs.ruTrackerInteraction.jacRedApiKey)
        check(raw.edit().putString("jacred_url", second.url).commit())
        val before = raw.all
        assertTrue(runCatching { prefs.ruTrackerInteraction }.isFailure)
        assertTrue(runCatching { prefs.saveJacRedServers(emptyList()) }.isFailure)
        assertEquals(before, raw.all)
        check(raw.edit().putString("jacred_url", first.url).commit())
        prefs.resetUnreadableJacRed()
        assertEquals(profiles, prefs.getJacRedServers())
        check(raw.edit().putString("jacred_profiles_v1", "broken").commit())
        prefs.resetUnreadableJacRed()
        assertEquals("", prefs.jacRedUrl)
        assertTrue(prefs.getJacRedServers().isEmpty())
    }

    @Test fun invalidLegacyListIsNeverReplacedWithAnEmptyList() = isolated { context, store ->
        val raw = context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
        check(raw.edit().putString("jacred_api_key", "keep").putString("jacred_servers", "[null]").commit())
        val before = raw.all
        val prefs = AppPreferences(context, store)
        assertTrue(runCatching { prefs.migrateJacRed() }.isFailure)
        assertFalse(prefs.canResetJacRed())
        assertTrue(runCatching { prefs.resetUnreadableJacRed() }.isFailure)
        assertEquals(before, raw.all)
    }

    @Test fun webViewTunnelFollowsTheConfiguredMirrorAndPort() = isolated { context, _ ->
        val preferences = SearchSourcePreferences(context)
        fun allowed(host: String, port: Int = 443) =
            ExternalNetwork.allowsWebViewTarget(preferences, NetworkEndpoint(host, port))
        assertTrue(allowed("rezka.ag"))
        assertFalse(allowed("rezka.ag.example"))
        assertFalse(allowed("sub.rezka.ag"))
        assertFalse(allowed("mirror.example", 8443))
        preferences.selectHdRezkaOrigin("mirror.example:8443")
        assertTrue(allowed("mirror.example", 8443))
        assertFalse(allowed("mirror.example"))
        preferences.deleteHdRezkaOrigin("https://mirror.example:8443/")
        assertFalse(allowed("mirror.example", 8443))
        assertTrue(allowed(preferences.ruTrackerSite.host))
        assertFalse(allowed(preferences.ruTrackerSite.host, 8443))
    }

    @Test fun hdRezkaFallbackPersistsOnlyWhenTheSelectionAndCandidateAreStillCurrent() = isolated { context, _ ->
        val preferences = SearchSourcePreferences(context)
        val original = preferences.hdRezkaOrigin
        val candidate = "https://hdrezkavktest.org/"
        assertTrue(preferences.selectCheckedHdRezkaOrigin(original, candidate))
        assertEquals(candidate, SearchSourcePreferences(context).hdRezkaOrigin)

        assertFalse(preferences.selectCheckedHdRezkaOrigin(original, "https://rezka.fi/"))
        preferences.deleteHdRezkaOrigin("https://rezka.fi/")
        assertFalse(preferences.selectCheckedHdRezkaOrigin(candidate, "https://rezka.fi/"))
        assertEquals(candidate, preferences.hdRezkaOrigin)

        preferences.selectHdRezkaOrigin(original)
        val restored = SearchSourcePreferences(context)
        assertTrue(restored.isHdRezkaOriginManuallySelected)
        assertFalse(restored.selectCheckedHdRezkaOrigin(original, candidate))
        assertEquals(original, restored.hdRezkaOrigin)
    }

    @Test fun hdRezkaDomainsPersistAndActiveDeletionSelectsAVisibleDomain() = isolated { context, _ ->
        val preferences = SearchSourcePreferences(context)
        val requestedMirror = "https://hdrezkavktest.org/"
        assertTrue(requestedMirror in preferences.hdRezkaOrigins)
        preferences.selectHdRezkaOrigin("mirror.example")
        preferences.selectHdRezkaOrigin(requestedMirror)
        preferences.saveSelectedSource(SourceSearchMode.HD_REZKA)

        val restored = SearchSourcePreferences(context)
        assertEquals(SourceSearchMode.HD_REZKA, restored.selectedSource)
        assertEquals(requestedMirror, restored.hdRezkaOrigin)
        assertEquals(1, restored.hdRezkaOrigins.count { it == requestedMirror })
        assertTrue("https://mirror.example/" in restored.hdRezkaOrigins)
        restored.deleteHdRezkaOrigin(requestedMirror)

        val updated = SearchSourcePreferences(context)
        assertFalse(requestedMirror in updated.hdRezkaOrigins)
        assertFalse(updated.isHdRezkaOriginManuallySelected)
        assertEquals(updated.hdRezkaOrigins.first(), updated.hdRezkaOrigin)
        updated.selectHdRezkaOrigin(requestedMirror)
        assertTrue(requestedMirror in SearchSourcePreferences(context).hdRezkaOrigins)
    }

    @Test fun hdRezkaMigratesCredentialsFromTheActiveDomainAndClearsAllSavedCredentials() = isolated { context, _ ->
        val preferences = SearchSourcePreferences(context)
        val active = "https://rezka.fi/"
        val other = "https://hdrezka.me/"
        preferences.selectHdRezkaOrigin(active)
        val raw = context.getSharedPreferences("hdrezka_credentials", Context.MODE_PRIVATE)
        val cipher = CredentialCipher("rutorrent.hdrezka.credentials.v1")
        val encrypted = cipher.encrypt("""{"login":"active-user","password":"active-password"}""")
        assertTrue(raw.edit().putString(active, encrypted)
            .putString(other, cipher.encrypt("""{"login":"other-user","password":"other-password"}""")).commit())
        val credentials = HdRezkaCredentials("active-user", "active-password")
        assertEquals(credentials, HdRezkaCredentialsStore(context).load())
        assertEquals(encrypted, raw.getString("shared_credentials", null))
        preferences.selectHdRezkaOrigin("new-mirror.example")
        assertEquals(credentials, HdRezkaCredentialsStore(context).load())
        HdRezkaCredentialsStore(context).save(HdRezkaCredentials())
        assertTrue(raw.all.isEmpty())
        assertEquals(HdRezkaCredentials(), HdRezkaCredentialsStore(context).load())
    }

    @Test fun unrecognizedSourceSelectionFallsBackToRuTracker() = isolated { context, store ->
        context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE).edit()
            .putString("interaction_mode", "UNKNOWN").commit()
        assertEquals(SourceSearchMode.HTML, AppPreferences(context, store).selectedSource)
    }
    @Test fun favoritesWithUnknownSourceKeepTheirTopicAndSavedMagnet() {
        val url = RuTrackerSite.DEFAULT.topicUrlPrefix + "123"
        val magnet = "magnet:?xt=urn:btih:" + "A".repeat(40)
        val items = TorrentLibraryCodec.decode(
            """[
                {"title":"Old result","url":"$url","source":"UNKNOWN","magnetUrl":"$magnet"},
                {"title":"HTML result","url":"$url","downloadUrl":"https://rutracker.net/forum/dl.php?t=123","source":"RU_TRACKER"}
            ]""", 2
        )
        assertEquals(listOf(TorrentSource.RU_TRACKER, TorrentSource.RU_TRACKER), items.map { it.source })
        assertEquals(url, items.first().url)
        assertEquals(magnet, items.first().magnetUrl)
    }

    @Test fun domainListHiddenExamplesAndActiveReplacementSurviveRestart() = isolated { context, store ->
        val first = AppPreferences(context, store)
        first.saveRuTrackerDomain(" HTTPS://Mirror.Example/ ")
        first.saveRuTrackerDomain("second.example")
        assertNull(first.deleteRuTrackerDomain("rutracker.org"))
        val restored = AppPreferences(context, store)
        assertTrue("mirror.example" in restored.getRuTrackerDomains())
        assertTrue("rutracker.org" in restored.getHiddenRuTrackerDomains())
        assertFalse("rutracker.org" in ru.movieq.tv.data.settings.RuTrackerDomains.choices(restored.getRuTrackerDomains(), restored.ruTrackerSite.host, restored.getHiddenRuTrackerDomains()))
        restored.saveRuTrackerDomain("rutracker.org")
        assertFalse("rutracker.org" in AppPreferences(context, store).getHiddenRuTrackerDomains())
        restored.saveRuTrackerSite(requireNotNull(RuTrackerSite.fromInput("mirror.example")))
        val selected = AppPreferences(context, store)
        selected.saveAuthSettingsAsync("bb_session=retained", "test")
        selected.saveRuTrackerCredentialsAsync("retained-user", "retained-password")
        val replacement = selected.deleteRuTrackerDomain("mirror.example")
        assertNotNull(replacement)
        val afterDelete = AppPreferences(context, store)
        assertEquals(replacement!!.host, afterDelete.ruTrackerSite.host)
        assertFalse("mirror.example" in afterDelete.getRuTrackerDomains())
        assertEquals("", afterDelete.getSavedCookiesAsync())
        // Deleting an address does not delete or transfer the old domain's login data.
        afterDelete.saveRuTrackerSite(requireNotNull(RuTrackerSite.fromInput("mirror.example")))
        val oldDomain = AppPreferences(context, store)
        assertEquals("bb_session=retained", oldDomain.getSavedCookiesAsync())
        assertEquals("retained-password", oldDomain.getRuTrackerPasswordAsync())
    }

    @Test fun removingLastActiveDomainFailsWithoutChangingPreferences() = isolated { context, store ->
        val preferences = AppPreferences(context, store)
        preferences.deleteRuTrackerDomain("rutracker.org")
        assertTrue(runCatching { preferences.deleteRuTrackerDomain("rutracker.net") }.isFailure)
        val restored = AppPreferences(context, store)
        assertEquals("rutracker.net", restored.ruTrackerSite.host)
        assertFalse("rutracker.net" in restored.getHiddenRuTrackerDomains())
    }

    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private fun isolated(block: suspend (Context, MemoryStore) -> Unit) = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val root = File(base.cacheDir, "source-defaults-$id").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences("$name-$id", mode)
        }
        try { block(context, MemoryStore()) }
        finally {
            context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE).edit().clear().commit()
            context.getSharedPreferences("hdrezka_credentials", Context.MODE_PRIVATE).edit().clear().commit()
            root.deleteRecursively()
        }
    }

    @Test fun freshDefaultsApplyWithoutOverwritingCustomOrExplicitlyRemovedAddresses() = isolated { context, store ->
        val fresh = AppPreferences(context, store)
        assertEquals("rutracker.net", fresh.ruTrackerSite.host)
        assertEquals(JacRedServers.DEFAULT_URL, fresh.ruTrackerInteraction.jacRedUrl)
        fresh.saveRuTrackerSite(requireNotNull(RuTrackerSite.fromInput("mirror.example")))
        fresh.saveApiServer(fresh.ruTrackerInteraction.copy(mode = SourceSearchMode.JACRED, jacRedUrl = "https://own.example", jacRedApiKey = "own-key"))
        val restored = AppPreferences(context, store)
        assertEquals("mirror.example", restored.ruTrackerSite.host)
        assertEquals("https://own.example", restored.ruTrackerInteraction.jacRedUrl)
        assertEquals("own-key", restored.ruTrackerInteraction.jacRedApiKey)
        restored.saveApiServer(restored.ruTrackerInteraction.copy(mode = SourceSearchMode.JACRED).withJacRedServer(JacRedServers.DEFAULT_URL))
        assertTrue(restored.deleteJacRedServer(JacRedServers.DEFAULT_URL))
        assertEquals("", AppPreferences(context, store).ruTrackerInteraction.jacRedUrl)
    }

    @Test fun changingDefaultDoesNotAssignLegacyCredentialsToTheNewDomain() = isolated { context, store ->
        val site = context.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
        site.edit().putString("host", "rutracker.org").commit()
        AppPreferences(context, store).apply {
            saveAuthSettingsAsync("bb_session=legacy", "test")
            saveRuTrackerCredentialsAsync("legacy-user", "legacy-password")
        }
        site.edit().remove("host").commit()
        AppPreferences(context, store).apply {
            assertEquals("rutracker.net", ruTrackerSite.host)
            assertEquals("", getSavedCookiesAsync())
            assertEquals("", getRuTrackerLoginAsync())
            assertEquals("", getRuTrackerPasswordAsync())
            saveAuthSettingsAsync("bb_session=new", "test")
            saveRuTrackerCredentialsAsync("new-user", "new-password")
        }
        site.edit().putString("host", "rutracker.org").commit()
        AppPreferences(context, store).apply {
            assertEquals("bb_session=legacy", getSavedCookiesAsync())
            assertEquals("legacy-user", getRuTrackerLoginAsync())
            assertEquals("legacy-password", getRuTrackerPasswordAsync())
        }
        site.edit().putString("host", "rutracker.net").commit()
        AppPreferences(context, store).apply {
            assertEquals("bb_session=new", getSavedCookiesAsync())
            assertEquals("new-user", getRuTrackerLoginAsync())
            assertEquals("new-password", getRuTrackerPasswordAsync())
        }
    }
}
