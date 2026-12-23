package ru.movieq.tv.ui.search

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.movieq.tv.domain.search.TorrentFilters
import ru.movieq.tv.domain.search.TorrentFilterOptions
import ru.movieq.tv.domain.search.TorrentFilterField
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel

@Composable
internal fun SearchFiltersDialog(filters: TorrentFilters, count: Int, items: List<TorrentItem>, onChange: (TorrentFilters) -> Unit, onDismiss: () -> Unit) {
    val done = remember { FocusRequester() }
    val lastFilter = remember { FocusRequester() }
    val options = remember(items) { TorrentFilterOptions.from(items) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        LaunchedEffect(windowFocused) {
            if (windowFocused) {
                inputMode.requestInputMode(InputMode.Keyboard)
                done.requestFocus()
            }
        }
        Column(Modifier.widthIn(max = 780.dp).fillMaxWidth(.92f).heightIn(max = 480.dp)
            .tvDialogPanel().padding(TvLayout.panelPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TvScreenLabel("Фильтры", 26, TvScreenColors.text, weight = FontWeight.SemiBold)
            TvScreenLabel("Подходит раздач: $count", 16, TvScreenColors.secondaryText)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterText("Качество", 17)
                FilterChoiceRow("quality", "Качество", listOf("Любое" to null) + listOf(720, 1080, 2160).map { "${it}p" to it.toString() },
                    filters.resolution?.toString()) { onChange(filters.copy(resolution = it?.toInt())) }
                FilterText("Размер раздачи", 17)
                FilterChoiceRow("size", "Размер раздачи", listOf("Любой" to null) + listOf(10, 20, 40, 80).map { "До $it ГБ" to it.toString() },
                    filters.maxSizeGiB?.toString()) { onChange(filters.copy(maxSizeGiB = it?.toInt())) }
                SearchResultsButton("Скрывать без раздающих", Modifier.heightIn(min = 48.dp).then(if (options.fields.isEmpty()) Modifier.focusRequester(lastFilter).focusProperties { down = done } else Modifier),
                    selected = filters.hideWithoutSeeds) { onChange(filters.copy(hideWithoutSeeds = !filters.hideWithoutSeeds)) }
                options.fields.forEach { field ->
                    val title = when (field) {
                        TorrentFilterField.TRACKER -> "Трекер"
                        TorrentFilterField.YEAR -> "Год выхода"
                        TorrentFilterField.FORMAT -> "Формат видео"
                    }
                    val values: List<Pair<String, String?>> = listOf((if (field == TorrentFilterField.TRACKER) "Все" else "Любой") to null) + when (field) {
                        TorrentFilterField.TRACKER -> options.trackers.map { it to it }
                        TorrentFilterField.YEAR -> options.years.map { it.toString() to it.toString() }
                        TorrentFilterField.FORMAT -> options.formats.map { it.uppercase() to it }
                    }
                    val selected = when (field) {
                        TorrentFilterField.TRACKER -> filters.tracker
                        TorrentFilterField.YEAR -> filters.releaseYear?.toString()
                        TorrentFilterField.FORMAT -> filters.videoFormat
                    }
                    FilterText(title, 17)
                    val last = field == options.fields.last()
                    FilterChoiceRow(field.name, title, values, selected, if (last) lastFilter else null, if (last) done else null) { value ->
                        onChange(when (field) {
                            TorrentFilterField.TRACKER -> filters.copy(tracker = value)
                            TorrentFilterField.YEAR -> filters.copy(releaseYear = value?.toInt())
                            TorrentFilterField.FORMAT -> filters.copy(videoFormat = value)
                        })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SearchResultsButton("Готово", Modifier.height(44.dp).focusRequester(done).focusProperties { up = lastFilter }, primary = true, onClick = onDismiss)
                SearchResultsButton("Сбросить фильтры", Modifier.height(44.dp).focusProperties { up = lastFilter }) { onChange(TorrentFilters()) }
            }
        }
    }
}

@Composable
private fun FilterChoiceRow(id: String, title: String, values: List<Pair<String, String?>>, selected: String?,
    restoreFocus: FocusRequester? = null, nextRow: FocusRequester? = null, onSelect: (String?) -> Unit) {
    val focus = remember(id, values) { values.map { FocusRequester() } }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEachIndexed { index, (label, value) ->
            val checked = value.equals(selected, ignoreCase = true)
            SearchResultsButton(label, Modifier.widthIn(max = 260.dp).height(44.dp).focusRequester(focus[index])
                .testTag("filter-$id:${value ?: "any"}").semantics { contentDescription = "$title: $label" }
                .then(if (checked && restoreFocus != null) Modifier.focusRequester(restoreFocus) else Modifier)
                .focusProperties {
                    left = focus.getOrNull(index - 1) ?: FocusRequester.Cancel
                    right = focus.getOrNull(index + 1) ?: FocusRequester.Cancel
                    if (nextRow != null) down = nextRow
                }, selected = checked) { onSelect(value) }
        }
    }
}

@Composable private fun FilterText(text: String, size: Int) {
    TvScreenLabel(text, size, TvScreenColors.text, weight = FontWeight.Medium)
}
