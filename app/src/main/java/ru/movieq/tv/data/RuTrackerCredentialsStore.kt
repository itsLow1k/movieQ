package ru.movieq.tv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import ru.movieq.tv.data.security.CredentialCipher

internal class RuTrackerCredentialsStore(private val store: DataStore<Preferences>) {
    private val cipher = CredentialCipher("movieq.rutracker.v1")
    private val fields = setOf("rutracker_cookies", "rutracker_login", "rutracker_password")

    private fun encrypted(key: Preferences.Key<String>) = stringPreferencesKey("secure.v1.${key.name}")

    private fun legacyKeys(prefs: Preferences) = prefs.asMap().keys
        .filter { it.name.substringBefore(':') in fields }
        .map { stringPreferencesKey(it.name) }

    // Recheck the live snapshot inside edit. A concurrent login may already have migrated it.
    suspend fun migrate() {
        if (legacyKeys(store.data.first()).isEmpty()) return
        store.edit { prefs ->
            for (key in legacyKeys(prefs)) {
                val value = checkNotNull(prefs[key])
                val existing = prefs[encrypted(key)]
                if (existing != null) {
                    check(cipher.decrypt(existing, key.name) == value) { "Конфликт данных RuTracker" }
                    prefs.remove(key)
                } else write(prefs, key, value)
            }
        }
    }

    fun read(key: Preferences.Key<String>): Flow<String> = store.data
        .onStart { migrate() }
        .map { it[encrypted(key)] }
        .distinctUntilChanged()
        .map { cipher.decrypt(it.orEmpty(), key.name) }
        .flowOn(Dispatchers.IO)

    fun write(prefs: MutablePreferences, key: Preferences.Key<String>, value: String) {
        if (value.isEmpty()) prefs.remove(encrypted(key))
        else prefs[encrypted(key)] = cipher.encryptVerified(value, key.name)
        prefs.remove(key)
    }
}
