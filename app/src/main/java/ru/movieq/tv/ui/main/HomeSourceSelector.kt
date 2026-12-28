package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

@Composable
internal fun HomeSourceSelector(
    source: SourceSearchMode,
    expanded: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (SourceSearchMode) -> Unit
) {
    val buttonHeight = 40.dp
    val menuOffset = with(LocalDensity.current) { (buttonHeight + 6.dp).roundToPx() }
    Box {
        TvButtonSurface(modifier.height(buttonHeight).testTag("search-source-selector"),
            outlined = true, actionLabel = "Выбрать источник поиска", onClick = onOpen) { ink, _ ->
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HomeLabel(if (phonePortrait()) source.label else "Источник поиска: ${source.label}", 14, ink, weight = FontWeight.Medium, maxLines = 1)
                HomeGlyph(HomeIcon.CHEVRON, ink, Modifier.width(16.dp))
            }
        }
        if (expanded) {
            Popup(alignment = Alignment.TopStart, offset = IntOffset(0, menuOffset),
                onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
                val options = SourceSearchMode.entries
                val requesters = remember { options.map { FocusRequester() } }
                Column(Modifier.width(310.dp).tvPanel(TvScreenColors.navigation).padding(8.dp)
                    .testTag("search-source-menu"), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    options.forEachIndexed { index, option ->
                        val active = option == source
                        TvButtonSurface(
                            Modifier.fillMaxWidth().height(57.dp).testTag("search-source-${option.name}")
                                .focusRequester(requesters[index])
                                .focusProperties {
                                    up = requesters.getOrNull(index - 1) ?: FocusRequester.Cancel
                                    down = requesters.getOrNull(index + 1) ?: FocusRequester.Cancel
                                    left = FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                },
                            selected = active, onClick = { onSelect(option) }
                        ) { ink, _ ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    HomeLabel(option.label, 17, ink, weight = FontWeight.SemiBold, maxLines = 1)
                                    HomeLabel(when (option) {
                                        SourceSearchMode.HTML -> "Сайт RuTracker · нужен аккаунт"
                                        SourceSearchMode.JACRED -> "Поиск по нескольким трекерам"
                                        SourceSearchMode.HD_REZKA -> "Фильмы и сериалы онлайн"
                                        SourceSearchMode.RUTOR -> "Поиск раздач без входа"
                                    }, 14, ink.copy(alpha = .82f), maxLines = 1)
                                }
                                if (active) HomeGlyph(HomeIcon.CHECK, ink)
                            }
                        }
                    }
                }
                LaunchedEffect(Unit) {
                    withFrameNanos { }
                    requesters[options.indexOf(source)].requestFocus()
                }
            }
        }
    }
}
