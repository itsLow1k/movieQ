package ru.movieq.tv.ui.search

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

@Composable
internal fun SearchResultsButton(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    TvButtonSurface(
        modifier, primary = primary, selected = selected,
        padding = PaddingValues(horizontal = 14.dp), onClick = onClick
    ) { ink, focused ->
        if (selected) TvScreenLabel("✓", 14, ink, weight = FontWeight.Bold, maxLines = 1)
        TvScreenLabel(text, if (primary) 18 else 15, ink,
            weight = if (primary || selected || focused) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
internal fun SearchResultsLabel(
    text: String, size: Int, color: Color, modifier: Modifier = Modifier,
    weight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE, textAlign: TextAlign = TextAlign.Start
) = TvScreenLabel(text, size, color, modifier, weight, maxLines, align = textAlign)

@Composable
internal fun ResultsMessage(message: String, color: Color = TvScreenColors.text) {
    TvScreenLabel(message, 18, color, Modifier.fillMaxWidth().tvPanel().padding(16.dp))
}
