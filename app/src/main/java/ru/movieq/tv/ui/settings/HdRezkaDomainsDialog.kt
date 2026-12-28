package ru.movieq.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import okhttp3.HttpUrl
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus.Kind
import ru.movieq.tv.ui.state.AuthUiState

@Composable
internal fun HdRezkaDomainsDialog(
    current: String,
    addresses: List<String>,
    auth: AuthUiState,
    onRetryCurrent: () -> Unit,
    onCheckLoginPage: (HttpUrl) -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var preview by remember { mutableStateOf<String?>(null) }
    var sessionRevision by remember { mutableIntStateOf(0) }
    val loginPages = remember { mutableMapOf<String, HttpUrl>() }
    val ui = remember {
        AddressSourceUi(ru.movieq.tv.data.settings.SourceSearchMode.HD_REZKA,
            title = "Домены HDRezka",
            addLabel = "Добавить домен",
            deleteLabel = "Удалить домен",
            editorDescription = "Введите домен HDRezka или адрес HTTPS без пути.",
            detailsTitle = "Доступ к HDRezka",
            details = "Войдите на сайте и нажмите «Готово — проверить вход». Сохранённые логин и пароль общие для всех доменов. Сессия входа сохраняется отдельно для каждого домена.",
            tagPrefix = "hdrezka-domain",
            normalize = { HdRezkaSite.origin(it)?.toString() },
            invalidMessage = "Введите адрес HTTPS без пути и параметров",
            deleteActiveDescription = { next ->
                if (next != null) "После удаления будет выбран $next."
                else "Сначала добавьте другой домен."
            }
        )
    }
    val currentStatus = when {
        auth.ruTrackerSiteChecking -> RuTrackerDomainStatus(Kind.CHECKING, "Проверяем…")
        auth.ruTrackerSiteAvailable == true && auth.ruTrackerSiteProblem != null ->
            RuTrackerDomainStatus(Kind.AVAILABLE, "Доступен · ${auth.ruTrackerSiteProblem!!.replaceFirstChar { it.lowercase() }}")
        auth.ruTrackerSiteAvailable == true -> RuTrackerDomainStatus(Kind.AVAILABLE, "Поиск работает")
        auth.ruTrackerSiteAvailable == false -> RuTrackerDomainStatus(Kind.UNAVAILABLE, auth.ruTrackerSiteProblem ?: "Сайт недоступен")
        else -> RuTrackerDomainStatus(Kind.WAITING, "Ожидает проверки")
    }
    AddressSourcesDialog(
        ui, addresses, current, onSave = {}, onDelete = { address -> onDelete(address); false },
        onSelect, onDismiss,
        currentStatus = currentStatus,
        onRetryCurrent = onRetryCurrent,
        onOpenSite = { preview = it },
        checkRevision = sessionRevision,
        check = { address ->
            val page = loginPages.remove(address)
            val result = (if (page == null) checkHdRezkaDomain(address) else checkHdRezkaAfterLogin(page)).status
            if (result.available == true) RuTrackerDomainStatus(Kind.AVAILABLE,
                result.problem?.let { "Доступен · ${it.replaceFirstChar { char -> char.lowercase() }}" } ?: "Поиск работает")
            else RuTrackerDomainStatus(Kind.UNAVAILABLE, result.problem ?: "Сайт недоступен")
        }
    )
    preview?.let { address -> SourceWebsitePreview(address, addresses, onDismiss = { page ->
        preview = null
        if (page != null && address != current) loginPages[address] = page
        sessionRevision++
        if (address == current) {
            if (page == null) onRetryCurrent() else onCheckLoginPage(page)
        }
    }) }
}
