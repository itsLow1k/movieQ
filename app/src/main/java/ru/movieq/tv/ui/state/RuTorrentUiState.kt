package ru.movieq.tv.ui.state

import ru.movieq.tv.config.AppConfig
import ru.movieq.tv.data.TorrentLibraryEntry
import ru.movieq.tv.data.LibraryFolder
import ru.movieq.tv.data.settings.SearchSettings
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.settings.TorrServerSettings
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy
import ru.movieq.tv.domain.model.TorrentItem

data class AuthUiState(
    val source: SourceSearchMode = SourceSearchMode.HTML,
    val cookies: String = "",
    val userAgent: String = System.getProperty("http.agent").orEmpty(),
    val authenticated: Boolean = false,
    val ruTrackerSiteChecking: Boolean = false,
    val ruTrackerSiteAvailable: Boolean? = null,
    val ruTrackerSiteProblem: String? = null
) {
    val hdRezkaMode: Boolean get() = source == SourceSearchMode.HD_REZKA
    val apiMode: Boolean get() = source == SourceSearchMode.JACRED
    val rutorMode: Boolean get() = source == SourceSearchMode.RUTOR
    val ruTrackerChallengeRequired: Boolean
        get() = source == SourceSearchMode.HTML && ruTrackerSiteProblem == RuTrackerAvailabilityPolicy.CLOUDFLARE

    val ruTrackerLoginRequired: Boolean
        get() = source == SourceSearchMode.HTML && ruTrackerSiteProblem == RuTrackerAvailabilityPolicy.LOGIN_REQUIRED

    val hdRezkaLoginRequired: Boolean
        get() = hdRezkaMode && ruTrackerSiteProblem == HdRezkaSite.LOGIN_REQUIRED

    val ruTrackerLoggedIn: Boolean
        get() = source == SourceSearchMode.HTML && authenticated && !ruTrackerLoginRequired

    val ruTrackerReady: Boolean
        get() = apiMode || rutorMode || (hdRezkaMode && !hdRezkaLoginRequired) || ruTrackerLoggedIn

    val ruTrackerSearchAvailable: Boolean
        get() = !ruTrackerSiteChecking && when (source) {
            SourceSearchMode.HTML -> ruTrackerLoggedIn && if (ruTrackerChallengeRequired) {
                RuTrackerPagePolicy.hasSessionCookies(cookies)
            } else ruTrackerSiteAvailable == true && ruTrackerSiteProblem == null
            SourceSearchMode.JACRED, SourceSearchMode.RUTOR -> ruTrackerSiteAvailable == true
            SourceSearchMode.HD_REZKA -> ruTrackerSiteAvailable == true && !hdRezkaLoginRequired
        }

    val ruTrackerSiteStatus: String
        get() = if (hdRezkaMode) when {
            ruTrackerSiteChecking -> "Проверка HDRezka…"
            ruTrackerSiteAvailable == true && ruTrackerSiteProblem != null ->
                "HDRezka доступен · ${ruTrackerSiteProblem.replaceFirstChar { it.lowercase() }}"
            ruTrackerSiteAvailable == true -> "HDRezka доступен"
            ruTrackerSiteAvailable == false -> "HDRezka недоступен · ${ruTrackerSiteProblem ?: "нет доступа"}"
            else -> "HDRezka: статус неизвестен"
        } else if (rutorMode) when {
            ruTrackerSiteChecking -> "Проверка Rutor…"
            ruTrackerSiteAvailable == true -> "Rutor: поиск доступен"
            ruTrackerSiteAvailable == false -> ruTrackerSiteProblem ?: "Rutor: поиск недоступен"
            else -> "Rutor: статус неизвестен"
        } else if (apiMode) when {
            ruTrackerSiteChecking -> "JacRed: проверка API поиска…"
            ruTrackerSiteAvailable == true -> "JacRed: API поиска доступен"
            ruTrackerSiteAvailable == false -> "JacRed: ${ruTrackerSiteProblem?.removePrefix("JacRed: ") ?: "Поиск недоступен"}"
            else -> "JacRed: статус неизвестен"
        } else when {
            ruTrackerSiteChecking -> "Проверка RuTracker…"
            ruTrackerSiteAvailable == true -> "RuTracker доступен"
            ruTrackerSiteAvailable == false -> listOfNotNull("RuTracker недоступен", ruTrackerSiteProblem)
                .joinToString(" · ")
            ruTrackerSiteProblem != null -> "Не удалось проверить RuTracker · $ruTrackerSiteProblem"
            else -> "RuTracker: статус неизвестен"
        }
}

data class SearchUiState(
    val query: String = "",
    val history: List<String> = emptyList(),
    val results: List<TorrentItem> = emptyList(),
    val inProgress: Boolean = false,
    val status: String? = null,
    val mainContentFocusBlocked: Boolean = false,
    val canResumeResults: Boolean = false,
    val library: List<TorrentLibraryEntry> = emptyList(),
    val libraryLoading: Boolean = false,
    val libraryFolders: List<LibraryFolder> = emptyList()
)

data class TorrServerUiState(
    val url: String = AppConfig.DEFAULT_TORR_SERVER_URL,
    val testingConnection: Boolean = false,
    val available: Boolean? = null,
    val addingTorrent: Boolean = false,
    val currentTorrentTitle: String? = null,
    val localServerNotResponding: Boolean = false
)

data class SettingsUiState(
    val search: SearchSettings = SearchSettings(),
    val torrServer: TorrServerSettings = TorrServerSettings()
)
