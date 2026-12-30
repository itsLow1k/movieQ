package ru.movieq.tv.ui.hdrezka

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.source.hdrezka.HdRezkaActor
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

@Composable
internal fun HdRezkaCast(
    actors: List<HdRezkaActor>,
    artwork: Boolean,
    entry: FocusRequester,
    above: FocusRequester,
    load: suspend (HdRezkaActor) -> Bitmap?
) {
    val scroll = rememberLazyListState()
    var selected by remember(actors) { mutableStateOf(0) }
    val target = if (scroll.layoutInfo.visibleItemsInfo.any { it.index == selected }) selected
        else scroll.firstVisibleItemIndex
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TvScreenLabel("В ролях", 18, TvScreenColors.text, weight = FontWeight.SemiBold)
            if (scroll.canScrollForward || scroll.canScrollBackward) {
                TvScreenLabel("${selected + 1} / ${actors.size}", 15, TvScreenColors.secondaryText)
            }
        }
        LazyRow(Modifier.fillMaxWidth().testTag("hdrezka-cast"), state = scroll,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(actors, key = { _, actor -> actor.name }) { index, actor ->
                var focused by remember { mutableStateOf(false) }
                val item = if (index == target) Modifier.focusRequester(entry) else Modifier
                Row(item.focusProperties {
                    up = above
                    if (index == 0) left = FocusRequester.Cancel
                    if (index == actors.lastIndex) right = FocusRequester.Cancel
                }.onFocusChanged {
                    focused = it.isFocused
                    if (focused) selected = index
                }
                    .tvPanel(if (focused) TvScreenColors.selected else TvScreenColors.panel, focused)
                    .testTag("hdrezka-actor-$index").focusable().heightIn(min = 60.dp).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (artwork) {
                        val photo by produceState<Bitmap?>(null, actor) { value = load(actor) }
                        Box(Modifier.size(44.dp).clip(CircleShape).background(TvScreenColors.primaryButton),
                            contentAlignment = Alignment.Center) {
                            val image = photo
                            if (image != null) {
                                Image(image.asImageBitmap(), null, Modifier.size(44.dp).testTag("hdrezka-actor-photo"),
                                    contentScale = ContentScale.Crop)
                            } else {
                                val initials = actor.name.split(' ').take(2).joinToString("") { it.take(1) }
                                TvScreenLabel(initials, 16, TvScreenColors.text)
                            }
                        }
                    }
                    TvScreenLabel(actor.name, 15, TvScreenColors.text, Modifier.width(116.dp),
                        weight = FontWeight.Medium, maxLines = 2)
                }
            }
        }
    }
}
