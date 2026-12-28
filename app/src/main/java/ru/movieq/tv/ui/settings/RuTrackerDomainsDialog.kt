package ru.movieq.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.settings.RuTrackerDomains
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus.Kind
import ru.movieq.tv.ui.state.AuthUiState

@Composable
internal fun RuTrackerDomainsDialog(
    current: RuTrackerSite, saved: List<String>, hidden: Set<String>,
    onSave: suspend (String) -> Unit, onDelete: suspend (String) -> Boolean,
    onSelect: (RuTrackerSite) -> Unit, onDismiss: () -> Unit,
    check: suspend (RuTrackerSite) -> RuTrackerDomainStatus,
    auth: AuthUiState,
    onRetryCurrent: () -> Unit,
    onAdded: (RuTrackerSite) -> Unit = onSelect,
    onChallenge: (RuTrackerSite) -> Unit
) {
    val addresses = remember(saved, hidden, current) { RuTrackerDomains.choices(saved, current.host, hidden) }
    val ui = remember { AddressSourceUi(ru.movieq.tv.data.settings.SourceSearchMode.HTML,
        title = "Домены RuTracker", addLabel = "Добавить домен", deleteLabel = "Удалить домен",
        editorDescription = "Введите домен, например rutracker.net.",
        detailsTitle = "Доступ к RuTracker",
        details = "Проверка использует текущую сессию этого домена. Страница входа означает, что сайт доступен.",
        tagPrefix = "domain", normalize = RuTrackerDomains::normalize,
        deleteActiveDescription = { replacement -> if (replacement != null) "Сейчас выбран этот домен. После удаления будет выбран $replacement."
            else "Сначала добавьте другой домен: текущий адрес нужен для работы приложения." },
        deleteNote = "Сохранённые данные входа этого домена останутся на устройстве.",
        invalidMessage = "Введите корректный домен без пути, порта и данных входа"
    ) }
    AddressSourcesDialog(ui, addresses, current.host, onSave, onDelete,
        onSelect = { onSelect(requireNotNull(RuTrackerSite.fromInput(it))) }, onDismiss = onDismiss,
        check = { check(requireNotNull(RuTrackerSite.fromInput(it))) },
        onAdded = { onAdded(requireNotNull(RuTrackerSite.fromInput(it))) },
        onOpenSite = { onChallenge(requireNotNull(RuTrackerSite.fromInput(it))) },
        currentStatus = auth.toDomainStatus(),
        onRetryCurrent = onRetryCurrent)
}

private fun AuthUiState.toDomainStatus(): RuTrackerDomainStatus = when {
    ruTrackerSiteChecking -> RuTrackerDomainStatus(Kind.CHECKING, "Проверяем…")
    ruTrackerChallengeRequired -> RuTrackerDomainStatus(Kind.CHALLENGE, "Cloudflare · требуется проверка")
    ruTrackerLoginRequired -> RuTrackerDomainStatus(Kind.AVAILABLE, "Доступен · требуется вход")
    ruTrackerSiteAvailable == true -> RuTrackerDomainStatus(Kind.AVAILABLE, "Доступен")
    ruTrackerSiteAvailable == false || ruTrackerSiteProblem != null ->
        RuTrackerDomainStatus(Kind.UNAVAILABLE, ruTrackerSiteProblem ?: "Недоступен")
    else -> RuTrackerDomainStatus(Kind.WAITING, "Статус неизвестен")
}
