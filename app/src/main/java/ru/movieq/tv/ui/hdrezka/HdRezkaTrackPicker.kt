package ru.movieq.tv.ui.hdrezka

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisode
import ru.movieq.tv.data.source.hdrezka.HdRezkaQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.main.TitleButton
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

private enum class TrackTab(val label: String) {
    SEASONS("Сезоны"), EPISODES("Серии"), AUDIO("Озвучка"), QUALITY("Качество")
}

internal data class HdRezkaSeriesPicker(
    val episodes: List<HdRezkaEpisode>,
    val season: Int?,
    val episode: HdRezkaEpisode?,
    val onSeason: (Int) -> Unit,
    val onEpisode: (HdRezkaEpisode) -> Unit,
    val episodeDetail: (HdRezkaEpisode) -> String? = { null }
)

private data class TrackChoice(
    val title: String, val detail: String? = null, val selected: Boolean, val apply: () -> Unit
)

@Composable
internal fun HdRezkaTrackPicker(
    translations: List<HdRezkaTranslation>,
    translation: HdRezkaTranslation?,
    qualities: List<HdRezkaQuality>,
    quality: HdRezkaQuality?,
    modifier: Modifier = Modifier,
    busy: String? = null,
    notice: String? = null,
    onTranslation: (HdRezkaTranslation) -> Unit,
    onQuality: (HdRezkaQuality) -> Unit,
    series: HdRezkaSeriesPicker? = null,
    playFocus: FocusRequester? = null,
    backFocus: FocusRequester? = null,
    activeTabFocus: FocusRequester? = null
) {
    val initialTab = if (series == null) TrackTab.QUALITY else TrackTab.EPISODES
    val visibleTabs = if (series == null) listOf(TrackTab.AUDIO, TrackTab.QUALITY) else TrackTab.entries
    val enabledTabs = if (series != null && series.episode == null) {
        listOf(TrackTab.SEASONS, TrackTab.EPISODES)
    } else visibleTabs
    var tab by remember { mutableStateOf(initialTab) }
    var openChoices by remember { mutableStateOf<TrackTab?>(null) }
    var launchFocused by remember { mutableStateOf(false) }
    val tabs = remember { TrackTab.entries.associateWith { FocusRequester() } }
    val selectedOption = remember(tab) { FocusRequester() }
    val choices = when (tab) {
        TrackTab.SEASONS -> series?.let { selection ->
            selection.episodes.map { it.season }.distinct().map { season ->
                TrackChoice("Сезон $season", selected = selection.season == season) {
                    selection.onSeason(season)
                    openChoices = TrackTab.EPISODES
                }
            }
        }.orEmpty()
        TrackTab.EPISODES -> series?.let { selection ->
            selection.episodes.filter { it.season == selection.season }.map { episode ->
                TrackChoice("Серия ${episode.number}", detail = selection.episodeDetail(episode),
                    selected = selection.episode == episode) {
                    selection.onEpisode(episode)
                    openChoices = TrackTab.AUDIO
                }
            }
        }.orEmpty()
        TrackTab.AUDIO -> translations.map {
            TrackChoice(it.title, detail = if (it.requiresPremium) "Премиум" else null, selected = it.id == translation?.id) {
                onTranslation(it)
                openChoices = TrackTab.QUALITY
            }
        }
        TrackTab.QUALITY -> qualities.map {
            val detail = if (it.requiresPremium) "Премиум" else null
            TrackChoice(it.title, detail, it == quality) {
                onQuality(it)
                openChoices = null
                launchFocused = true
            }
        }
    }
    val activeIndex = choices.indexOfFirst { it.selected }.coerceAtLeast(0)
    val list = key(tab, series?.season.takeIf { tab == TrackTab.EPISODES }) {
        rememberLazyListState(initialFirstVisibleItemIndex = activeIndex)
    }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val availablePlayFocus = playFocus?.takeIf { quality != null && busy == null }
    val leftExit = availablePlayFocus ?: backFocus
    LaunchedEffect(launchFocused, availablePlayFocus) {
        if (launchFocused && availablePlayFocus != null) {
            withFrameNanos { }
            availablePlayFocus.requestFocus()
            launchFocused = false
        }
    }
    var initialFocus by remember { mutableStateOf(false) }
    LaunchedEffect(windowFocused, availablePlayFocus, notice, series?.season) {
        if (windowFocused && !initialFocus) {
            withFrameNanos { }
            val target = when {
                availablePlayFocus != null -> availablePlayFocus
                series == null && notice != null && qualities.isEmpty() -> tabs.getValue(TrackTab.AUDIO)
                series?.season != null && tab == TrackTab.EPISODES && choices.isNotEmpty() -> selectedOption
                else -> tabs.getValue(initialTab)
            }
            target.requestFocus()
            initialFocus = playFocus == null || availablePlayFocus != null || notice != null || series?.season != null
        }
    }
    LaunchedEffect(openChoices, enabledTabs, tab, list, activeIndex, choices.isEmpty(), busy) {
        val destination = openChoices ?: return@LaunchedEffect
        if (destination !in enabledTabs) return@LaunchedEffect
        when {
            tab != destination -> tabs.getValue(destination).requestFocus()
            choices.isNotEmpty() -> {
                if (list.layoutInfo.visibleItemsInfo.none { it.index == activeIndex }) list.scrollToItem(activeIndex)
                withFrameNanos { }
                if (openChoices == destination) {
                    selectedOption.requestFocus()
                    openChoices = null
                }
            }
            busy == null -> openChoices = null
        }
    }
    Column(
        modifier.tvPanel().padding(18.dp).testTag("hdrezka-track-picker"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            visibleTabs.forEach { entry ->
                val index = enabledTabs.indexOf(entry)
                TrackControl(
                    entry.label,
                    Modifier.weight(1f).then(
                        if (entry == tab && activeTabFocus != null) Modifier.focusRequester(activeTabFocus) else Modifier
                    ).focusRequester(tabs.getValue(entry))
                        .onFocusChanged {
                            if (it.isFocused) {
                                if (openChoices != entry) openChoices = null
                                tab = entry
                            }
                        }
                        .focusProperties {
                            if (backFocus != null) up = backFocus
                            left = enabledTabs.getOrNull(index - 1)?.let(tabs::getValue)
                                ?: leftExit ?: FocusRequester.Cancel
                            right = enabledTabs.getOrNull(index + 1)?.let(tabs::getValue) ?: FocusRequester.Cancel
                            if (choices.isEmpty()) down = FocusRequester.Cancel
                        }
                        .onPreviewKeyEvent {
                            if (it.key == Key.DirectionUp) openChoices = null
                            if (entry != tab || choices.isEmpty() || it.key != Key.DirectionDown) return@onPreviewKeyEvent false
                            if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) {
                                openChoices = tab
                            }
                            true
                        }
                        .testTag("hdrezka-tab-${entry.name.lowercase()}"),
                    detail = when (entry) {
                        TrackTab.SEASONS -> series?.season?.let { "Сезон $it" } ?: "Выбрать"
                        TrackTab.EPISODES -> series?.episode?.let { "Серия ${it.number}" } ?: "Выбрать"
                        TrackTab.AUDIO -> translation?.title ?: "После серии".takeIf { series != null && series.episode == null }
                        TrackTab.QUALITY -> quality?.title ?: "После серии".takeIf { series != null && series.episode == null }
                    },
                    selected = entry == tab, role = Role.Tab, enabled = index >= 0
                ) {
                    if (entry != tab) tabs.getValue(entry).requestFocus()
                    openChoices = entry
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).testTag("hdrezka-track-list"),
            state = list, verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            itemsIndexed(choices) { index, choice ->
                val target = if (index == activeIndex) Modifier.focusRequester(selectedOption) else Modifier
                TrackControl(
                    choice.title,
                    target.fillMaxWidth()
                        .focusProperties {
                            if (index == 0) up = tabs.getValue(tab)
                            if (index == choices.lastIndex) {
                                down = availablePlayFocus?.takeIf { tab == TrackTab.QUALITY } ?: FocusRequester.Cancel
                            }
                        }
                        .onPreviewKeyEvent {
                            val offset = when (it.key) {
                                Key.DirectionLeft -> -1
                                Key.DirectionRight -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                            if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) {
                                val destination = enabledTabs.getOrNull(enabledTabs.indexOf(tab) + offset)
                                openChoices = destination
                                if (destination == null && offset < 0) leftExit?.requestFocus()
                            }
                            true
                        }
                        .testTag("hdrezka-track-choice"),
                    detail = choice.detail,
                    selected = choice.selected,
                    mark = choice.selected,
                    role = Role.RadioButton
                ) { choice.apply() }
            }
        }
        (busy ?: notice)?.let {
            TrackText(
                it, 14, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (busy != null) TvScreenColors.accent else TvScreenColors.error, lines = 3
            )
        }
        TrackText(
            when {
                tab == enabledTabs.first() && availablePlayFocus != null -> "←  Смотреть   ·   →  Следующий раздел"
                tab == enabledTabs.first() -> "←  Назад   ·   →  Следующий раздел"
                tab == TrackTab.QUALITY && availablePlayFocus != null -> "←  Озвучка   ·   OK  Смотреть"
                else -> "← / →  Соседний раздел   ·   OK  Выбрать"
            },
            14, color = TvScreenColors.accent
        )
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
private fun TrackControl(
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
