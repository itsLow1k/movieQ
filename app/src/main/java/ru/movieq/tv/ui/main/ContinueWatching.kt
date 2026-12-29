package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import ru.movieq.tv.domain.model.TorrentSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.source.hdrezka.SavedViewing
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.ui.common.TorrentPoster
import ru.movieq.tv.ui.hdrezka.playbackTime
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanelFrame

internal fun continueWatchingHeight(compact: Boolean) = if (compact) 108.dp else 144.dp

@Composable
internal fun ContinueWatching(viewing: SavedViewing, loader: PosterLoader, compact: Boolean,
                              actionModifier: Modifier, index: Int, count: Int, onStep: (Int) -> Unit = {}, onContinue: () -> Unit) {
    val settings by loader.settings.collectAsStateWithLifecycle()
    val ink = TvScreenColors.text
    val position = playbackTime(viewing.position)
    val ratio = if (viewing.duration > 0) (viewing.position.toFloat() / viewing.duration).coerceIn(0f, 1f) else null
    val timeLabel = if (ratio == null) position else "$position / ${playbackTime(viewing.duration)}"

    if (phonePortrait()) {
        Column(Modifier.fillMaxWidth().testTag("continue-watching").tvPanelFrame().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HomeLabel("Продолжить просмотр", 14, TvScreenColors.accent)
            viewing.item.episode?.let { HomeLabel(it.label, 14, TvScreenColors.secondaryText) }
            HomeLabel(viewing.item.title, 18, ink, weight = FontWeight.Bold, maxLines = 2)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (count > 1) HomeButton("‹", Modifier.size(48.dp)) { onStep(-1) }
                TitleButton(if (viewing.position > 0) "С $position" else if (viewing.item.episode != null) "Следующая серия" else "Продолжить",
                    actionModifier.weight(1f).height(48.dp).testTag("continue-watching-play"),
                    primary = true, icon = HomeIcon.PLAY, onClick = onContinue)
                if (count > 1) HomeButton("›", Modifier.size(48.dp)) { onStep(1) }
            }
        }
        return
    }

    Row(
        Modifier.fillMaxWidth().testTag("continue-watching").revealHomeRow().tvPanelFrame()
            .background(Brush.horizontalGradient(listOf(TvScreenColors.panelTop, TvScreenColors.background.copy(alpha = .80f))))
            .height(continueWatchingHeight(compact))
            .padding(horizontal = if (compact) 16.dp else 24.dp, vertical = if (compact) 10.dp else 14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (settings.isEnabled) {
            TorrentPoster(viewing.item, loader, settings,
                if (compact) Modifier.size(56.dp, 84.dp) else Modifier.size(76.dp, 114.dp), detail = true)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                HomeLabel("Продолжить просмотр", if (compact) 14 else 16, TvScreenColors.accent,
                    weight = FontWeight.SemiBold, maxLines = 1)
                if (count > 1) HomeLabel("‹  ${index + 1} / $count  ›", 14, TvScreenColors.secondaryText)
            }
            HomeLabel(viewing.item.title, if (compact) 22 else 26, ink,
                weight = FontWeight.Bold, maxLines = if (compact) 1 else 2)
            HomeLabel(listOfNotNull(viewing.item.source.label, viewing.item.episode?.label).joinToString(" · "), 14,
                TvScreenColors.secondaryText, maxLines = 1)
        }
        Column(Modifier.width(if (compact) 172.dp else 192.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            TitleButton("Продолжить", actionModifier.fillMaxWidth().height(46.dp).testTag("continue-watching-play"),
                primary = true, icon = HomeIcon.PLAY, onClick = onContinue)
            if (ratio != null) {
                Box(Modifier.fillMaxWidth().height(4.dp).progressSemantics(ratio)
                    .background(TvScreenColors.divider, CircleShape)) {
                    Box(Modifier.fillMaxWidth(ratio).height(4.dp).background(TvScreenColors.accent, CircleShape))
                }
            } else Spacer(Modifier.height(4.dp))
            HomeLabel(when {
                viewing.item.source != TorrentSource.HD_REZKA -> "Через TorrServe"
                viewing.position > 0 -> timeLabel
                else -> "Следующая серия"
            }, 14,
                TvScreenColors.secondaryText, maxLines = 1)
        }
    }
}
