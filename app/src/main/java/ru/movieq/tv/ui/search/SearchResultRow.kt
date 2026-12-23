package ru.movieq.tv.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.common.PosterRowContent
import ru.movieq.tv.ui.common.resultActionKeys
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvControlSurface
import ru.movieq.tv.ui.theme.tvRow

@Composable
internal fun SearchResultRow(
    item: TorrentItem,
    posterLoader: PosterLoader,
    modifier: Modifier,
    onFocus: () -> Unit,
    onOpen: () -> Unit,
    onFavorite: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val titleColor = if (focused) TvScreenColors.onFocus else Color(AppColors.TEXT_PRIMARY)
    val metadataColor = if (focused) TvScreenColors.onFocus.copy(alpha = .8f) else Color(AppColors.TEXT_SECONDARY)
    val metadata = remember(item) {
        listOfNotNull(
            item.size.takeIf { it.isNotBlank() },
            "↑ ${item.seeds.trim().ifEmpty { "0" }}",
            item.peers.trim().takeIf { it.isNotEmpty() }?.let { "↓ $it" },
            item.addedDate.takeIf { it.isNotBlank() },
            item.tracker.takeIf { it.isNotBlank() }
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .tvRow(focused)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .resultActionKeys(item, onOpen, onFavorite)
            .clickable(role = Role.Button, onClick = onOpen)
    ) {
        PosterRowContent(item, posterLoader) { contentModifier ->
            Column(modifier = contentModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SearchResultsLabel(item.title, 18, titleColor, weight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    metadata.forEach { value ->
                        SearchResultsLabel(value, 14, metadataColor,
                            modifier = Modifier.tvControlSurface(
                                if (focused) TvScreenColors.onFocus.copy(alpha = .08f) else TvScreenColors.field,
                                Color.Transparent
                            ).padding(horizontal = 8.dp, vertical = 1.dp),
                            maxLines = 1)
                    }
                }
            }
        }
    }
}
