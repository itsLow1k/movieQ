package ru.movieq.tv.ui.common

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import ru.movieq.tv.ui.theme.TvLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvButtonColors
import ru.movieq.tv.ui.theme.tvControlSurface

@Composable
internal fun TvButtonSurface(
    modifier: Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    selected: Boolean? = null,
    outlined: Boolean = false,
    idleSurface: Color = TvScreenColors.button,
    padding: PaddingValues = PaddingValues(horizontal = 12.dp),
    arrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    role: Role = Role.Button,
    titleAction: Boolean = false,
    actionLabel: String? = null,
    onClick: () -> Unit,
    content: @Composable RowScope.(foreground: Color, focused: Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    val highlighted = (!titleAction || LocalWindowInfo.current.isWindowFocused) && focused
    val colors = tvButtonColors(highlighted, primary, enabled, selected == true, outlined, idleSurface)
    Row(
        modifier = modifier
            .then(if (selected == null) Modifier else Modifier.semantics { this.selected = selected })
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) pressed = false
            }
            .tvControlSurface(if (pressed && highlighted) TvScreenColors.accent else colors.background, colors.outline)
            .then(if (titleAction) Modifier.border(
                2.dp, if (highlighted) TvScreenColors.focus else Color.Transparent, RoundedCornerShape(TvLayout.controlRadius.dp)
            ) else Modifier)
            .onPreviewKeyEvent {
                if (enabled && it.key.isTvConfirmKey()) {
                    if (titleAction) pressed = it.type == KeyEventType.KeyDown
                    if (it.type == KeyEventType.KeyUp) onClick()
                    true
                } else false
            }
            .clickable(enabled = enabled, onClickLabel = actionLabel, role = role, onClick = onClick)
            .padding(padding),
        horizontalArrangement = arrangement,
        verticalAlignment = Alignment.CenterVertically
    ) {
        content(colors.foreground, highlighted)
    }
}
