package ru.movieq.tv.ui.hdrezka

import ru.movieq.tv.ui.common.phonePortrait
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
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.graphics.Color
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
import ru.movieq.tv.ui.theme.tvPanel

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
    artwork: Boolean = true,
    onSelect: (Int, HdRezkaTitle) -> Unit
) {
    LazyVerticalGrid(
        columns = if (phonePortrait() && artwork) GridCells.Fixed(2) else GridCells.Adaptive(if (artwork) 148.dp else 184.dp),
        state = scroll,
        modifier = modifier.testTag("hdrezka-poster-grid"),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(3.dp)
    ) {
        itemsIndexed(titles, key = { _, title -> title.url.toString() }) { index, title ->
            val tileModifier = if (index == focusIndex) Modifier.focusRequester(focusRequester) else Modifier
            HdRezkaPosterTile(title, tileModifier, artwork, loadPoster, { onFocused(index) },
                onFavorite?.let { favorite -> { favorite(title) } }) { onSelect(index, title) }
        }
    }
}

private val releaseYear = Regex("""^(?:18|19|20)\d{2}(?=\s*(?:,|$))""")

@Composable
internal fun HdRezkaPosterCaption(title: HdRezkaTitle, modifier: Modifier) {
    val metadata = title.metadata.trim()
    val year = releaseYear.find(metadata)?.value.orEmpty()
    val heading = listOf(title.type, year).filter(String::isNotBlank).joinToString(" · ")
    val extra = metadata.removePrefix(year).trimStart(' ', ',')
    if (heading.isEmpty() && extra.isEmpty()) return
    Column(modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.8f))
        .padding(horizontal = 6.dp, vertical = 4.dp)) {
        if (heading.isNotEmpty()) TvScreenLabel(heading, 13, Color.White, weight = FontWeight.SemiBold, maxLines = 1)
        if (extra.isNotEmpty()) TvScreenLabel(extra, 12, Color.White, maxLines = 1)
    }
}

@Composable
private fun HdRezkaPosterTile(
    title: HdRezkaTitle,
    modifier: Modifier,
    artwork: Boolean,
    loadPoster: suspend (HdRezkaTitle) -> Bitmap?,
    onFocused: () -> Unit,
    onFavorite: (() -> Unit)?,
    onSelect: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().testTag("hdrezka-poster-tile")
            .onFocusChanged {
                focused = it.isFocused
                if (focused) onFocused()
            }
            .tvPanel(if (focused) TvScreenColors.selected else TvScreenColors.panel, focused)
            .resultActionKeys(title, onSelect, onFavorite)
            .clickable(role = Role.Button, onClick = onSelect)
    ) {
        if (artwork) {
            val bitmap by produceState<Bitmap?>(null, title) { value = loadPoster(title) }
            Box(
                Modifier.padding(4.dp).fillMaxWidth().aspectRatio(2f / 3)
                    .clip(RoundedCornerShape(TvLayout.imageRadius.dp)).background(TvScreenColors.field),
                contentAlignment = Alignment.Center
            ) {
                val image = bitmap
                if (image != null) {
                    Image(image.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.fillMaxSize().testTag("hdrezka-poster-image"), contentScale = ContentScale.Crop)
                } else {
                    TvPosterPlaceholder(Modifier.size(80.dp, 88.dp).testTag("hdrezka-poster-placeholder"))
                }
                HdRezkaPosterCaption(title, Modifier.align(Alignment.BottomCenter))
            }
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            TvScreenLabel(title.title, 16, TvScreenColors.text, weight = FontWeight.SemiBold, minLines = 2, maxLines = 2)
            if (!artwork) {
                val caption = listOf(title.type, title.metadata).filter(String::isNotBlank).distinct().joinToString(" · ")
                TvScreenLabel(caption, 14, TvScreenColors.secondaryText, maxLines = 1)
            }
        }
    }
}
