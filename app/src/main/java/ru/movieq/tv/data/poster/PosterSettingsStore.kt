package ru.movieq.tv.data.poster

import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings

import android.annotation.SuppressLint
import android.content.Context
import ru.movieq.tv.BuildConfig
import ru.movieq.tv.data.security.CredentialCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Personal keys are encrypted locally. The optional build default is public in the APK. */
class PosterSettingsStore(context: Context, scope: CoroutineScope, preferencesName: String = "poster_settings",
    private val defaultKinopoiskKey: String = BuildConfig.DEFAULT_KINOPOISK_API_KEY) {
    private val preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val cipher = CredentialCipher("rutorrent.poster.credentials.v1")
    private val mutex = Mutex()
    @Volatile private var kinopoiskOverride = false
    val usesDefaultKinopoiskKey: Boolean get() = !kinopoiskOverride && defaultKinopoiskKey.isNotEmpty()
    // Do not start requests before a saved disabled setting has been read.
    private val mutable = MutableStateFlow(PosterSettings(enabled = false))
    val state = mutable.asStateFlow()
    private val mutableProblem = MutableStateFlow<String?>(null)
    val problem = mutableProblem.asStateFlow()
    private val loaded = scope.launch(Dispatchers.IO) {
        mutex.withLock {
            var provider = PosterProvider.entries.firstOrNull { it.name == preferences.getString("provider", null) } ?: PosterProvider.CINEMETA
            fun read(name: String): String = try { cipher.decrypt(preferences.getString(name, "").orEmpty()) }
                catch (_: Exception) { mutableProblem.value = "Не удалось прочитать ключ. Введите его заново."; "" }
            val tmdb = read("tmdb")
            // Legacy empty settings receive the bundled default. Explicit deletion remains empty.
            kinopoiskOverride = preferences.getBoolean("kp_key_override", preferences.getString("kinopoisk", "").orEmpty().isNotEmpty())
            val kinopoisk = if (kinopoiskOverride) read("kinopoisk") else defaultKinopoiskKey
            val enabled = preferences.getBoolean("enabled", provider != PosterProvider.OFF)
            if (provider == PosterProvider.OFF || (!preferences.contains("enabled") && provider == PosterProvider.TMDB && tmdb.isEmpty())) {
                provider = PosterProvider.CINEMETA
            }
            mutable.value = PosterSettings(provider, tmdb, kinopoisk, enabled)
        }
    }

    @SuppressLint("UseKtx") // commit() result is required: failed writes must not appear saved in the UI.
    suspend fun update(transform: (PosterSettings) -> PosterSettings) {
        loaded.join()
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val next = transform(mutable.value)
                val nextOverride = kinopoiskOverride || next.kinopoiskKey != mutable.value.kinopoiskKey
                require(PosterSettings.validCredential(next.tmdbToken) && PosterSettings.validCredential(next.kinopoiskKey))
                check(preferences.edit().putString("provider", next.provider.name)
                    .putBoolean("enabled", next.enabled)
                    .putString("tmdb", cipher.encrypt(next.tmdbToken))
                    .putBoolean("kp_key_override", nextOverride)
                    .putString("kinopoisk", cipher.encrypt(if (nextOverride) next.kinopoiskKey else "")).commit())
                kinopoiskOverride = nextOverride
                mutable.value = next
                mutableProblem.value = null
            }
        }
    }

}
