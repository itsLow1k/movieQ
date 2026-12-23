package ru.movieq.tv.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors

internal enum class HomeIcon { SEARCH, LIBRARY, SETTINGS, HELP, EXTERNAL, CHEVRON, CHECK, PLAY }

@Composable
internal fun HomeButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    textMaxLines: Int = 1,
    outlined: Boolean = false,
    icon: HomeIcon? = null,
    iconOnly: Boolean = false,
    navigation: Boolean = false,
    onClick: () -> Unit
) {
    val buttonModifier = if (iconOnly) modifier.semantics { contentDescription = text } else modifier
    TvButtonSurface(buttonModifier, primary, enabled, outlined = outlined,
        idleSurface = if (navigation) Color.Transparent else TvScreenColors.button,
        padding = PaddingValues(horizontal = if (iconOnly) 0.dp else 12.dp), onClick = onClick) { foreground, focused ->
        if (icon != null) HomeGlyph(icon, foreground)
        if (!iconOnly) HomeLabel(text, if (primary) 18 else 15, foreground,
            weight = if (primary || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = textMaxLines)
    }
}

@Composable
internal fun HomeGlyph(icon: HomeIcon, ink: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp)) {
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(ink, point(x1, y1), point(x2, y2), 1.65.dp.toPx(), StrokeCap.Round)
        val stroke = Stroke(width = 1.65.dp.toPx())
        when (icon) {
            HomeIcon.PLAY -> drawPath(Path().apply {
                moveTo(size.width * .30f, size.height * .18f)
                lineTo(size.width * .81f, size.height * .50f)
                lineTo(size.width * .30f, size.height * .82f)
                close()
            }, ink)
            HomeIcon.CHEVRON -> {
                line(.25f, .4f, .5f, .65f)
                line(.5f, .65f, .75f, .4f)
            }
            HomeIcon.CHECK -> {
                line(.2f, .51f, .42f, .72f)
                line(.42f, .72f, .81f, .3f)
            }
            HomeIcon.SEARCH -> {
                drawCircle(ink, size.minDimension * .27f, point(.43f, .43f), style = stroke)
                line(.63f, .63f, .83f, .83f)
            }
            HomeIcon.LIBRARY -> {
                line(.18f, .2f, .18f, .8f)
                line(.4f, .2f, .4f, .8f)
                line(.62f, .2f, .83f, .8f)
            }
            HomeIcon.SETTINGS -> {
                line(.12f, .26f, .88f, .26f)
                line(.12f, .5f, .88f, .5f)
                line(.12f, .74f, .88f, .74f)
                line(.36f, .16f, .36f, .36f)
                line(.66f, .4f, .66f, .6f)
                line(.44f, .64f, .44f, .84f)
            }
            HomeIcon.EXTERNAL -> {
                line(.45f, .22f, .8f, .22f)
                line(.8f, .22f, .8f, .57f)
                line(.8f, .22f, .48f, .54f)
                line(.35f, .3f, .23f, .3f)
                line(.23f, .3f, .23f, .78f)
                line(.23f, .78f, .7f, .78f)
                line(.7f, .78f, .7f, .65f)
            }
            HomeIcon.HELP -> {
                drawCircle(ink, size.minDimension * .39f, style = stroke)
                drawArc(ink, 195f, 226f, false, point(.39f, .29f),
                    androidx.compose.ui.geometry.Size(size.width * .23f, size.height * .23f), style = stroke)
                line(.56f, .48f, .5f, .54f)
                line(.5f, .54f, .5f, .59f)
                drawCircle(ink, size.minDimension * .046f, point(.5f, .71f))
            }
        }
    }
}

@Composable
internal fun HomeLabel(text: String, size: Int, color: Color, modifier: Modifier = Modifier, weight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE) {
    TvScreenLabel(text, size, color, modifier, weight, maxLines)
}
