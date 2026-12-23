package ru.movieq.tv.ui.hdrezka

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.TvPosterPlaceholder
import ru.movieq.tv.ui.common.resultActionKeys
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvRow

@Composable
internal fun HdRezkaPosterGrid(
    titles: List<HdRezkaTitle>,
    scroll: LazyGridState,
    focusIndex: Int,
    focusRequester: FocusRequester,
    loadPoster: suspend (HdRezkaTitle) -> Bitmap?,
    modifier: Modifier = Modifier,
    onFocused: (Int) -> Unit = {},
    onFavorite: ((HdRezkaTitle) -> Unit)? = null,
    onSelect: (Int, HdRezkaTitle) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(144.dp),
        state = scroll,
        modifier = modifier.testTag("hdrezka-poster-grid"),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        itemsIndexed(titles, key = { _, title -> title.url.toString() }) { index, title ->
            val tileModifier = if (index == focusIndex) Modifier.focusRequester(focusRequester) else Modifier
            HdRezkaPosterTile(title, tileModifier, loadPoster, { onFocused(index) },
                onFavorite?.let { favorite -> { favorite(title) } }) { onSelect(index, title) }
        }
    }
}

@Composable
private fun HdRezkaPosterTile(
    title: HdRezkaTitle,
    modifier: Modifier,
    loadPoster: suspend (HdRezkaTitle) -> Bitmap?,
    onFocused: () -> Unit,
    onFavorite: (() -> Unit)?,
    onSelect: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(null, title) { value = loadPoster(title) }
    val image = bitmap
    val foreground = if (focused) TvScreenColors.onFocus else TvScreenColors.text
    Column(
        modifier.fillMaxWidth().testTag("hdrezka-poster-tile")
            .onFocusChanged {
                focused = it.isFocused
                if (focused) onFocused()
            }
            .tvRow(focused, TvScreenColors.panel)
            .resultActionKeys(title, onSelect, onFavorite)
            .clickable(role = Role.Button, onClick = onSelect)
    ) {
        Box(
            Modifier.padding(4.dp).fillMaxWidth().aspectRatio(2f / 3)
                .clip(RoundedCornerShape(TvLayout.imageRadius.dp)).background(TvScreenColors.field),
            contentAlignment = Alignment.Center
        ) {
            if (image != null) {
                Image(
                    image.asImageBitmap(), contentDescription = null,
                    modifier = Modifier.fillMaxSize().testTag("hdrezka-poster-image"), contentScale = ContentScale.Crop
                )
            } else {
                TvPosterPlaceholder(Modifier.size(80.dp, 88.dp).testTag("hdrezka-poster-placeholder"))
            }
        }
        Column(Modifier.padding(start = 11.dp, end = 11.dp, top = 3.dp, bottom = 9.dp)) {
            TvScreenLabel(title.title, 15, foreground, weight = FontWeight.SemiBold, minLines = 2, maxLines = 2)
            val caption = listOf(title.type, title.metadata).filter(String::isNotBlank).joinToString(" · ")
            TvScreenLabel(caption, 12, if (focused) foreground.copy(alpha = .8f) else TvScreenColors.secondaryText,
                maxLines = 1)
        }
    }
}
