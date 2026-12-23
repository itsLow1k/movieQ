package ru.movieq.tv.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun TvPosterPlaceholder(modifier: Modifier) {
    Canvas(modifier) {
        val width = size.minDimension * .58f
        val height = width * .66f
        val left = (size.width - width) / 2
        val top = (size.height - height) / 2
        val ink = TvScreenColors.buttonOutline
        drawRoundRect(ink, Offset(left, top), Size(width, height),
            CornerRadius(width * .12f), style = Stroke(1.4.dp.toPx()))
        drawPath(Path().apply {
            moveTo(left + width * .43f, top + height * .28f)
            lineTo(left + width * .67f, top + height * .50f)
            lineTo(left + width * .43f, top + height * .72f)
            close()
        }, TvScreenColors.accent.copy(alpha = .8f))
    }
}
