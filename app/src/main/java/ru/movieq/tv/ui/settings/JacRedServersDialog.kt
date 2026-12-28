package ru.movieq.tv.ui.settings

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.settings.RuTrackerInteraction
import ru.movieq.tv.data.source.jacred.JacRedClient
import ru.movieq.tv.data.source.jacred.JacRedTrackerCatalog
import ru.movieq.tv.ui.common.TvActionButton
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout

@Composable
internal fun JacRedServersDialog(
    current: RuTrackerInteraction,
    saved: List<JacRedServerProfile>,
    hidden: Set<String>,
    onSave: suspend (List<JacRedServerProfile>) -> Unit,
    onDelete: suspend (JacRedServerProfile) -> Boolean,
    onSelect: (JacRedServerProfile) -> Unit,
    onAdded: (JacRedServerProfile) -> Unit,
    onDismiss: () -> Unit,
    activeCheck: Deferred<JacRedProbeResult>? = null,
    onRetryCurrent: () -> Unit = {},
    checkAvailability: suspend (JacRedServerProfile) -> Boolean = { JacRedClient(it.url, it.apiKey).checkAvailability() },
    loadTrackers: suspend (JacRedServerProfile) -> JacRedTrackerCatalog = { JacRedClient(it.url, it.apiKey).getTrackers() }
) {
    val profiles = remember(saved, current, hidden) { JacRedServerProfile.choices(saved, current, hidden) }
    var focusedUrl by remember(current.jacRedUrl) { mutableStateOf(profiles.firstOrNull()?.url) }
    val focusedProfile = profiles.firstOrNull { it.url == focusedUrl } ?: profiles.firstOrNull()
    val panelFocus = remember { FocusRequester() }
    var initialAddress by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf<JacRedServerProfile?>(null) }
    var pendingDelete by remember { mutableStateOf<JacRedServerProfile?>(null) }
    var restoreUrl by remember { mutableStateOf<String?>(null) }
    var restoreDelete by remember { mutableStateOf<String?>(null) }
    var restoreAdd by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var focusRevision by remember { mutableIntStateOf(0) }
    var statuses by remember { mutableStateOf<Map<JacRedServerProfile, String>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<List<JacRedServerProfile>?>(null) }
    var selectAfterSave by remember { mutableStateOf<JacRedServerProfile?>(null) }
    var saving by remember { mutableStateOf(false) }
    val rowFocus = remember(profiles) { profiles.associate { it.url to FocusRequester() } }
    val deleteFocus = remember(profiles) { profiles.associate { it.url to FocusRequester() } }
    val addFocus = remember { FocusRequester() }
    val activeUrl = remember(current) { RuTrackerInteraction.normalizeApiUrl(current.jacRedUrl) }

    // Checks for other rows belong only to the dialog. The selected server also updates home.
    LaunchedEffect(profiles, revision, activeCheck) {
        statuses = profiles.associateWith { "Ожидает проверки" }
        val permits = Semaphore(3)
        coroutineScope {
            profiles.map { profile -> async {
                permits.withPermit {
                    statuses = statuses + (profile to "Проверяем…")
                    val start = SystemClock.elapsedRealtime()
                    val result = try {
                        val shared = activeCheck?.takeIf { profile.url == activeUrl && profile.apiKey == current.jacRedApiKey }?.await()
                        val status = shared?.status ?: withTimeoutOrNull(10_000) {
                            AvailabilityResult(checkAvailability(profile), null)
                        }
                        val elapsedMs = shared?.elapsedMs ?: (SystemClock.elapsedRealtime() - start)
                        when {
                            status == null -> "Нет ответа за 10 с"
                            status.available == true -> "Доступен · $elapsedMs мс"
                            else -> "Недоступен · " + (status.problem?.removePrefix("JacRed: ") ?: "ошибка соединения").take(95)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { "Недоступен · " + (e.message?.removePrefix("JacRed: ") ?: "ошибка соединения").take(95) }
                    statuses = statuses + (profile to result)
                }
            } }.awaitAll()
        }
    }
    LaunchedEffect(pendingSave) {
        val updated = pendingSave ?: return@LaunchedEffect
        saving = true
        try {
            onSave(updated)
            val selected = selectAfterSave
            adding = false
            if (selected != null) {
                if (selected.url == activeUrl && selected.apiKey == current.jacRedApiKey) {
                    focusedUrl = selected.url
                    restoreUrl = selected.url
                    restoreAdd = false
                    restoreDelete = null
                    focusRevision++
                    onRetryCurrent()
                    revision++
                } else { onAdded(selected); onDismiss() }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Не удалось сохранить серверы" }
        finally { pendingSave = null; selectAfterSave = null; saving = false }
    }
    LaunchedEffect(pendingDelete) {
        val profile = pendingDelete ?: return@LaunchedEffect
        saving = true
        try {
            val index = profiles.indexOf(profile)
            val remaining = profiles.filterNot { it.url == profile.url }
            restoreUrl = remaining.getOrNull(index.coerceAtLeast(0))?.url ?: remaining.lastOrNull()?.url
            restoreDelete = profile.url
            restoreAdd = false
            if (onDelete(profile)) onDismiss()
            confirmingDelete = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Не удалось удалить сервер"; confirmingDelete = null }
        finally { pendingDelete = null; saving = false }
    }

    SourceManagerWindow("Серверы JacRed", onDismiss = { if (!saving) onDismiss() }) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(TvLayout.columnGap)) {
            Column(Modifier.weight(1.5f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (profiles.isEmpty()) {
                    Label("Серверов пока нет", 20)
                    Label("Добавьте адрес, чтобы начать поиск.", 17)
                }
                profiles.forEach { profile ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ServerRow(profile, profile.url == activeUrl, statuses[profile].orEmpty(),
                            Modifier.weight(1f).focusRequester(rowFocus.getValue(profile.url))
                                .focusProperties { right = deleteFocus.getValue(profile.url) },
                            onFocus = { focusedUrl = profile.url },
                            onClick = { if (!saving) { onSelect(profile); onDismiss() } })
                        TvActionButton("Удалить", Modifier.width(88.dp).height(56.dp)
                            .focusRequester(deleteFocus.getValue(profile.url))
                            .onFocusChanged { if (it.isFocused) focusedUrl = profile.url }
                            .focusProperties { left = rowFocus.getValue(profile.url); right = panelFocus }
                            .testTag("delete-server:${profile.url}")
                            .semantics { contentDescription = "Удалить сервер ${profile.url}" }) {
                            if (!saving) { error = null; confirmingDelete = profile }
                        }
                    }
                }
            }
            JacRedTrackerPanel(focusedProfile, revision, loadTrackers,
                Modifier.weight(1f).fillMaxHeight().focusRequester(panelFocus)
                    .focusProperties { left = focusedProfile?.let { deleteFocus[it.url] } ?: addFocus })
            }
            error?.let { Label(it, 14) }
            if (saving) Label("Сохраняем…", 14)
            SourceManagerActions("Добавить сервер", addFocus, ru.movieq.tv.data.settings.SourceSearchMode.JACRED,
                onAdd = { if (!saving) { error = null; initialAddress = it; adding = true } },
                onRetry = { if (!saving) { onRetryCurrent(); revision++ } }, onClose = { if (!saving) onDismiss() })
        if (!adding && confirmingDelete == null && !saving) {
            val target = if (restoreAdd) addFocus else deleteFocus[restoreDelete] ?: rowFocus[restoreUrl] ?: profiles.firstOrNull()?.let { rowFocus[it.url] } ?: addFocus
            SourceDialogFocus(target, focusRevision)
        }
    }
    if (adding) {
        ServerEditor(saved, initialAddress, error, saving, onDismiss = { if (!saving) {
            adding = false; error = null; restoreAdd = true; restoreDelete = null; focusRevision++
        } }) { profile ->
            val updated = JacRedServerProfile.upsert(saved, profile)
            if (updated.size > JacRedServerProfile.MAX_SAVED) error = "Можно сохранить до ${JacRedServerProfile.MAX_SAVED} серверов. Сначала удалите один."
            else { selectAfterSave = profile; pendingSave = updated }
        }
    }
    confirmingDelete?.let { profile ->
        SourceDeleteWindow("Удалить сервер?", profile.url,
            if (profile.url == activeUrl) "Этот сервер сейчас выбран. После удаления выберите другой для поиска."
            else "Адрес и сохранённый ключ будут удалены из списка.", null, saving, "Удалить сервер",
            onDismiss = { restoreDelete = profile.url; restoreAdd = false; confirmingDelete = null; focusRevision++ }, onDelete = { pendingDelete = profile })
    }
}

@Composable
private fun ServerRow(profile: JacRedServerProfile, active: Boolean, status: String, modifier: Modifier,
    onFocus: () -> Unit, onClick: () -> Unit) {
    SourceAddressRow(profile.url, active, status, Color(when {
            status.startsWith("Доступен") -> AppColors.SUCCESS
            status.startsWith("Недоступен") || status.startsWith("Нет ответа") -> AppColors.ERROR
            else -> AppColors.TEXT_SECONDARY
        }), modifier, note = "Ключ сохранён".takeIf { profile.apiKey.isNotEmpty() }, onFocus = onFocus, onClick = onClick)
}

@Composable
private fun ServerEditor(saved: List<JacRedServerProfile>, initialAddress: String, error: String?, saving: Boolean, onDismiss: () -> Unit,
    onSave: (JacRedServerProfile) -> Unit) {
    val url = rememberTextFieldState(initialAddress)
    val key = rememberTextFieldState()
    var keyAddress by remember { mutableStateOf<String?>(null) }
    var visible by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val keyField = remember { FocusRequester() }
    val visibility = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        snapshotFlow { RuTrackerInteraction.normalizeApiUrl(url.text.toString()) }.distinctUntilChanged().collect { address ->
            key.setTextAndPlaceCursorAtEnd(saved.firstOrNull { server -> server.url == address }?.apiKey.orEmpty())
            keyAddress = address
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { url.text.toString() to key.text.toString() }.collect { validation = null }
    }
    SourceEditorWindow("Добавить сервер", "Укажите адрес сервера без /api. Если сервер требует ключ для поиска, введите его ниже.", onDismiss) {
            val keyboard = LocalSoftwareKeyboardController.current
            SourceEditorField("Адрес", url, Modifier.focusRequester(first), next = keyField) { save.requestFocus() }
            SourceEditorField("API-ключ · необязательно", key, Modifier.focusRequester(keyField),
                next = visibility, previous = first,
                obfuscation = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden) {
                save.requestFocus()
            }
            TvActionButton(if (visible) "Скрыть ключ" else "Показать ключ", Modifier.focusRequester(visibility)
                .focusProperties { up = keyField; down = save }) { visible = !visible }
            (validation ?: error)?.let { Label(it, 14) }
            SourceEditorActions(if (saving) "Сохраняем…" else "Сохранить и выбрать", save, onSave = {
                    if (!saving) {
                        val address = RuTrackerInteraction.normalizeApiUrl(url.text.toString())
                        val scopedKey = if (address == keyAddress) key.text.toString()
                            else saved.firstOrNull { it.url == address }?.apiKey.orEmpty()
                        val profile = runCatching { JacRedServerProfile(url.text.toString(), scopedKey).normalized() }.getOrNull()
                        if (profile == null) validation = "Проверьте адрес и API-ключ (без переноса строк)"
                        else { keyboard?.hide(); onSave(profile) }
                    }
                }, onCancel = onDismiss)
        SourceDialogFocus(first)
    }
}

@Composable private fun Label(text: String, size: Int) {
    SourceDialogLabel(text, size)
}
