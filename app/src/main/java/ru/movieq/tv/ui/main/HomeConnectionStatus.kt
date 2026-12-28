package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.TorrServerUiState
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun HomeConnectionStatus(
    auth: AuthUiState,
    server: TorrServerUiState,
    focus: HomeFocus,
    sourceUpTarget: FocusRequester,
    sourceDownTarget: FocusRequester,
    serverDownTarget: FocusRequester,
    sourceExpanded: Boolean,
    onOpenSource: () -> Unit,
    onDismissSource: () -> Unit,
    onSelectSource: (SourceSearchMode) -> Unit,
    onOpenTorrServe: () -> Unit
) {
    val siteProblem = auth.ruTrackerSiteProblem
    val hdRezkaNeedsBrowser = auth.hdRezkaMode && siteProblem == HdRezkaSite.BROWSER_REQUIRED
    val siteText = when {
        auth.ruTrackerSiteChecking -> "Проверяем…"
        auth.ruTrackerChallengeRequired || hdRezkaNeedsBrowser -> "Нужна проверка"
        auth.ruTrackerLoginRequired || auth.hdRezkaLoginRequired -> "Нужен вход"
        auth.hdRezkaMode && auth.ruTrackerSiteAvailable == true && siteProblem != null ->
            "Доступен · ${siteProblem.replaceFirstChar { it.lowercase() }}"
        auth.hdRezkaMode && auth.ruTrackerSiteAvailable == true -> "Поиск доступен"
        auth.ruTrackerSiteAvailable == true -> "Доступен"
        auth.ruTrackerSiteAvailable == false -> "Недоступен"
        siteProblem != null -> "Ошибка проверки"
        else -> "Не проверен"
    }
    val serverText = when {
        server.testingConnection -> "Проверка TorrServer…"
        server.available == true -> "TorrServer доступен"
        server.localServerNotResponding -> "Локальный TorrServer не отвечает"
        server.available == false -> "TorrServer недоступен"
        else -> "TorrServer: статус неизвестен"
    }
    val failed = !auth.hdRezkaMode && server.available == false && !server.testingConnection
    val phone = phonePortrait()
    @Composable fun ServerStatus(modifier: Modifier) {
        if (failed) {
            TvButtonSurface(
                modifier = modifier.height(44.dp).testTag("server-recovery")
                    .focusRequester(focus.serverAppFocusRequester)
                    .onFocusChanged { if (it.isFocused) focus.lastSearch = focus.serverAppFocusRequester }
                    .focusProperties {
                        up = focus.settingsButtonFocusRequester
                        down = serverDownTarget
                        left = focus.sourceSelectorFocusRequester
                        right = serverDownTarget
                    },
                outlined = true,
                actionLabel = "Открыть TorrServe",
                onClick = onOpenTorrServe
            ) { ink, _ ->
                ConnectionDot("server-availability",
                    if (server.localServerNotResponding) AppColors.TEXT_SECONDARY else AppColors.ERROR)
                HomeLabel(serverText, 14, ink, Modifier.testTag("server-availability"), maxLines = 1)
                HomeGlyph(HomeIcon.EXTERNAL, ink, Modifier.size(16.dp))
            }
        } else {
            ConnectionIndicator(serverText, "server-availability", when {
                server.testingConnection -> AppColors.TEXT_SECONDARY
                server.available == true -> AppColors.SUCCESS
                else -> AppColors.TEXT_MUTED
            }, modifier)
        }
    }
    Row(Modifier.fillMaxWidth().height(48.dp).testTag("connection-status"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HomeSourceSelector(auth.source, sourceExpanded,
            Modifier.focusRequester(focus.sourceSelectorFocusRequester)
                .onFocusChanged { if (it.isFocused) focus.lastSearch = focus.sourceSelectorFocusRequester }
                .focusProperties {
                    up = sourceUpTarget
                    down = sourceDownTarget
                    left = FocusRequester.Cancel
                    right = when {
                        failed -> focus.serverAppFocusRequester
                        auth.ruTrackerSiteChecking -> FocusRequester.Cancel
                        else -> sourceDownTarget
                    }
                }, onOpenSource, onDismissSource, onSelectSource)
        ConnectionIndicator(siteText, "site-status", when {
            auth.ruTrackerSiteChecking -> null
            hdRezkaNeedsBrowser -> AppColors.TEXT_MUTED
            auth.ruTrackerSiteAvailable == true -> AppColors.SUCCESS
            auth.ruTrackerSiteAvailable == false || siteProblem != null -> AppColors.ERROR
            else -> AppColors.TEXT_MUTED
        }, Modifier.weight(1f, fill = false))
        if (!phone && !auth.hdRezkaMode) {
            Box(Modifier.width(1.dp).height(18.dp).background(TvScreenColors.divider))
            ServerStatus(Modifier.weight(1f, fill = false))
        }
    }
    if (phone && !auth.hdRezkaMode) ServerStatus(Modifier.fillMaxWidth())
}

@Composable
private fun ConnectionIndicator(text: String, tag: String, indicatorColor: Int?, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        if (indicatorColor != null) ConnectionDot(tag, indicatorColor)
        HomeLabel(text, 14, Color(AppColors.TEXT_SECONDARY), Modifier.testTag(tag), maxLines = 1)
    }
}

@Composable
private fun ConnectionDot(tag: String, indicatorColor: Int) {
    Box(Modifier.size(7.dp).background(Color(indicatorColor), CircleShape).testTag("$tag-dot"))
}
