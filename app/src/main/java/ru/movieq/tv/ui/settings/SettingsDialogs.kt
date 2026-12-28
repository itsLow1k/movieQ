package ru.movieq.tv.ui.settings

import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.touchDevice
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.movieq.tv.R
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.isTvConfirmKey
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvField
import ru.movieq.tv.ui.theme.tvDialogPanel

internal data class Choice(val label: String, val value: String)
internal data class ChoiceRequest(val title: String, val description: String, val selected: String,
    val choices: List<Choice>, val showCancel: Boolean = true, val descriptionMaxLines: Int = 3,
    val onCancel: () -> Unit = {}, val scrollDescription: Boolean = false,
    val content: (@Composable () -> Unit)? = null, val select: (String) -> Unit)
internal data class EditorRequest(val title: String, val description: String, val initial: String,
    val password: Boolean = false, val number: Boolean = false,
    val validate: (String) -> String? = { null }, val save: (String) -> Unit)

@Composable
internal fun SettingsChoiceDialog(request: ChoiceRequest, onDismiss: () -> Unit) {
    val initialFocus = remember(request) { FocusRequester() }
    val initialOption = request.choices.firstOrNull { it.value == request.selected } ?: request.choices.firstOrNull()
    val cancel = {
        onDismiss()
        request.onCancel()
    }
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(if (phonePortrait()) .96f else .78f).heightIn(max = 470.dp)
            .tvDialogPanel().padding(TvLayout.panelPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvScreenLabel(request.title, 26, TvScreenColors.text, weight = FontWeight.SemiBold)
            val optionsModifier = if (request.scrollDescription) {
                val scroll = rememberScrollState()
                val step = with(LocalDensity.current) { 64.dp.toPx() }
                SettingsText(request.description, Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll),
                    maxLines = Int.MAX_VALUE)
                if (scroll.maxValue > 0) SettingsText("↑↓ — прокрутить")
                Modifier.onPreviewKeyEvent {
                    if (it.key != Key.DirectionUp && it.key != Key.DirectionDown) return@onPreviewKeyEvent false
                    if (request.choices.size > 1) {
                        if (it.key == Key.DirectionDown && !scroll.canScrollForward) return@onPreviewKeyEvent false
                        if (it.key == Key.DirectionUp && !scroll.canScrollBackward) return@onPreviewKeyEvent false
                    }
                    if (it.type == KeyEventType.KeyDown) {
                        scroll.dispatchRawDelta(if (it.key == Key.DirectionDown) step else -step)
                    }
                    true
                }
            } else {
                if (request.description.isNotBlank()) SettingsText(request.description, maxLines = request.descriptionMaxLines)
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
            }
            request.content?.invoke()
            Column(optionsModifier,
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                request.choices.forEach { option ->
                    val selected = option.value == request.selected
                    TvScreenButton(option.label,
                        Modifier.fillMaxWidth().height(50.dp)
                            .then(if (option == initialOption) Modifier.focusRequester(initialFocus) else Modifier),
                        sectionSelected = selected.takeIf { request.showCancel }) {
                        onDismiss()
                        request.select(option.value)
                    }
                }
            }
            if (request.showCancel) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TvScreenButton("Назад", Modifier.width(128.dp).height(48.dp)) { cancel() }
            }
        }
        if (initialOption != null) SourceDialogFocus(initialFocus)
    }
}

@Composable
internal fun SettingsEditorDialog(request: EditorRequest, onDismiss: () -> Unit) {
    var text by remember(request) { mutableStateOf(request.initial) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    var visible by remember(request) { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val saveButton = remember { FocusRequester() }
    val visibilityButton = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    SourceEditorWindow(request.title, request.description, onDismiss = onDismiss) {
        var focused by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(text, { text = it; error = null }, singleLine = true,
                visualTransformation = if (request.password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (request.number) KeyboardType.Number else if (request.password) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Done, showKeyboardOnFocus = touchDevice()),
                keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); saveButton.requestFocus() }),
                textStyle = TextStyle(color = color(AppColors.TEXT_PRIMARY), fontSize = 18.sp), cursorBrush = SolidColor(TvScreenColors.accent),
                modifier = Modifier.weight(1f).focusRequester(field).onFocusChanged { focused = it.isFocused }
                    .focusProperties {
                        down = saveButton
                        if (request.password) right = visibilityButton
                    }
                    .onPreviewKeyEvent {
                        when {
                            it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown -> {
                                keyboard?.hide()
                                saveButton.requestFocus()
                                true
                            }
                            request.password && it.key == Key.DirectionRight && it.type == KeyEventType.KeyDown -> {
                                keyboard?.hide()
                                visibilityButton.requestFocus()
                                true
                            }
                            it.key.isTvConfirmKey() -> {
                                if (it.type == KeyEventType.KeyUp) keyboard?.show()
                                true
                            }
                            else -> false
                        }
                    }
                    .tvField(focused).padding(16.dp))
            if (request.password) PasswordVisibilityButton(visible,
                Modifier.size(54.dp).focusRequester(visibilityButton)
                    .focusProperties { left = field; down = saveButton }) { visible = !visible }
        }
        error?.let { TvScreenLabel(it, 14, color(AppColors.ERROR)) }
        SourceEditorActions("Сохранить", saveButton, onSave = {
                error = request.validate(text)
                if (error == null) { request.save(text); onDismiss() }
            }, onCancel = onDismiss)
        LaunchedEffect(request) { field.requestFocus() }
    }
}

@Composable
internal fun PasswordVisibilityButton(visible: Boolean, modifier: Modifier, onClick: () -> Unit) {
    TvButtonSurface(
        modifier.semantics { contentDescription = if (visible) "Скрыть пароль" else "Показать пароль" },
        idleSurface = TvScreenColors.field, onClick = onClick
    ) { ink, _ ->
        Image(painterResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
            contentDescription = null, modifier = Modifier.size(24.dp), colorFilter = ColorFilter.tint(ink))
    }
}

private fun color(value: Int): Color = Color(value)
