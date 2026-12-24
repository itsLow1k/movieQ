package ru.movieq.tv.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal object TvScreenColors {
    val background = Color(0xFF0B0D10)
    val navigation = Color(0xFF15181D)
    val panel = Color(0xFF1C2026)
    val panelTop = Color(0xFF282E35)
    val field = Color(0xFF13171C)
    val button = Color(0xFF30363D)
    val buttonOutline = Color(0xFF657079)
    val divider = Color(0xFF363C43)
    val accent = Color(0xFF8DEEF5)
    val primaryButton = Color(0xFF1E6269)
    val selected = Color(0xFF183F44)
    val focus = Color(0xFFF1FAFF)
    val onFocus = Color(0xFF131A28)
    val text = Color(AppColors.TEXT_PRIMARY)
    val secondaryText = Color(AppColors.TEXT_SECONDARY)
    val mutedText = Color(AppColors.TEXT_MUTED)
    val success = Color(AppColors.SUCCESS)
    val error = Color(AppColors.ERROR)
    val scrim = background.copy(alpha = .86f)
    val screenBackdrop = Brush.linearGradient(listOf(navigation, background, background))
    val dialogBackdrop = Brush.verticalGradient(listOf(panelTop, panel))
    val videoPanel = background.copy(alpha = .76f)
}

internal object TvLayout {
    const val controlRadius = 12
    const val panelRadius = 16
    const val imageRadius = 10
    val screenHorizontal = 44.dp
    val screenVertical = 24.dp
    val panelPadding = 24.dp
    val screenGap = 14.dp
    val navigationWidth = 214.dp
    val navigationRowHeight = 44.dp
    val columnGap = 20.dp
}

internal fun Modifier.tvPanel(surface: Color = TvScreenColors.panel, focused: Boolean = false): Modifier {
    val shape = RoundedCornerShape(TvLayout.panelRadius.dp)
    return background(surface, shape).tvPanelFrame(focused)
}

internal fun Modifier.tvPanelFrame(focused: Boolean = false): Modifier {
    val shape = RoundedCornerShape(TvLayout.panelRadius.dp)
    return clip(shape)
        .border(if (focused) 2.dp else 1.dp, if (focused) TvScreenColors.focus else TvScreenColors.divider, shape)
}

internal fun Modifier.tvDialogPanel(): Modifier =
    tvPanelFrame().background(TvScreenColors.dialogBackdrop)

internal fun Modifier.tvControlSurface(background: Color, outline: Color = TvScreenColors.divider): Modifier {
    val shape = RoundedCornerShape(TvLayout.controlRadius.dp)
    return background(background, shape).border(1.dp, outline, shape)
}

internal fun Modifier.tvField(focused: Boolean, focusedWidth: Dp = 2.dp): Modifier {
    val shape = RoundedCornerShape(TvLayout.controlRadius.dp)
    return background(TvScreenColors.field, shape)
        .border(if (focused) focusedWidth else 1.dp, if (focused) TvScreenColors.focus else TvScreenColors.divider, shape)
}

internal fun Modifier.tvRow(focused: Boolean, idleSurface: Color = TvScreenColors.navigation): Modifier =
    tvControlSurface(
        if (focused) TvScreenColors.focus else idleSurface,
        if (focused) Color.Transparent else TvScreenColors.divider
    )

internal data class TvButtonColors(val background: Color, val foreground: Color, val outline: Color)

internal fun tvButtonColors(
    focused: Boolean,
    primary: Boolean = false,
    enabled: Boolean = true,
    selected: Boolean = false,
    outlined: Boolean = false,
    idleSurface: Color = TvScreenColors.button
): TvButtonColors = when {
    !enabled -> TvButtonColors(TvScreenColors.navigation, TvScreenColors.mutedText, Color.Transparent)
    focused -> TvButtonColors(TvScreenColors.focus, TvScreenColors.onFocus, Color.Transparent)
    primary -> TvButtonColors(TvScreenColors.primaryButton, TvScreenColors.text, Color.Transparent)
    selected -> TvButtonColors(TvScreenColors.selected, TvScreenColors.accent, TvScreenColors.accent.copy(alpha = .46f))
    outlined -> TvButtonColors(Color.Transparent, TvScreenColors.text, TvScreenColors.buttonOutline)
    else -> TvButtonColors(idleSurface, TvScreenColors.text, Color.Transparent)
}
