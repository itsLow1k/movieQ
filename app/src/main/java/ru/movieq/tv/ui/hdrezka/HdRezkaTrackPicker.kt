package ru.movieq.tv.ui.hdrezka

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.movieq.tv.data.source.hdrezka.HdRezkaQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.main.TitleButton
import ru.movieq.tv.ui.main.TitleCardPanel
import ru.movieq.tv.ui.theme.TvScreenColors

private data class TrackChoice(
    val title: String, val premium: Boolean, val selected: Boolean, val apply: () -> Unit
)

@Composable
internal fun HdRezkaTrackPicker(
    translations: List<HdRezkaTranslation>,
    translation: HdRezkaTranslation,
    qualities: List<HdRezkaQuality>,
    quality: HdRezkaQuality?,
    busy: Boolean,
    notice: String?,
    onTranslation: (HdRezkaTranslation) -> Unit,
    onQuality: (HdRezkaQuality) -> Unit,
    onRetry: (() -> Unit)? = null,
    close: () -> Unit
) {
    var audio by remember { mutableStateOf(qualities.isEmpty()) }
    val audioTab = remember { FocusRequester() }
    val qualityTab = remember { FocusRequester() }
    val option = remember(audio) { FocusRequester() }
    val choices = if (audio) translations.map { voice ->
        TrackChoice(voice.title, voice.requiresPremium, voice.id == translation.id) { onTranslation(voice) }
    } else qualities.map { stream ->
        TrackChoice(stream.title, stream.requiresPremium, stream == quality) { onQuality(stream) }
    }
    val selected = choices.indexOfFirst { it.selected }.coerceAtLeast(0)
    val list = key(audio) { rememberLazyListState(initialFirstVisibleItemIndex = selected) }
    val scope = rememberCoroutineScope()
    val focusOption = {
        if (choices.isNotEmpty()) scope.launch {
            list.scrollToItem(selected)
            withFrameNanos { }
            option.requestFocus()
        }
    }
    TitleCardPanel("Озвучка и качество", close, Modifier.testTag("hdrezka-track-picker")) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TrackControl("Озвучка", Modifier.weight(1f).focusRequester(audioTab)
                .focusProperties { right = qualityTab }.testTag("hdrezka-tab-audio"),
                selected = audio, role = Role.Tab) {
                if (audio) focusOption() else audio = true
            }
            TrackControl("Качество", Modifier.weight(1f).focusRequester(qualityTab)
                .focusProperties { left = audioTab }.testTag("hdrezka-tab-quality"),
                selected = !audio, role = Role.Tab) {
                if (!audio) focusOption() else audio = false
            }
        }
        LazyColumn(
            Modifier.weight(1f, fill = false).fillMaxWidth().testTag("hdrezka-track-list"),
            state = list,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(choices) { index, choice ->
                TrackControl(choice.title,
                    Modifier.fillMaxWidth()
                        .then(if (index == selected) Modifier.focusRequester(option) else Modifier)
                        .focusProperties { if (index == 0) up = if (audio) audioTab else qualityTab }
                        .testTag("hdrezka-track-choice"),
                    detail = "Премиум".takeIf { choice.premium }, selected = choice.selected,
                    mark = choice.selected, role = Role.RadioButton, onClick = choice.apply)
            }
        }
        (if (busy) "Загружаем параметры просмотра…" else notice)?.let {
            TrackText(it, 15, color = if (busy) TvScreenColors.accent else TvScreenColors.error, lines = 3)
        }
        if (onRetry != null) {
            val retry = remember { FocusRequester() }
            TitleButton("Повторить", Modifier.focusRequester(retry), primary = true, onClick = onRetry)
            LaunchedEffect(onRetry) { retry.requestFocus() }
        }
        TitleButton("Назад", onClick = close)
        LaunchedEffect(Unit) { if (onRetry == null) (if (audio) audioTab else qualityTab).requestFocus() }
    }
}

@Composable
internal fun HdRezkaPlayButton(
    enabled: Boolean, modifier: Modifier, label: String = "▶  Смотреть", onClick: () -> Unit
) {
    TitleButton(
        label, modifier.testTag("hdrezka-play"),
        primary = true, enabled = enabled, onClick = onClick
    )
}

@Composable
internal fun TrackControl(
    title: String, modifier: Modifier = Modifier, detail: String? = null,
    selected: Boolean = false, mark: Boolean = false, role: Role = Role.Button,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    TvButtonSurface(
        modifier.heightIn(min = 44.dp),
        titleAction = true,
        selected = selected.takeIf { role != Role.Button },
        enabled = enabled,
        idleSurface = TvScreenColors.field,
        padding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
        arrangement = Arrangement.spacedBy(10.dp),
        role = role,
        onClick = onClick
    ) { foreground, focused ->
        Column(Modifier.weight(1f, fill = false)) {
            TrackText(title, 16, color = foreground, weight = FontWeight.SemiBold)
            detail?.let { TrackText(it, 13, color = foreground.copy(alpha = .8f)) }
        }
        if (mark) TrackText("✓", 17, color = if (focused || !enabled) foreground else TvScreenColors.accent)
    }
}

@Composable
internal fun TrackText(
    text: String, size: Int, modifier: Modifier = Modifier, color: Color = TvScreenColors.text,
    weight: FontWeight = FontWeight.Normal, lines: Int = 1, fontFamily: FontFamily? = null
) = TvScreenLabel(text, size, color, modifier, weight, lines, fontFamily = fontFamily)
