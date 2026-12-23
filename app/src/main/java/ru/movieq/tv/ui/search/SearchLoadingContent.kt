package ru.movieq.tv.ui.search

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

@Composable
internal fun SearchLoadingContent(
    query: String?,
    pagesDone: Int,
    pagesTotal: Int,
    itemsFound: Int,
    onCancel: () -> Unit
) {
    val closeButtonFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { closeButtonFocusRequester.requestFocus() }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(480.dp).tvPanel()
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (pagesTotal > 0) {
                SearchProgressBar(pagesDone, pagesTotal)
            } else {
                AnimatedSearchSpinner()
            }
            Spacer(Modifier.height(16.dp))
            SearchResultsLabel(
                "Идёт поиск",
                22,
                color(AppColors.TEXT_PRIMARY),
                weight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            SearchResultsLabel(
                query.orEmpty(),
                20,
                color(AppColors.TEXT_SECONDARY),
                modifier = Modifier.fillMaxWidth(),
                maxLines = 2,
                textAlign = TextAlign.Center
            )
            if (pagesTotal > 0) {
                Spacer(Modifier.height(10.dp))
                val progressText = if (itemsFound > 0) {
                    "Страниц загружено: $pagesDone из $pagesTotal   •   Найдено: $itemsFound"
                } else {
                    "Страниц загружено: $pagesDone из $pagesTotal"
                }
                SearchResultsLabel(
                    progressText,
                    16,
                    color(AppColors.TEXT_SECONDARY),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(20.dp))
            SearchResultsButton(
                "Закрыть поиск",
                Modifier.width(190.dp).height(44.dp).focusRequester(closeButtonFocusRequester),
                onClick = onCancel
            )
        }
    }
}

/** Полоса прогресса с реальным состоянием параллельной загрузки страниц выдачи. */
@Composable
private fun SearchProgressBar(pagesDone: Int, pagesTotal: Int) {
    val targetFraction = if (pagesTotal > 0) (pagesDone.toFloat() / pagesTotal.toFloat()).coerceIn(0f, 1f) else 0f
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 260),
        label = "search_progress_fraction"
    )
    Box(
        modifier = Modifier
            .width(320.dp)
            .height(8.dp)
            .background(TvScreenColors.accent.copy(alpha = 0.16f), RoundedCornerShape(7.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animatedFraction.coerceAtLeast(0.02f))
                .height(8.dp)
                .background(
                    Brush.horizontalGradient(listOf(TvScreenColors.accent.copy(alpha = 0.7f), TvScreenColors.accent)),
                    RoundedCornerShape(7.dp)
                )
        )
    }
}

@Composable
internal fun AnimatedSearchSpinner(modifier: Modifier = Modifier, diameter: Dp = 64.dp) {
    val transition = rememberInfiniteTransition(label = "search_spinner_transition")
    val spinnerBrush = remember {
        Brush.sweepGradient(
            listOf(
                TvScreenColors.accent.copy(alpha = 0.18f),
                TvScreenColors.accent,
                Color.White
            )
        )
    }
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "search_spinner_rotation"
    )
    Box(
        modifier = modifier.size(diameter).progressSemantics()
            .background(TvScreenColors.accent.copy(alpha = 0.14f), RoundedCornerShape(50)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .size(diameter * .75f)
                .graphicsLayer { rotationZ = rotation }
        ) {
            val strokeWidth = size.minDimension / 12f
            drawArc(
                color = Color.White.copy(alpha = 0.18f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            drawArc(
                brush = spinnerBrush,
                startAngle = -90f,
                sweepAngle = 270f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
    }
}

private fun color(value: Int): Color = Color(value)
