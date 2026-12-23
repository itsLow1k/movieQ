package ru.movieq.tv.di

import android.content.Context
import ru.movieq.tv.config.RuTrackerConstants
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.AuthRepository
import ru.movieq.tv.data.SearchRepository
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.TorrServerSettingsRepository
import ru.movieq.tv.data.source.rutracker.RuTrackerParser
import ru.movieq.tv.data.source.rutracker.RuTrackerSearchService
import ru.movieq.tv.data.source.rutracker.RuTrackerSessionManager
import ru.movieq.tv.data.source.rutracker.RuTrackerUrlBuilder
import ru.movieq.tv.data.source.rutracker.RuTrackerTorrentClient
import ru.movieq.tv.data.source.rutor.RutorTorrentFileSource
import ru.movieq.tv.domain.torrserver.TorrServerUseCase
import ru.movieq.tv.domain.search.TorrentSorter

class AppContainer(context: Context) {
    val appPreferences = AppPreferences(context.applicationContext)
    val sessionRepository = SessionRepository(appPreferences)
    val authRepository = AuthRepository(sessionRepository)
    val searchRepository = SearchRepository(appPreferences)
    val torrServerSettingsRepository = TorrServerSettingsRepository(appPreferences)
    val sessionManager = RuTrackerSessionManager(appPreferences)

    val parser = RuTrackerParser(appPreferences.ruTrackerSite)
    val urlBuilder = RuTrackerUrlBuilder(appPreferences.ruTrackerSite)
    val searchService = RuTrackerSearchService(parser)
    val torrentSorter = TorrentSorter()

    fun createPlaybackUseCase(userAgent: () -> String?): TorrServerUseCase {
        val torrentClient = RuTrackerTorrentClient(parser, object : RuTrackerTorrentClient.SessionProvider {
            override fun getCookies(): String = authRepository.getCurrentCookies()

            override fun getUserAgent(): String = userAgent()?.takeIf(String::isNotEmpty)
                ?: System.getProperty(RuTrackerConstants.USER_AGENT_SYSTEM_PROPERTY).orEmpty()
        })
        return TorrServerUseCase(torrentClient, RutorTorrentFileSource())
    }
}
