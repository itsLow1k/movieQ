package ru.movieq.tv.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import ru.movieq.tv.config.JacRedServers
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.rutor.RutorSite

internal enum class HdRezkaFeature(val key: String, val label: String, val catalogueFilter: String? = null) {
    WATCHING("hdrezka_show_watching", "Сейчас смотрят", "watching"),
    POPULAR("hdrezka_show_popular", "Популярное", "popular"),
    COMMENTS("hdrezka_show_comments", "Комментарии")
}

internal data class HdRezkaContentSettings(val origin: String, val enabled: Set<HdRezkaFeature>)

/** Search addresses, credentials and the last opened tab. */
internal class SearchSourcePreferences(context: Context) {
    private val sitePreferences = context.applicationContext.getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
    val ruTrackerSite = readRuTrackerSite()

    fun readRuTrackerSite(): RuTrackerSite =
        RuTrackerSite.fromInput(sitePreferences.getString("host", null).orEmpty()) ?: RuTrackerSite.DEFAULT

    val selectedSource: SourceSearchMode
        get() = RuTrackerInteraction.readMode(sitePreferences.getString("interaction_mode", null))

    fun saveSelectedSource(source: SourceSearchMode) {
        sitePreferences.edit().putString("interaction_mode", source.name).apply()
    }

    val rutorOrigin: String
        get() = sitePreferences.getString(RUTOR_ORIGIN, null) ?: RutorSite.mirrors.first()

