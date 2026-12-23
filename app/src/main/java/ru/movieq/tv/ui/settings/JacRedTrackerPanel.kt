package ru.movieq.tv.ui.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ru.movieq.tv.data.network.ApiHttpException
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.source.jacred.JacRedTrackerCatalog
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

private sealed interface TrackerPanelState {
    data class Loaded(val catalog: JacRedTrackerCatalog) : TrackerPanelState
    data class Failed(val message: String) : TrackerPanelState
}

@Composable
internal fun JacRedTrackerPanel(
    profile: JacRedServerProfile?,
    revision: Int,
    loadTrackers: suspend (JacRedServerProfile) -> JacRedTrackerCatalog,
    modifier: Modifier
) {
    val catalogs = remember(revision) { mutableStateMapOf<JacRedServerProfile, TrackerPanelState>() }
    LaunchedEffect(profile, revision) {
        if (profile == null) return@LaunchedEffect
        if (catalogs.containsKey(profile)) return@LaunchedEffect
        delay(180)
        catalogs[profile] = try {
            val catalog = withTimeoutOrNull(10_000) { loadTrackers(profile) }
            if (catalog == null) TrackerPanelState.Failed("Сервер не ответил. Нажмите «Проверить доступность».") else TrackerPanelState.Loaded(catalog)
        } catch (e: CancellationException) { throw e }
        catch (e: ApiHttpException) {
            TrackerPanelState.Failed(when (e.statusCode) {
                401, 403 -> "Нет доступа к списку. Проверьте ключ и разрешения сервера."
                404, 405, 501 -> "Этот сервер не предоставляет список трекеров."
                else -> "Не удалось получить список (HTTP ${e.statusCode})."
            })
        } catch (_: Exception) { TrackerPanelState.Failed("Не удалось получить список трекеров. Попробуйте проверить снова.") }
    }

    val state = profile?.let { catalogs[it] }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 64.dp.toPx() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(profile) { scroll.scrollTo(0) }
    Column(modifier.testTag("server-trackers-panel").onFocusChanged { focused = it.isFocused }
        .tvPanel(TvScreenColors.field, focused)
        .onPreviewKeyEvent {
            if (it.key == Key.DirectionUp || it.key == Key.DirectionDown) {
                if (it.type == KeyEventType.KeyDown) scope.launch { scroll.scrollBy(if (it.key == Key.DirectionDown) step else -step) }
                true
            } else false
        }.focusable().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TrackerLabel("Трекеры", 22)
        TrackerLabel(profile?.url?.removePrefix("https://") ?: "Выберите сервер", 16)
        if (profile != null) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    null -> TrackerLabel("Загружаем список…", 16)
                    is TrackerPanelState.Failed -> TrackerLabel(state.message, 16)
                    is TrackerPanelState.Loaded -> when {
                        !state.catalog.detailed -> TrackerLabel("Сервер не раскрывает отдельные трекеры.", 16)
                        state.catalog.names.isEmpty() -> TrackerLabel("Сервер вернул пустой список трекеров.", 16)
                        else -> {
                            TrackerLabel("Всего: ${state.catalog.names.size}", 16)
                            state.catalog.names.forEach { TrackerLabel("• $it", 17) }
                        }
                    }
                }
            }
            TrackerLabel("Список сервера не подтверждает доступность трекеров.", 14)
            TrackerLabel("↑↓ — прокрутить · ← — к серверам", 14)
        }
    }
}

@Composable private fun TrackerLabel(text: String, size: Int) {
    TvScreenLabel(text, size, TvScreenColors.text, maxLines = 3)
}
