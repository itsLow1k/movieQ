package ru.movieq.tv.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.movieq.tv.ui.theme.newYearThemeEnabled
import ru.movieq.tv.ui.theme.newYearTrim
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun Modifier.tvScreen(newYear: Boolean = newYearThemeEnabled()) = fillMaxSize()
    .background(TvScreenColors.screenBackdrop)
    .newYearTrim(newYear)
    .padding(horizontal = if (phonePortrait()) 12.dp else TvLayout.screenHorizontal,
        vertical = if (phonePortrait()) 12.dp else TvLayout.screenVertical)

@Composable
internal fun TvSwitchIndicator(checked: Boolean, focused: Boolean) {
    Box(
        Modifier.size(38.dp, 21.dp)
            .background(when {
                focused && checked -> TvScreenColors.onFocus
                checked -> TvScreenColors.accent
                focused -> TvScreenColors.divider.copy(alpha = .72f)
                else -> TvScreenColors.divider
            }, RoundedCornerShape(11.dp))
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(Modifier.size(15.dp).background(
            if (checked && !focused) TvScreenColors.onFocus else TvScreenColors.focus,
            RoundedCornerShape(8.dp)
        ))
    }
}

@Composable
internal fun TvScreenHeader(
    title: String,
    closeLabel: String,
    closeModifier: Modifier = Modifier,
    onClose: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TvScreenLabel(title, if (phonePortrait()) 24 else 36, TvScreenColors.text, Modifier.weight(1f), weight = FontWeight.SemiBold)
        TvButtonSurface(closeModifier.width(108.dp).height(46.dp), outlined = true, onClick = onClose) { ink, _ ->
            TvScreenLabel(closeLabel, 17, ink, weight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun TvScreenButton(
    text: String,
    modifier: Modifier = Modifier,
    sectionSelected: Boolean? = null,
    primary: Boolean = false,
    caption: String? = null,
    showDisclosure: Boolean = false,
    onClick: () -> Unit
) {
    TvButtonSurface(
        modifier,
        primary = primary,
        selected = sectionSelected,
        idleSurface = if (sectionSelected == false) TvScreenColors.navigation else TvScreenColors.button,
        padding = PaddingValues(horizontal = if (phonePortrait()) 10.dp else 16.dp),
        arrangement = if (sectionSelected == null) Arrangement.Center else Arrangement.Start,
        onClick = onClick
    ) { foreground, focused ->
        val weight = if (primary || focused || sectionSelected == true) FontWeight.SemiBold else FontWeight.Medium
        val labelSize = if (phonePortrait()) 15 else if (primary) 18 else 17
        if (caption == null && !showDisclosure) {
            TvScreenLabel(text, labelSize, foreground, maxLines = 1, weight = weight)
        } else {
            val secondary = if (focused) foreground.copy(alpha = .8f) else TvScreenColors.secondaryText
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (caption != null) TvScreenLabel(caption, 12, secondary, maxLines = 1)
                    TvScreenLabel(text, labelSize, foreground, maxLines = 1, weight = weight)
                }
                if (showDisclosure) {
                    Canvas(Modifier.padding(start = 8.dp).size(12.dp)) {
                        val start = Offset(size.width * .32f, size.height * .18f)
                        val tip = Offset(size.width * .67f, size.height * .50f)
                        val end = Offset(start.x, size.height - start.y)
                        drawLine(secondary, start, tip, 1.7.dp.toPx(), StrokeCap.Round)
                        drawLine(secondary, tip, end, 1.7.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TvScreenLabel(
    text: String,
    size: Int,
    color: Color,
    modifier: Modifier = Modifier,
    weight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Start,
    fontFamily: FontFamily? = null,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null
) {
    BasicText(
        text,
        modifier,
        TextStyle(color = color, fontSize = size.sp, fontWeight = weight, textAlign = align, lineHeight = (size + 4).sp, fontFamily = fontFamily),
        minLines = minLines,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = onTextLayout
    )
}
