package ru.movieq.tv.ui.main

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.theme.tvPanelFrame

@Composable
internal fun TitleCardHeading(
    name: String,
    metadata: String,
    description: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
    originalName: String = name,
    descriptionLines: Int = if (compact) 1 else 3,
    bounded: Boolean = false,
    facts: String = "",
    detailsModifier: Modifier = Modifier
) {
    var titleOverflow by remember(name) { mutableStateOf(false) }
    var descriptionOverflow by remember(description) { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
        Column(if (bounded) Modifier.weight(1f, fill = false) else Modifier,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
            TvScreenLabel(metadata, 14, TvScreenColors.accent, maxLines = 1)
            TvScreenLabel(name, if (compact) 24 else 34, TvScreenColors.text,
                weight = FontWeight.SemiBold, maxLines = 2,
                onTextLayout = { titleOverflow = it.hasVisualOverflow })
            if (facts.isNotBlank()) {
                TvScreenLabel(facts, 15, TvScreenColors.secondaryText, maxLines = if (compact) 1 else 2)
            }
            if (description.isNotBlank()) {
                TvScreenLabel(description, if (compact) 16 else 18, TvScreenColors.secondaryText,
                    maxLines = descriptionLines, onTextLayout = { descriptionOverflow = it.hasVisualOverflow })
            }
        }
        if (titleOverflow || descriptionOverflow || name != originalName || bounded && description.isNotBlank()) {
            TitleButton("Подробнее", detailsModifier) { details = true }
        }
    }
    if (details) {
        val fullName = if (name == originalName) name else "$name\n$originalName"
        TitleDetailsPanel(fullName, description) { details = false }
    }
}

@Composable
internal fun TitleCardPanel(
    heading: String,
    close: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(horizontal = 32.dp, vertical = 24.dp)
                .widthIn(max = 540.dp).fillMaxWidth().then(modifier).tvDialogPanel().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TvScreenLabel(heading, 24, TvScreenColors.text, weight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
internal fun TitleDetailsPanel(
    name: String, description: String, focusText: Boolean = false, close: () -> Unit
) {
    val text = remember { FocusRequester() }
    val back = remember { FocusRequester() }
    val scroll = rememberScrollState()
    var focused by remember { mutableStateOf(false) }
    TitleCardPanel("Подробнее", close) {
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().focusRequester(text)
                .onFocusChanged { focused = it.isFocused }
                .tvPanelFrame(focused)
                .onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (it.key) {
                        Key.DirectionUp -> scroll.canScrollBackward && scroll.dispatchRawDelta(-64f) != 0f
                        Key.DirectionDown -> scroll.canScrollForward && scroll.dispatchRawDelta(64f) != 0f
                        else -> false
                    }
                }
                .focusable()
                .verticalScroll(scroll).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TvScreenLabel(name, 22, TvScreenColors.text, weight = FontWeight.SemiBold)
            if (description.isNotBlank()) TvScreenLabel(description, 18, TvScreenColors.secondaryText,
                Modifier.testTag("title-full-description"))
        }
        TitleButton("Назад", Modifier.focusRequester(back), onClick = close)
        LaunchedEffect(Unit) { (if (focusText) text else back).requestFocus() }
    }
}

@Composable
internal fun TitleMorePanel(
    close: () -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    val first = remember { FocusRequester() }
    TitleCardPanel("Действия", close) {
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            content(Modifier.focusRequester(first))
        }
        TitleButton("Назад", onClick = close)
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}
