package ru.movieq.tv.ui.common

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun TvActionButton(text: String, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    TvButtonSurface(
        modifier.heightIn(min = 44.dp),
        selected = selected,
        padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        onClick = onClick
    ) { ink, focused ->
        TvScreenLabel(
            if (selected) "✓ $text" else text, 15, ink,
            weight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}
