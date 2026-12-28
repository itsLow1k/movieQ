package ru.movieq.tv.ui.common

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors

private val posterFrameWidth = 44.dp
private val posterFrameHeight = 66.dp

/** Text determines row height; an arriving image never resizes the row or creates a focus target. */
@Composable
fun PosterRowContent(item: TorrentItem, loader: PosterLoader, content: @Composable (Modifier) -> Unit) {
    val settings by loader.settings.collectAsStateWithLifecycle()
    if (!settings.isEnabled) {
        content(Modifier.heightIn(min = posterFrameHeight).padding(horizontal = 18.dp, vertical = 14.dp))
        return
    }
    Layout(content = {
        TorrentPoster(item, loader, settings, Modifier)
        content(Modifier.padding(start = 12.dp, end = 18.dp, top = 14.dp, bottom = 14.dp))
    }) { measurables, constraints ->
        val posterWidth = posterFrameWidth.roundToPx()
        val posterHeight = posterFrameHeight.roundToPx()
        val reserved = (posterFrameWidth + 12.dp).roundToPx().coerceAtMost(constraints.maxWidth)
        val text = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = constraints.maxWidth - reserved))
        val poster = measurables[0].measure(Constraints.fixed(posterWidth, posterHeight))
        val height = constraints.constrainHeight(maxOf(text.height, posterHeight))
        layout(constraints.maxWidth, height) {
            poster.placeRelative((reserved - posterWidth) / 2, (height - posterHeight) / 2)
            text.placeRelative(reserved, (height - text.height) / 2)
        }
    }
}

@Composable
internal fun TorrentPoster(item: TorrentItem, loader: PosterLoader, settings: PosterSettings, modifier: Modifier, detail: Boolean = false) {
    key(item, settings) {
        val image by produceState<Bitmap?>(null, loader) { value = loader.load(item, settings) }
        if (detail) {
            TitleArtwork(image, modifier)
        } else Box(modifier.clip(RoundedCornerShape(TvLayout.imageRadius.dp))
            .background(TvScreenColors.field).testTag("torrent-poster")) {
            image?.let {
                Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize()
                    .testTag("torrent-poster-image"), contentScale = ContentScale.Crop)
            } ?: TvPosterPlaceholder(Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun TitleArtwork(image: Bitmap?, modifier: Modifier, contentScale: ContentScale = ContentScale.Inside) {
    Box(modifier.clip(RoundedCornerShape(TvLayout.imageRadius.dp))
        .background(TvScreenColors.field).testTag("torrent-poster")) {
        if (image != null) {
            Image(image.asImageBitmap(), null, Modifier.fillMaxSize().testTag("torrent-poster-image"),
                contentScale = contentScale)
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val unit = size.minDimension / 24
                val ink = TvScreenColors.buttonOutline
                val origin = center - Offset(5 * unit, 4 * unit)
                drawRect(ink, origin, Size(10 * unit, 8 * unit), style = Stroke(unit * .7f))
                for (y in listOf(2, 4, 6)) {
                    drawLine(ink, origin + Offset(0f, y * unit), origin + Offset(2 * unit, y * unit), unit)
                    drawLine(ink, origin + Offset(8 * unit, y * unit), origin + Offset(10 * unit, y * unit), unit)
                }
                drawLine(ink, origin + Offset(2 * unit, 4 * unit), origin + Offset(8 * unit, 4 * unit), unit * .7f)
            }
        }
    }
}
