package ru.movieq.tv.data

import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.data.settings.TorrServerSettings

class TorrServerSettingsRepository(private val preferences: AppPreferences) {
    suspend fun getSettingsAsync(): TorrServerSettings = preferences.getTorrServerSettingsAsync()

    suspend fun saveSettingsAsync(settings: TorrServerSettings): TorrServerSettings =
        preferences.saveTorrServerSettingsAsync(settings)

    fun normalizeUrl(url: String?): String = TorrServerDefaults.normalizeUrl(url)
}
