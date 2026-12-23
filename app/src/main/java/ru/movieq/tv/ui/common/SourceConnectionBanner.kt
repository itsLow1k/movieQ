package ru.movieq.tv.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun SourceConnectionSpinner(color: Color = TvScreenColors.accent) {
    val angle by rememberInfiniteTransition(label = "source-check").animateFloat(0f, 360f,
        infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "rotation")
    Canvas(Modifier.size(28.dp).testTag("source-check-spinner")
        .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        drawArc(color, angle, 270f, false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
    }
}
