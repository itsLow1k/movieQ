package ru.movieq.tv.data.source.hdrezka

import android.content.Context
import org.json.JSONObject
import ru.movieq.tv.data.security.CredentialCipher
import ru.movieq.tv.data.settings.SearchSourcePreferences

internal data class HdRezkaCredentials(val login: String = "", val password: String = "")

internal class HdRezkaCredentialsStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("hdrezka_credentials", Context.MODE_PRIVATE)
    private val sourcePreferences = SearchSourcePreferences(context)
    private val cipher = CredentialCipher("rutorrent.hdrezka.credentials.v1")

    fun load(): HdRezkaCredentials = synchronized(lock) {
        val shared = preferences.getString(SHARED_KEY, null)
        val saved = shared ?: legacyEntry() ?: return@synchronized HdRezkaCredentials()
        val json = JSONObject(cipher.decrypt(saved))
        if (shared == null) {
            check(preferences.edit().putString(SHARED_KEY, saved).commit()) { "Не удалось перенести данные входа" }
        }
        HdRezkaCredentials(json.optString("login"), json.optString("password"))
    }

    fun save(credentials: HdRezkaCredentials) = synchronized(lock) {
        val editor = preferences.edit().clear()
        if (credentials.login.isNotBlank() || credentials.password.isNotEmpty()) {
            val json = JSONObject().put("login", credentials.login.trim()).put("password", credentials.password)
            editor.putString(SHARED_KEY, cipher.encrypt(json.toString()))
        }
        check(editor.commit()) { "Не удалось сохранить данные входа" }
    }

    private fun legacyEntry(): String? {
        preferences.getString(sourcePreferences.hdRezkaOrigin, null)?.let { return it }
        return preferences.all.entries.sortedBy { it.key }.firstNotNullOfOrNull { (key, value) ->
            (value as? String)?.takeIf { HdRezkaSite.origin(key)?.toString() == key }
        }
    }

    private companion object {
        const val SHARED_KEY = "shared_credentials"
        val lock = Any()
    }
}
