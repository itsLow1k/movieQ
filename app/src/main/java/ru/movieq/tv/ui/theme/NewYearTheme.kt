package ru.movieq.tv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import ru.movieq.tv.data.observeNewYearTheme

@Composable
internal fun newYearThemeEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.observeNewYearTheme() }
        .collectAsStateWithLifecycle(initialValue = false).value
}

// Keep the lights inside the header inset, even on short screens.
internal fun Modifier.newYearTrim(enabled: Boolean): Modifier = if (!enabled) this else drawWithCache {
    val spans = (size.width / 185.dp.toPx()).roundToInt().coerceAtLeast(2)
    val width = size.width / spans
    val drop = if (size.height < 400.dp.toPx()) 7.dp.toPx() else 12.dp.toPx()
    val wire = Path().apply {
        moveTo(0f, 0f)
        repeat(spans) { quadraticTo((it + .5f) * width, 2 * drop, (it + 1) * width, 0f) }
    }
    val colors = listOf(Color(0xFFFFCF89), TvScreenColors.accent, Color(0xFFFFA899), Color(0xFFE0EEFF))
    val glow = colors.map {
        Brush.radialGradient(listOf(it.copy(alpha = .23f), Color.Transparent), Offset.Zero, 12.dp.toPx())
    }
    val snow = Color(0x55BFE8F6)
    onDrawBehind {
        drawPath(wire, Color(0x665D898E), style = Stroke(.8.dp.toPx()))
        repeat(spans * 5) { i ->
            val t = (i % 5 + .5f) / 5
            val point = Offset((i / 5 + t) * width, 4 * drop * t * (1 - t) + 2.dp.toPx())
            val color = i % colors.size
            translate(point.x, point.y) { drawCircle(glow[color], 12.dp.toPx(), Offset.Zero) }
            drawCircle(colors[color].copy(alpha = .84f), 1.8.dp.toPx(), point)
        }
        // Three pairs of flakes sit in the outer gutters.
        repeat(6) { i ->
            val inset = (if (i % 3 == 1) 12 else 20).dp.toPx()
            val center = Offset(if (i < 3) inset else size.width - inset, size.height * (.13f + (i % 3) * .32f + (i / 3) * .13f))
            val radius = (if (i % 2 == 0) 7 else 5).dp.toPx()
            repeat(6) { arm ->
                rotate(arm * 60f + i * 17f, center) {
                    val stem = Offset(0f, radius)
                    drawLine(snow, center, center + stem, 1.dp.toPx())
                    drawLine(snow, center + stem * .54f, center + Offset(radius * .3f, radius * .8f), 1.dp.toPx())
                    drawLine(snow, center + stem * .54f, center + Offset(-radius * .3f, radius * .8f), 1.dp.toPx())
                }
            }
        }
    }
}

// Coordinates follow the 42 dp home mark, leaving its layout and focus targets intact.
internal fun Modifier.santaHat(enabled: Boolean): Modifier = if (!enabled) this else drawWithCache {
    val d = size.width / 42f
    val cap = Path().apply {
        moveTo(6 * d, 15 * d)
        lineTo(4 * d, 5 * d)
        quadraticTo(0f, 6 * d, -2 * d, 10 * d)
        cubicTo(-1 * d, -3 * d, 10 * d, -4 * d, 23 * d, 6 * d)
        close()
    }
    onDrawWithContent {
        drawContent()
        drawPath(cap, Color(0xFFD5575B))
        val trim = Color(0xFFF4F6EE)
        drawLine(trim, Offset(6 * d, 15 * d), Offset(23 * d, 6 * d), 5 * d, StrokeCap.Round)
        drawCircle(trim, 3.4f * d, Offset(-2 * d, 10 * d))
    }
}
