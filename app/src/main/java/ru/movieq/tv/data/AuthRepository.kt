package ru.movieq.tv.data

class AuthRepository(private val sessionRepository: SessionRepository) {
    suspend fun restoreSessionAsync(): SessionRepository.SessionData = sessionRepository.restoreExistingSessionAsync()

    suspend fun saveAuthSettingsAsync(cookies: String?, userAgent: String?): SessionRepository.SessionData =
        sessionRepository.saveAuthSettingsAsync(cookies, userAgent)

    suspend fun syncAuthSettingsFromCookieManagerAsync(userAgent: String?): SessionRepository.SessionData =
        sessionRepository.syncAuthSettingsFromCookieManagerAsync(userAgent)

    suspend fun clearAuthSettingsAsync(): SessionRepository.SessionData {
        sessionRepository.clearAuthSettingsAsync()
        return SessionRepository.SessionData(userAgent = System.getProperty("http.agent").orEmpty())
    }

    fun getCurrentCookies(): String = sessionRepository.getCurrentCookies()
}
