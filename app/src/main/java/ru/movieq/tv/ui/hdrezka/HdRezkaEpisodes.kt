package ru.movieq.tv.ui.hdrezka

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisode
import ru.movieq.tv.ui.main.TitleButton
import ru.movieq.tv.ui.main.TitleCardPanel
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

@Composable
internal fun HdRezkaEpisodes(
    episodes: List<HdRezkaEpisode>,
    season: Int?,
    selected: HdRezkaEpisode?,
    modifier: Modifier,
    episodeFocus: FocusRequester,
    seasonFocus: FocusRequester,
    left: FocusRequester,
    onEpisodeFocused: (HdRezkaEpisode) -> Unit,
    focusedEpisode: HdRezkaEpisode?,
    onSeasonFocused: () -> Unit,
    onSeason: (Int) -> Unit,
    onEpisode: (HdRezkaEpisode) -> Unit,
    episodeDetail: (HdRezkaEpisode) -> String?
) {
    val seasons = remember(episodes) { episodes.map { it.season }.distinct() }
    val visible = remember(episodes, season) { episodes.filter { it.season == season } }
    val entry = visible.indexOf(focusedEpisode ?: selected).coerceAtLeast(0)
    var chooseSeason by remember { mutableStateOf(false) }
    var focusAfterSeason by remember { mutableStateOf(false) }
    val scroll = key(season) { rememberLazyListState(initialFirstVisibleItemIndex = entry) }

    Column(modifier.tvPanel().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TitleButton(season?.let { "Сезон $it ▾" } ?: "Сезоны",
            Modifier.fillMaxWidth().focusRequester(seasonFocus)
                .focusProperties {
                    this.left = left
                    if (visible.isNotEmpty()) down = episodeFocus
                }
                .onFocusChanged { if (it.isFocused) onSeasonFocused() }.testTag("hdrezka-tab-seasons"),
            enabled = seasons.isNotEmpty()) { chooseSeason = true }
        LazyColumn(Modifier.weight(1f).testTag("hdrezka-episodes"), state = scroll,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(visible, key = { _, episode -> episode.number }) { index, episode ->
                // Use the focused row as the re-entry target while it is still visible.
                TrackControl("Серия ${episode.number}",
                    Modifier.fillMaxWidth()
                        .then(if (index == entry) Modifier.focusRequester(episodeFocus) else Modifier)
                        .focusProperties {
                            this.left = left
                            if (index == 0) up = seasonFocus
                        }
                        .onFocusChanged { if (it.isFocused) onEpisodeFocused(episode) }
                        .testTag("hdrezka-track-choice"),
                    detail = episodeDetail(episode), selected = episode == selected,
                    mark = episode == selected, role = Role.RadioButton) { onEpisode(episode) }
            }
        }
    }

    if (chooseSeason) {
        val selectedSeason = remember { FocusRequester() }
        val initial = seasons.indexOf(season).coerceAtLeast(0)
        TitleCardPanel("Сезоны", { chooseSeason = false }) {
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(),
                state = rememberLazyListState(initialFirstVisibleItemIndex = initial),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(seasons) { index, number ->
                    TrackControl("Сезон $number",
                        Modifier.fillMaxWidth()
                            .then(if (index == initial) Modifier.focusRequester(selectedSeason) else Modifier)
                            .testTag("hdrezka-track-choice"),
                        selected = number == season, mark = number == season, role = Role.RadioButton) {
                        onSeason(number)
                        chooseSeason = false
                        focusAfterSeason = true
                    }
                }
            }
            TitleButton("Назад") { chooseSeason = false }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                selectedSeason.requestFocus()
            }
        }
    }
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focusAfterSeason, season, windowFocused) {
        if (focusAfterSeason && windowFocused && visible.isNotEmpty()) {
            scroll.scrollToItem(entry)
            withFrameNanos { }
            episodeFocus.requestFocus()
            focusAfterSeason = false
        }
    }
}
