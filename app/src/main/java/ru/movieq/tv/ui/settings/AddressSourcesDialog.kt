package ru.movieq.tv.ui.settings

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus.Kind
import ru.movieq.tv.ui.common.TvActionButton
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout

internal data class AddressSourceUi(
    val source: ru.movieq.tv.data.settings.SourceSearchMode,
    val title: String,
    val addLabel: String,
    val deleteLabel: String,
    val editorDescription: String,
    val detailsTitle: String,
    val details: String,
    val tagPrefix: String,
    val normalize: (String) -> String?,
    val deleteActiveDescription: (String?) -> String,
    val deleteNote: String? = null,
    val invalidMessage: String = "Введите корректный адрес без логина и пароля"
)

/** Shared list/editor/confirmation flow for sources without per-server secret fields. */
@Composable
internal fun AddressSourcesDialog(
    ui: AddressSourceUi, addresses: List<String>, current: String,
    onSave: suspend (String) -> Unit, onDelete: suspend (String) -> Boolean,
    onSelect: (String) -> Unit, onDismiss: () -> Unit,
    check: suspend (String) -> RuTrackerDomainStatus,
    onAdded: (String) -> Unit = onSelect,
    currentStatus: RuTrackerDomainStatus? = null,
    onRetryCurrent: () -> Unit = {},
    onOpenSite: ((String) -> Unit)? = null,
    checkRevision: Int = 0
) {
    var revision by remember { mutableIntStateOf(0) }
    var statuses by remember { mutableStateOf<Map<String, RuTrackerDomainStatus>>(emptyMap()) }
    var initialAddress by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    var pendingSelection by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var restoreAddress by remember { mutableStateOf<String?>(null) }
    var restoreDelete by remember { mutableStateOf<String?>(null) }
    var restoreAdd by remember { mutableStateOf(false) }
    var focusRevision by remember { mutableIntStateOf(0) }
    var focusedAddress by remember { mutableStateOf(addresses.firstOrNull()) }
    val rows = remember(addresses) { addresses.associateWith { FocusRequester() } }
    val deletes = remember(addresses) { addresses.associateWith { FocusRequester() } }
    val addFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val focused = focusedAddress?.takeIf { it in addresses } ?: addresses.firstOrNull()
    val addressesToCheck = if (currentStatus == null) addresses else addresses - current
    val displayedStatuses = if (currentStatus == null) statuses else statuses + (current to currentStatus)

    LaunchedEffect(addressesToCheck, revision, checkRevision) {
        statuses = addressesToCheck.associateWith { RuTrackerDomainStatus(Kind.WAITING, "Ожидает проверки") }
        val permits = Semaphore(3)
        coroutineScope {
            addressesToCheck.map { address -> async {
                permits.withPermit {
                    statuses = statuses + (address to RuTrackerDomainStatus(Kind.CHECKING, "Проверяем…"))
                    val start = SystemClock.elapsedRealtime()
                    val status = try {
                        withTimeoutOrNull(10_000) { check(address) } ?: RuTrackerDomainStatus(Kind.UNAVAILABLE, "Нет ответа за 10 с")
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { RuTrackerDomainStatus(Kind.UNAVAILABLE, "Не удалось проверить адрес") }
                    statuses = statuses + (address to if (status.kind == Kind.AVAILABLE)
                        status.copy(label = "${status.label} · ${SystemClock.elapsedRealtime() - start} мс") else status)
                }
            } }.awaitAll()
        }
    }
    LaunchedEffect(pendingSelection) {
        val address = pendingSelection ?: return@LaunchedEffect
        saving = true
        try {
            onSave(address)
            if (adding && address == current) {
                adding = false
                focusedAddress = address
                restoreAddress = address
                restoreAdd = false
                restoreDelete = null
                revision++
            } else {
                if (adding) onAdded(address) else onSelect(address)
                onDismiss()
            }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Не удалось сохранить адрес" }
        finally { pendingSelection = null; saving = false }
    }
    LaunchedEffect(pendingDelete) {
        val address = pendingDelete ?: return@LaunchedEffect
        saving = true
        try {
            val remaining = addresses.filterNot { it == address }
            restoreAddress = remaining.getOrNull(addresses.indexOf(address).coerceAtLeast(0)) ?: remaining.lastOrNull()
            restoreDelete = address
            restoreAdd = false
            if (onDelete(address)) onDismiss()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Не удалось удалить адрес" }
        finally { pendingDelete = null; confirmingDelete = null; saving = false }
    }

    SourceManagerWindow(ui.title, onDismiss = { if (!saving) onDismiss() }) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(TvLayout.columnGap)) {
            Column(Modifier.weight(1.5f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (addresses.isEmpty()) {
                    SourceDialogLabel("Адресов пока нет", 20)
                    SourceDialogLabel("Добавьте адрес, чтобы начать поиск.", 17)
                }
                addresses.forEach { address ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val status = displayedStatuses[address]
                        SourceAddressRow(address, address == current, status?.label ?: "Ожидает проверки", Color(when (status?.kind) {
                            Kind.AVAILABLE -> AppColors.SUCCESS
                            Kind.UNAVAILABLE -> AppColors.ERROR
                            else -> AppColors.TEXT_SECONDARY
                        }), Modifier.weight(1f).focusRequester(rows.getValue(address)).testTag("${ui.tagPrefix}:$address")
                            .focusProperties { right = deletes.getValue(address) }, onFocus = { focusedAddress = address }) {
                            if (!saving) { error = null; pendingSelection = address }
                        }
                        TvActionButton("Удалить", Modifier.width(88.dp).height(56.dp).focusRequester(deletes.getValue(address))
                            .onFocusChanged { if (it.isFocused) focusedAddress = address }
                            .focusProperties { left = rows.getValue(address); right = panelFocus }.testTag("delete-${ui.tagPrefix}:$address")
                            .semantics { contentDescription = "${ui.deleteLabel} $address" }) {
                            if (!saving) { error = null; confirmingDelete = address }
                        }
                    }
                }
            }
            val openSite = if (onOpenSite != null && focused != null) {
                { if (!saving) onOpenSite(focused) }
            } else null
            val challenge = focused != null && displayedStatuses[focused]?.kind == Kind.CHALLENGE
            SourceDetailsPanel(ui.detailsTitle, focused.orEmpty(), Modifier.weight(1f).fillMaxHeight().focusRequester(panelFocus)
                .focusProperties { left = deletes[focused] ?: addFocus }.testTag("source-details-panel"),
                onOpenSite = openSite,
                openSiteLabel = if (challenge) "Пройти проверку на сайте" else "Открыть сайт",
                openSiteHint = if (challenge) "Чтобы пройти проверку, выделите это поле и нажмите OK."
                    else "Открыть сайт — нажмите OK") {
                focused?.let { SourceDialogLabel(displayedStatuses[it]?.label ?: "Проверяем…", 16) }
                SourceDialogLabel(ui.details, 16, maxLines = Int.MAX_VALUE)
            }
        }
        error?.let { SourceDialogLabel(it, 14) }
        if (saving) SourceDialogLabel("Сохраняем…", 14)
        SourceManagerActions(ui.addLabel, addFocus, ui.source,
            onAdd = { if (!saving) { error = null; initialAddress = it; adding = true } },
            onRetry = {
                if (!saving) {
                    onRetryCurrent()
                    revision++
                }
            }, onClose = { if (!saving) onDismiss() })
        if (!adding && confirmingDelete == null && !saving) {
            val target = if (restoreAdd) addFocus else deletes[restoreDelete] ?: rows[restoreAddress] ?: rows[current] ?: addresses.firstOrNull()?.let { rows[it] } ?: addFocus
            SourceDialogFocus(target, focusRevision)
        }
    }
    if (adding) AddressEditor(ui, initialAddress, error, saving, onDismiss = { if (!saving) {
        adding = false; error = null; restoreAdd = true; restoreDelete = null; focusRevision++
    } }) {
        if (!saving) { error = null; pendingSelection = it }
    }
    confirmingDelete?.let { address ->
        SourceDeleteWindow("${ui.deleteLabel}?", address,
            if (address == current) ui.deleteActiveDescription(addresses.firstOrNull { it != address }) else "Адрес будет убран из списка. Его можно добавить снова.",
            ui.deleteNote, saving, ui.deleteLabel, onDismiss = {
                restoreDelete = address; restoreAdd = false; confirmingDelete = null; focusRevision++
            }, onDelete = { pendingDelete = address })
    }
}

@Composable
private fun AddressEditor(ui: AddressSourceUi, initialAddress: String, error: String?, saving: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val text = rememberTextFieldState(initialAddress)
    var validation by remember { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    LaunchedEffect(Unit) { snapshotFlow { text.text.toString() }.collect { validation = null } }
    SourceEditorWindow(ui.addLabel, ui.editorDescription, onDismiss) {
        val keyboard = LocalSoftwareKeyboardController.current
        SourceEditorField("Адрес", text, Modifier.focusRequester(field).testTag("${ui.tagPrefix}-address"), next = save) {
            save.requestFocus()
        }
        (validation ?: error)?.let { SourceDialogLabel(it, 14) }
        SourceEditorActions(if (saving) "Сохраняем…" else "Сохранить и выбрать", save, onSave = {
            if (!saving) {
                val address = ui.normalize(text.text.toString())
                if (address == null) validation = ui.invalidMessage
                else { keyboard?.hide(); onSave(address) }
            }
        }, onCancel = onDismiss)
        SourceDialogFocus(field)
    }
}
