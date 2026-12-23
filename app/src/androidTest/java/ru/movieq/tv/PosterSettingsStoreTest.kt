package ru.movieq.tv

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.data.poster.PosterSettingsStore
import java.util.UUID

class PosterSettingsStoreTest {
    @Test fun bundledDefaultCanBeOverriddenAndExplicitlyDeletedAcrossRestart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "poster-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            prefs.edit().putString("kinopoisk", "").commit() // upgrade from an unconfigured previous build
            PosterSettingsStore(context, scope, name, "bundled-fixture").update {
                assertEquals("bundled-fixture", it.kinopoiskKey)
                it.copy(kinopoiskKey = "personal-fixture")
            }
            PosterSettingsStore(context, scope, name, "bundled-fixture").update {
                assertEquals("personal-fixture", it.kinopoiskKey)
                it.copy(kinopoiskKey = "")
            }
            PosterSettingsStore(context, scope, name, "bundled-fixture").update {
                assertEquals("", it.kinopoiskKey)
                it
            }
        } finally { scope.cancel(); prefs.edit().clear().commit() }
    }

    @Test fun encryptedCredentialsSurviveRestartAndProviderChangesAndCanBeDeleted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "poster-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PosterSettingsStore(context, scope, name)
            store.update { it.copy(provider = PosterProvider.TMDB, tmdbToken = "tmdb-personal-test", kinopoiskKey = "kp-personal-test") }
            assertFalse(prefs.getString("tmdb", "")!!.contains("tmdb-personal-test"))
            assertFalse(prefs.getString("kinopoisk", "")!!.contains("kp-personal-test"))
            val restored = PosterSettingsStore(context, scope, name)
            restored.update { it.copy(provider = PosterProvider.KINOPOISK, enabled = false) }
            assertEquals("tmdb-personal-test", restored.state.value.tmdbToken)
            assertEquals("kp-personal-test", restored.state.value.kinopoiskKey)
            assertEquals(PosterProvider.KINOPOISK, restored.state.value.provider)
            val disabled = PosterSettingsStore(context, scope, name)
            disabled.update {
                assertFalse(it.isEnabled)
                assertEquals(PosterProvider.KINOPOISK, it.provider)
                assertEquals("kp-personal-test", it.kinopoiskKey)
                it.copy(enabled = true, tmdbToken = "", kinopoiskKey = "")
            }
            assertTrue(disabled.state.value.isEnabled)
            assertEquals(PosterProvider.KINOPOISK, disabled.state.value.provider)
            assertEquals("", prefs.getString("tmdb", null))
            assertEquals("", prefs.getString("kinopoisk", null))
        } finally { scope.cancel(); prefs.edit().clear().commit() }
    }

    @Test fun freshInstallAndLegacyUnconfiguredSettingsUseCinemetaButOffRemainsOff() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "poster-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            for (legacy in listOf(null, "TMDB", "OFF")) {
                prefs.edit().clear().apply { if (legacy != null) putString("provider", legacy) }.commit()
                PosterSettingsStore(context, scope, name).update {
                    assertEquals(PosterProvider.CINEMETA, it.provider)
                    assertEquals(legacy != "OFF", it.isEnabled)
                    it
                }
            }
            // Explicitly selecting TMDB without a key in the new UI must survive restart.
            PosterSettingsStore(context, scope, name).update { it.copy(provider = PosterProvider.TMDB, enabled = true) }
            PosterSettingsStore(context, scope, name).update { assertEquals(PosterProvider.TMDB, it.provider); it }
        } finally { scope.cancel(); prefs.edit().clear().commit() }
    }

    @Test fun corruptedEncryptedKeyShowsRecoveryMessageAndCanBeReplaced() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "poster-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            prefs.edit().putString("tmdb", "broken").commit()
            val store = PosterSettingsStore(context, scope, name)
            // update joins initialization before transforming the current state.
            store.update { current ->
                assertEquals("", current.tmdbToken)
                assertNotNull(store.problem.value)
                current.copy(tmdbToken = "replacement")
            }
            assertEquals("replacement", store.state.value.tmdbToken)
            assertNull(store.problem.value)
        } finally { scope.cancel(); prefs.edit().clear().commit() }
    }
}
