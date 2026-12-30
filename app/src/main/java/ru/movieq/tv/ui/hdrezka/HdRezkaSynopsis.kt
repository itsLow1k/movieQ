package ru.movieq.tv.ui.hdrezka

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.main.TitleButton
import ru.movieq.tv.ui.main.TitleDetailsPanel
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun HdRezkaSynopsis(
    name: String, metadata: String, facts: String, description: String,
    compact: Boolean, scrollPage: Boolean, modifier: Modifier, details: Modifier
) {
    var expanded by remember(name) { mutableStateOf(false) }
    val font = if (compact) 16 else 17
    val gap = if (compact) 4.dp else 8.dp
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        val content = if (scrollPage) Modifier else Modifier.weight(1f, fill = false)
        Column(content, verticalArrangement = Arrangement.spacedBy(gap)) {
            TvScreenLabel(name, if (compact) 24 else 32, TvScreenColors.text,
                weight = FontWeight.SemiBold, maxLines = if (scrollPage) Int.MAX_VALUE else 2)
            TvScreenLabel(metadata, 15, TvScreenColors.accent, maxLines = 2)
            if (facts.isNotBlank()) TvScreenLabel(facts, 15, TvScreenColors.secondaryText, maxLines = 2)
            if (description.isNotBlank()) {
                if (scrollPage) {
                    TvScreenLabel(description, font, TvScreenColors.text, Modifier.testTag("hdrezka-synopsis"))
                } else {
                    BoxWithConstraints(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                        val lines = (constraints.maxHeight / with(LocalDensity.current) {
                            (font + 4).sp.roundToPx()
                        }).coerceAtLeast(1)
                        TvScreenLabel(description, font, TvScreenColors.text,
                            Modifier.testTag("hdrezka-synopsis"), maxLines = lines)
                    }
                }
            }
        }
        if (description.isNotBlank()) {
            TitleButton("Подробнее", details) { expanded = true }
        }
    }
    if (expanded) TitleDetailsPanel(name, description, focusText = true) { expanded = false }
}
