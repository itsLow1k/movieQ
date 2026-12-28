package ru.movieq.tv.data.settings

import android.content.SharedPreferences
import org.json.JSONObject
import ru.movieq.tv.config.JacRedServers
import ru.movieq.tv.data.security.CredentialCipher

/** The selected key and the full URL/key list are authenticated as one record. */
internal class JacRedProfileStore(private val prefs: SharedPreferences) {
    private companion object {
        const val URL = "jacred_url"
        const val KEY = "jacred_api_key"
        const val SERVERS = "jacred_servers"
        const val PROTECTED = "jacred_profiles_v1"
        const val HIDDEN = "jacred_hidden_servers"
        val lock = Any()
        val cipher = CredentialCipher("movieq.jacred.v1")
    }

    val url: String get() = prefs.getString(URL, JacRedServers.DEFAULT_URL).orEmpty()
    fun hidden(): Set<String> = prefs.getStringSet(HIDDEN, emptySet()).orEmpty().toSet()

    private class Snapshot(val url: String, val key: String, val list: List<JacRedServerProfile>) {
        fun profiles(): List<JacRedServerProfile> {
            val active = RuTrackerInteraction.normalizeApiUrl(url)?.let { JacRedServerProfile(it, key).normalized() }
            return (listOfNotNull(active) + list).filter { it.needsSaving }.distinctBy { it.url }
        }
    }

    private fun read(): Snapshot {
        val address = url
        val protected = prefs.getString(PROTECTED, null)
        val legacy = prefs.contains(KEY) || prefs.contains(SERVERS)
        check(!legacy || protected == null) { "Конфликт версий настроек JacRed" }
        val record = protected?.let { JSONObject(cipher.decrypt(it, address)) }
        val key = record?.getString("key") ?: prefs.getString(KEY, "").orEmpty()
        val raw = record?.getString("servers") ?: prefs.getString(SERVERS, "").orEmpty()
        val snapshot = Snapshot(address, key, JacRedServerProfile.decodeStored(raw))
        if (legacy) persist(address, key, raw)
        return snapshot
    }

    private fun persist(address: String, key: String, raw: String, hidden: Set<String>? = null) {
        val editor = prefs.edit().putString(URL, address)
        if (key.isEmpty() && (raw.isEmpty() || raw == "[]")) {
            editor.remove(PROTECTED)
        } else {
            val record = JSONObject().put("key", key).put("servers", raw).toString()
            editor.putString(PROTECTED, cipher.encryptVerified(record, address))
        }
        if (hidden != null) editor.putStringSet(HIDDEN, hidden)
        check(editor.remove(KEY).remove(SERVERS).commit()) { "Не удалось сохранить серверы JacRed" }
    }

    // Only offer recovery for an encrypted record. Never discard an unfinished migration.
    fun canReset(): Boolean = synchronized(lock) {
        prefs.contains(PROTECTED) && !prefs.contains(KEY) && !prefs.contains(SERVERS)
    }

    fun resetUnreadable() = synchronized(lock) {
        check(canReset())
        // A temporary Keystore failure may have cleared since the confirmation appeared.
        try {
            read()
        } catch (_: Exception) {
            check(prefs.edit().remove(PROTECTED).putString(URL, "").commit())
        }
    }

    fun migrate() = synchronized(lock) {
        if (prefs.contains(KEY) || prefs.contains(SERVERS)) read()
    }

    fun interaction(mode: SourceSearchMode): RuTrackerInteraction = synchronized(lock) {
        val current = read()
        RuTrackerInteraction(mode, current.url, current.key)
    }

    fun servers() = synchronized(lock) { read().profiles() }

    fun save(settings: RuTrackerInteraction) = synchronized(lock) {
        require(settings.mode == SourceSearchMode.JACRED)
        val profile = JacRedServerProfile(settings.jacRedUrl, settings.jacRedApiKey).normalized()
        val profiles = JacRedServerProfile.upsert(read().profiles(), profile)
        persist(profile.url, profile.apiKey, JacRedServerProfile.encode(profiles), hidden() - profile.url)
    }

    fun selectChecked(previous: RuTrackerInteraction, profile: JacRedServerProfile): Boolean = synchronized(lock) {
        if (previous.mode != SourceSearchMode.JACRED) return false
        val current = read()
        if (previous.jacRedUrl != current.url || previous.jacRedApiKey != current.key) return false
        val profiles = current.profiles()
        if (profile !in JacRedServerProfile.choices(profiles, previous, hidden())) return false
        persist(profile.url, profile.apiKey, JacRedServerProfile.encode(profiles))
        true
    }

    fun saveServers(profiles: List<JacRedServerProfile>) = synchronized(lock) {
        val current = read()
        persist(current.url, current.key, JacRedServerProfile.encode(profiles))
    }

    fun delete(address: String): Boolean = synchronized(lock) {
        val target = requireNotNull(RuTrackerInteraction.normalizeApiUrl(address))
        val current = read()
        val profiles = current.profiles().filterNot { it.url == target }
        val active = RuTrackerInteraction.normalizeApiUrl(current.url) == target
        val hidden = if (target in JacRedServers.publicUrls) hidden() + target else hidden()
        persist(if (active) "" else current.url, if (active) "" else current.key,
            JacRedServerProfile.encode(profiles), hidden)
        active
    }
}