    fun observeRutorOrigin(onChange: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == RUTOR_ORIGIN) onChange()
        }
        sitePreferences.registerOnSharedPreferenceChangeListener(listener)
        return { sitePreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val rutorOrigins: List<String>
        get() = (listOf(rutorOrigin) + sitePreferences.getStringSet("rutor_origins", RutorSite.mirrors.toSet())
            .orEmpty().sorted()).distinct()

    fun selectRutorOrigin(input: String) {
        val address = requireNotNull(RutorSite.origin(input)).toString().trimEnd('/')
        sitePreferences.edit().putString(RUTOR_ORIGIN, address)
            .putStringSet("rutor_origins", (rutorOrigins + address).toSet()).apply()
    }

    fun deleteRutorOrigin(address: String) {
        val remaining = rutorOrigins - address
        require(remaining.isNotEmpty()) { "Сначала добавьте другое зеркало Rutor." }
        val active = rutorOrigin
        sitePreferences.edit().putStringSet("rutor_origins", remaining.toSet())
            .putString(RUTOR_ORIGIN, if (active == address) remaining.first() else active).apply()
    }

    val hdRezkaOrigin: String
        get() = sitePreferences.getString(HDREZKA_ORIGIN, null) ?: HdRezkaSite.DEFAULT_ORIGIN

    fun hdRezkaContentSettings() = HdRezkaContentSettings(
        hdRezkaOrigin,
        HdRezkaFeature.entries.filterTo(mutableSetOf()) { sitePreferences.getBoolean(it.key, true) }
    )

    fun observeHdRezkaContent() = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == HDREZKA_ORIGIN || HdRezkaFeature.entries.any { it.key == key }) {
                trySend(hdRezkaContentSettings())
            }
        }
        sitePreferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(hdRezkaContentSettings())
        awaitClose { sitePreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun saveHdRezkaFeature(feature: HdRezkaFeature, enabled: Boolean) {
        sitePreferences.edit().putBoolean(feature.key, enabled).apply()
    }

    val isHdRezkaOriginManuallySelected: Boolean
        get() = sitePreferences.getBoolean("hdrezka_origin_manual", false)

    private val savedHdRezkaOrigins: Set<String>
        get() = sitePreferences.getStringSet("hdrezka_origins", emptySet()).orEmpty()
    private val hiddenHdRezkaOrigins: Set<String>
        get() = sitePreferences.getStringSet("hdrezka_hidden_origins", emptySet()).orEmpty()
    val hdRezkaOrigins: List<String>
        get() = HdRezkaSite.choices(savedHdRezkaOrigins, hdRezkaOrigin, hiddenHdRezkaOrigins)

    val hideHdRezkaPremiumQualities: Boolean
        get() = sitePreferences.getBoolean("hdrezka_hide_premium_qualities", false)

    fun saveHideHdRezkaPremiumQualities(value: Boolean) {
        sitePreferences.edit().putBoolean("hdrezka_hide_premium_qualities", value).apply()
    }
    val hideHdRezkaPremiumTranslations: Boolean
        get() = sitePreferences.getBoolean("hdrezka_hide_premium_translations", false)

    fun saveHideHdRezkaPremiumTranslations(value: Boolean) {
        sitePreferences.edit().putBoolean("hdrezka_hide_premium_translations", value).apply()
    }


    fun selectHdRezkaOrigin(input: String, manuallySelected: Boolean = true) {
        val origin = requireNotNull(HdRezkaSite.origin(input)).toString()
        sitePreferences.edit()
            .putString(HDREZKA_ORIGIN, origin)
            .putBoolean("hdrezka_origin_manual", manuallySelected)
            .putStringSet("hdrezka_origins", savedHdRezkaOrigins + origin)
            .putStringSet("hdrezka_hidden_origins", hiddenHdRezkaOrigins - origin)
            .apply()
    }

    fun selectCheckedHdRezkaOrigin(previous: String, address: String): Boolean {
        if (isHdRezkaOriginManuallySelected || hdRezkaOrigin != previous || address !in hdRezkaOrigins) return false
        sitePreferences.edit().putString(HDREZKA_ORIGIN, address).apply()
        return true
    }

    fun deleteHdRezkaOrigin(address: String) {
        val remaining = hdRezkaOrigins - address
        require(remaining.isNotEmpty()) { "Сначала добавьте другой домен." }
        val current = hdRezkaOrigin
        val active = current.takeUnless { it == address } ?: remaining.first()
        val hidden = if (address in HdRezkaSite.presetOrigins) hiddenHdRezkaOrigins + address
            else hiddenHdRezkaOrigins
        val editor = sitePreferences.edit()
            .putString(HDREZKA_ORIGIN, active)
            .putStringSet("hdrezka_origins", savedHdRezkaOrigins - address)
            .putStringSet("hdrezka_hidden_origins", hidden)
        if (current == address) editor.remove("hdrezka_origin_manual")
        editor.apply()
    }

    val ruTrackerInteraction: RuTrackerInteraction get() = RuTrackerInteraction(
        selectedSource,
        activeJacRedUrl(),
        sitePreferences.getString("jacred_api_key", "").orEmpty()
    )

    fun saveApiServer(settings: RuTrackerInteraction) {
        val editor = sitePreferences.edit()
        when (settings.mode) {
            SourceSearchMode.JACRED -> {
                val profile = JacRedServerProfile(settings.jacRedUrl, settings.jacRedApiKey).normalized()
                val servers = JacRedServerProfile.upsert(getJacRedServers(), profile)
                editor.putString("jacred_url", profile.url).putString("jacred_api_key", profile.apiKey)
                    .putString("jacred_servers", JacRedServerProfile.encode(servers))
                    .putStringSet("jacred_hidden_servers", getHiddenJacRedServers() - profile.url)
            }
            SourceSearchMode.HTML, SourceSearchMode.HD_REZKA, SourceSearchMode.RUTOR ->
                error("The selected source has no API server")
        }
        check(editor.commit()) { "Не удалось сохранить сервер" }
    }

    fun selectCheckedApiServer(previous: RuTrackerInteraction, profile: JacRedServerProfile): Boolean {
        val current = ruTrackerInteraction
        val editor = sitePreferences.edit()
        when (previous.mode) {
            SourceSearchMode.JACRED -> {
                val saved = getJacRedServers()
                if (previous.jacRedUrl != current.jacRedUrl || previous.jacRedApiKey != current.jacRedApiKey ||
                    profile !in JacRedServerProfile.choices(saved, current, getHiddenJacRedServers())) return false
                editor.putString("jacred_url", profile.url).putString("jacred_api_key", profile.apiKey)
                    .putString("jacred_servers", JacRedServerProfile.encode(saved))
            }
            SourceSearchMode.HTML, SourceSearchMode.HD_REZKA, SourceSearchMode.RUTOR -> return false
        }
        editor.apply()
        return true
    }

    private fun activeJacRedUrl(): String = sitePreferences.getString("jacred_url", JacRedServers.DEFAULT_URL).orEmpty()

    fun getJacRedServers(): List<JacRedServerProfile> {
        val active = runCatching { JacRedServerProfile(activeJacRedUrl(),
            sitePreferences.getString("jacred_api_key", "").orEmpty()).normalized() }.getOrNull()
        return (listOfNotNull(active) + JacRedServerProfile.decode(sitePreferences.getString("jacred_servers", "").orEmpty()))
            .filter { it.needsSaving }.distinctBy { it.url }
    }

    fun saveJacRedServers(profiles: List<JacRedServerProfile>) {
        check(sitePreferences.edit().putString("jacred_servers", JacRedServerProfile.encode(profiles)).commit()) {
            "Не удалось сохранить серверы JacRed"
        }
    }

    fun getHiddenJacRedServers(): Set<String> = sitePreferences.getStringSet("jacred_hidden_servers", emptySet()).orEmpty().toSet()

    /** Deleting the active address clears its credentials without selecting another source. */
    fun deleteJacRedServer(address: String): Boolean {
        val url = requireNotNull(RuTrackerInteraction.normalizeApiUrl(address))
        val profiles = getJacRedServers().filterNot { it.url == url }
        val active = RuTrackerInteraction.normalizeApiUrl(activeJacRedUrl()) == url
        val hidden = getHiddenJacRedServers() + if (url in JacRedServers.publicUrls) setOf(url) else emptySet()
        val editor = sitePreferences.edit().putString("jacred_servers", JacRedServerProfile.encode(profiles))
            .putStringSet("jacred_hidden_servers", hidden)
        if (active) editor.putString("jacred_url", "").putString("jacred_api_key", "")
        check(editor.commit()) { "Не удалось удалить сервер" }
        return active
    }

    fun saveRuTrackerSite(site: RuTrackerSite) {
        sitePreferences.edit().putString("host", site.host).apply()
    }

    fun getRuTrackerDomains(): List<String> =
        (listOf(ruTrackerSite.host) + sitePreferences.getStringSet("rutracker_domains", emptySet()).orEmpty().sorted())
            .mapNotNull(RuTrackerDomains::normalize).distinct()
            .filterNot { it in RuTrackerDomains.examples }

    fun getHiddenRuTrackerDomains(): Set<String> =
        sitePreferences.getStringSet("rutracker_hidden_domains", emptySet()).orEmpty().toSet()

    fun saveRuTrackerDomain(input: String) {
        val host = requireNotNull(RuTrackerDomains.normalize(input)) { "Введите корректный домен сайта" }
        val domains = RuTrackerDomains.upsert(getRuTrackerDomains(), host)
        check(sitePreferences.edit().putStringSet("rutracker_domains", domains.toSet())
            .putStringSet("rutracker_hidden_domains", getHiddenRuTrackerDomains() - host).commit()) { "Не удалось сохранить домен" }
    }

    /** Removing the active address selects the next visible domain; stored login data is retained. */
    fun deleteRuTrackerDomain(input: String): RuTrackerSite? {
        val host = requireNotNull(RuTrackerDomains.normalize(input))
        val choices = RuTrackerDomains.choices(getRuTrackerDomains(), ruTrackerSite.host, getHiddenRuTrackerDomains())
        val replacement = if (host == ruTrackerSite.host) {
            requireNotNull(choices.firstOrNull { it != host }?.let(RuTrackerSite::fromInput)) {
                "Сначала добавьте другой домен: текущий адрес нужен для работы приложения."
            }
        } else null
        val hidden = if (host in RuTrackerDomains.examples) getHiddenRuTrackerDomains() + host
            else getHiddenRuTrackerDomains() - host
        val editor = sitePreferences.edit().putStringSet("rutracker_domains", getRuTrackerDomains().filterNot { it == host }.toSet())
            .putStringSet("rutracker_hidden_domains", hidden)
        if (replacement != null) editor.putString("host", replacement.host)
        check(editor.commit()) { "Не удалось удалить домен" }
        return replacement
    }

    private companion object {
        const val RUTOR_ORIGIN = "rutor_origin"
        const val HDREZKA_ORIGIN = "hdrezka_origin"
    }
}
