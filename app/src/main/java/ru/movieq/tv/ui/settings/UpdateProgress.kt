package ru.movieq.tv.ui.settings

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import ru.movieq.tv.data.update.MovieQRelease.Progress
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.search.AnimatedSearchSpinner
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun UpdateConnection() {
    UpdateStatus("Подключаемся к GitHub…")
}

@Composable
private fun UpdateStatus(label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AnimatedSearchSpinner(diameter = 28.dp)
        TvScreenLabel(label, 18, TvScreenColors.text)
    }
}

@Composable
internal fun UpdateProgress(size: Long, progress: Progress) {
    val bytes = when (progress) {
        Progress.Connecting -> 0L
        is Progress.Downloading -> progress.bytes
        Progress.Verifying -> size
    }
    val fraction = bytes.toFloat() / size
    val fill by animateFloatAsState(fraction, tween(120, easing = LinearEasing), label = "apk_progress")
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            when (progress) {
                Progress.Connecting -> UpdateConnection()
                is Progress.Downloading -> UpdateStatus("Скачиваем обновление")
                Progress.Verifying -> UpdateStatus("Проверяем файл…")
            }
            TvScreenLabel("${bytes * 100 / size}%", 26, TvScreenColors.accent, weight = FontWeight.Bold)
        }
        Box(Modifier.fillMaxWidth().height(10.dp).progressSemantics(fraction)
            .background(TvScreenColors.accent.copy(alpha = .16f), CircleShape)) {
            Box(Modifier.fillMaxWidth(fill).height(10.dp).background(
                Brush.horizontalGradient(listOf(TvScreenColors.accent.copy(alpha = .55f), TvScreenColors.accent)),
                CircleShape
            ))
        }
        val amount = String.format(Locale.forLanguageTag("ru"), "%.1f из %.1f МБ", bytes / 1048576.0, size / 1048576.0)
        TvScreenLabel(amount, 16, TvScreenColors.mutedText)
    }
}
