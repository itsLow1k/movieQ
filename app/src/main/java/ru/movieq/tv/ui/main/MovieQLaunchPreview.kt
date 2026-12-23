package ru.movieq.tv.ui.main

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp as mixColor
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as mix
import ru.movieq.tv.R

private const val PREVIEW_DURATION_MS = 1200
private const val VIEWPORT = 108f
private const val PLAYER_ASPECT = 16f / 9f
private const val LOGO_STROKE = 9.5f

@Composable
internal fun MovieQLaunchPreview(onFinished: () -> Unit) {
    val clock = remember { Animatable(0f) }
    val backgroundColor = colorResource(R.color.app_bg)
    val markColor = colorResource(R.color.movieq_mark)
    val tailColor = colorResource(R.color.movieq_mark_tail)
    val ring = rememberMarkPath(R.string.movieq_ring_path)
    val tail = rememberMarkPath(R.string.movieq_tail_path)

    LaunchedEffect(Unit) {
        clock.animateTo(PREVIEW_DURATION_MS.toFloat(), tween(PREVIEW_DURATION_MS, easing = LinearEasing))
        onFinished()
    }

    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val markSize = minOf(224.dp.toPx(), size.minDimension * 0.65f)
            val unit = markSize / VIEWPORT
            val origin = Offset((size.width - markSize) / 2f, (size.height - markSize) / 2f)
            val screenWidth = minOf(160f, size.width * 0.86f / unit)
            val ringBounds = ring.getBounds()
            val center = ringBounds.center
            val tailMeasure = PathMeasure().apply { setPath(tail, false) }
            val tailStart = tailMeasure.getPosition(0f)
            val tailEnd = tailMeasure.getPosition(tailMeasure.length)
            val symbol = Path()

            onDrawBehind {
                val time = clock.value
                val open = phase(time, 0, 170)
                val iris = phase(time, 300, 610)
                val alpha = 1f - phase(time, 1000, PREVIEW_DURATION_MS)
                drawRect(backgroundColor, alpha = alpha)
                withTransform({
                    translate(origin.x, origin.y)
                    scale(unit, unit, pivot = Offset.Zero)
                }) {
                    val width = mix(screenWidth, ringBounds.width, iris)
                    val height = mix(screenWidth / PLAYER_ASPECT * mix(0.80f, 1f, open), ringBounds.height, iris)
                    val frame = Rect(center - Offset(width, height) / 2f, Size(width, height))
                    val radius = CornerRadius(mix(3f, ringBounds.height / 2f, iris))
                    drawRoundRect(
                        mixColor(Color.White, markColor, iris), frame.topLeft, frame.size, radius,
                        alpha = alpha * mix(0.65f, 1f, iris),
                        style = Stroke(width = mix(1.5f, LOGO_STROKE, iris))
                    )

                    val controlsAlpha = 1f - phase(time, 260, 440)
                    if (controlsAlpha > 0f) {
                        val left = Offset(frame.left + 12f, frame.bottom - 9f)
                        val right = Offset(frame.right - 12f, left.y)
                        val played = lerp(left, right, mix(0.26f, 0.45f, phase(time, 0, 360)))
                        drawLine(markColor, left, right, alpha = 0.24f * controlsAlpha, strokeWidth = 1.4f)
                        drawLine(markColor, left, played, alpha = controlsAlpha, strokeWidth = 1.4f)
                        drawCircle(markColor, radius = 2f, center = played, alpha = controlsAlpha)
                    }

                    drawPlaySymbol(
                        symbol, center, tailStart, tailEnd, time, alpha,
                        color = mixColor(Color.White, tailColor, iris), width = mix(4.5f, LOGO_STROKE, iris)
                    )
                }
            }
        }
    )
}

private fun DrawScope.drawPlaySymbol(
    path: Path, center: Offset, tailStart: Offset, tailEnd: Offset,
    time: Float, alpha: Float, color: Color, width: Float
) {
    val straighten = phase(time, 560, 765)
    val slide = phase(time, 765, 960)
    val halfTail = (tailEnd - tailStart) / 2f
    val shift = (lerp(tailStart, tailEnd, 0.5f) - center) * slide
    val start = lerp(center + Offset(-6.5f, -11.5f), center - halfTail, straighten) + shift
    val tip = lerp(center + Offset(8.5f, 0f), center, straighten) + shift
    val end = lerp(center + Offset(-6.5f, 11.5f), center + halfTail, straighten) + shift
    path.reset()
    path.moveTo(start.x, start.y)
    path.lineTo(tip.x, tip.y)
    path.lineTo(end.x, end.y)
    val fill = 1f - phase(time, 280, 475)
    if (fill > 0f) {
        drawPath(path, color, alpha = alpha * fill)
        drawLine(color, end, start, strokeWidth = width, cap = StrokeCap.Round, alpha = alpha * fill)
    }
    drawPath(path, color, alpha = alpha, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun rememberMarkPath(resId: Int): Path {
    val pathData = stringResource(resId)
    return remember(pathData) { PathParser().parsePathString(pathData).toPath() }
}

private fun phase(time: Float, startMs: Int, endMs: Int): Float =
    FastOutSlowInEasing.transform(((time - startMs) / (endMs - startMs)).coerceIn(0f, 1f))
