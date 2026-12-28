package ru.movieq.tv.ui.settings

import ru.movieq.tv.ui.common.touchInsets
import ru.movieq.tv.ui.common.phonePortrait
import androidx.compose.foundation.layout.fillMaxHeight
import ru.movieq.tv.ui.common.touchDevice
import ru.movieq.tv.ui.common.phoneScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ru.movieq.tv.data.settings.SourceDirectory
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.isTvConfirmKey
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvField
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.theme.tvPanel
import ru.movieq.tv.ui.theme.tvRow

@Composable
internal fun SourceDialogFocus(target: FocusRequester, revision: Int = 0) {
    if (touchDevice()) return
    val windowInfo = LocalWindowInfo.current
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(target, revision, windowInfo) {
        withFrameNanos { }
        snapshotFlow { windowInfo.isWindowFocused }.first { it }
        inputMode.requestInputMode(InputMode.Keyboard)
        withFrameNanos { }
        target.requestFocus()
    }
}

/** Shared geometry and actions for every search source, based on the JacRed chooser. */
@Composable
internal fun SourceManagerWindow(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.92f).then(if (phonePortrait()) Modifier.fillMaxHeight(.9f) else Modifier.height(480.dp)).testTag("source-manager-window")
            .tvDialogPanel().padding(TvLayout.panelPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvScreenLabel(title, 26, Color(AppColors.TEXT_PRIMARY), weight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
internal fun SourceManagerActions(addLabel: String, addFocus: FocusRequester, source: SourceSearchMode,
    onAdd: (String) -> Unit, onRetry: () -> Unit, onClose: () -> Unit) {
    val directory by SourceDirectory.suggestions.collectAsState()
    val addresses = directory[source].orEmpty()
    var picker by remember { mutableStateOf<ChoiceRequest?>(null) }
    picker?.let { request -> SettingsChoiceDialog(request) { picker = null } }
    Row(Modifier.fillMaxWidth().phoneScroll().testTag("source-manager-actions"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TvScreenButton(addLabel, Modifier.width(190.dp).height(48.dp).focusRequester(addFocus), primary = true) { onAdd("") }
        if (addresses.isNotEmpty()) {
            TvScreenButton("Список movieQ", Modifier.height(48.dp)) {
                picker = ChoiceRequest("Серверы " + source.label, "Выберите адрес и подтвердите его в редакторе.",
                    addresses.first(), addresses.map { Choice(it, it) }, select = onAdd)
            }
        }
        TvScreenButton("Проверить доступность", Modifier.widthIn(min = 180.dp).height(48.dp), onClick = onRetry)
        Spacer(Modifier.weight(1f))
        TvScreenButton("Закрыть", Modifier.width(108.dp).height(48.dp), onClick = onClose)
    }
}

@Composable
internal fun SourceEditorWindow(title: String, description: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val phone = phonePortrait()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = !touchDevice()
    )) {
        Column(Modifier.touchInsets().widthIn(max = 640.dp).fillMaxWidth(if (phone) .96f else .78f)
            .heightIn(max = 470.dp).verticalScroll(rememberScrollState()).testTag("source-editor-window")
            .tvDialogPanel().padding(if (phone) 14.dp else TvLayout.panelPadding),
            verticalArrangement = Arrangement.spacedBy(if (phone) 8.dp else 12.dp)) {
            TvScreenLabel(title, if (phone) 20 else 26, Color(AppColors.TEXT_PRIMARY), weight = FontWeight.SemiBold)
            if (description.isNotBlank()) SettingsText(description)
            content()
        }
    }
}

@Composable
internal fun SourceEditorField(
    label: String,
    state: TextFieldState,
    modifier: Modifier,
    next: FocusRequester,
    previous: FocusRequester? = null,
    obfuscation: TextObfuscationMode? = null,
    right: FocusRequester? = null,
    trailing: (@Composable () -> Unit)? = null,
    onDone: () -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    var inputStarted by remember { mutableStateOf(false) }
    val fieldModifier = modifier.fillMaxWidth()
        .onFocusChanged {
            focused = it.isFocused
            if (!focused) inputStarted = false
        }
        .onPreviewKeyEvent { event ->
            val target = when (event.key) {
                Key.DirectionDown -> next
                Key.DirectionUp -> previous
                Key.DirectionRight -> right
                else -> null
            }
            when {
                target != null -> {
                    if (event.type == KeyEventType.KeyDown) {
                        keyboard?.hide()
                        target.requestFocus()
                    }
                    true
                }
                event.key.isTvConfirmKey() -> {
                    if (event.type == KeyEventType.KeyUp) {
                        // Compose needs to start an input session before it can show the IME.
                        if (inputStarted) keyboard?.show() else inputStarted = true
                    }
                    true
                }
                else -> false
            }
        }
        .tvField(focused)
        .padding(14.dp)
    val textStyle = TextStyle(color = Color(AppColors.TEXT_PRIMARY), fontSize = 18.sp)
    val cursorBrush = SolidColor(TvScreenColors.accent)
    val keyboardOptions = KeyboardOptions(
        keyboardType = if (obfuscation == null) KeyboardType.Uri else KeyboardType.Password,
        imeAction = ImeAction.Done,
        showKeyboardOnFocus = touchDevice() || inputStarted
    )
    SourceDialogLabel(label, 15)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        val inputModifier = Modifier.weight(1f).then(fieldModifier)
        if (obfuscation == null) {
            BasicTextField(state, modifier = inputModifier, textStyle = textStyle, cursorBrush = cursorBrush,
                lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = keyboardOptions,
                onKeyboardAction = { keyboard?.hide(); onDone() })
        } else {
            BasicSecureTextField(state, modifier = inputModifier, textStyle = textStyle, cursorBrush = cursorBrush,
                textObfuscationMode = obfuscation, keyboardOptions = keyboardOptions,
                onKeyboardAction = { keyboard?.hide(); onDone() })
        }
        trailing?.invoke()
    }
}

@Composable
internal fun SourceEditorActions(saveLabel: String, saveFocus: FocusRequester, onSave: () -> Unit,
    onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().phoneScroll().testTag("source-editor-actions"),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
        TvScreenButton("Назад", Modifier.width(if (phonePortrait()) 80.dp else 116.dp).height(48.dp), onClick = onCancel)
        TvScreenButton(saveLabel, Modifier.widthIn(min = if (phonePortrait()) 120.dp else 200.dp).height(48.dp).focusRequester(saveFocus),
            primary = true, onClick = onSave)
    }
}

@Composable
internal fun SourceDeleteWindow(title: String, address: String, description: String, note: String?, saving: Boolean,
    deleteLabel: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val cancel = remember(address) { FocusRequester() }
    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.widthIn(max = 620.dp).fillMaxWidth(if (phonePortrait()) .96f else .78f).testTag("source-delete-window")
            .tvDialogPanel().padding(TvLayout.panelPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SourceDialogLabel(title, 24)
            SourceDialogLabel(address, 18)
            SourceDialogLabel(description, 17)
            note?.let { SourceDialogLabel(it, 14) }
            Row(Modifier.fillMaxWidth().phoneScroll(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvScreenButton("Назад", Modifier.width(128.dp).height(50.dp).focusRequester(cancel)) { if (!saving) onDismiss() }
                TvScreenButton(if (saving) "Удаляем…" else deleteLabel, Modifier.width(200.dp).height(50.dp)) { if (!saving) onDelete() }
            }
        }
        SourceDialogFocus(cancel)
    }
}

@Composable
internal fun SourceAddressRow(address: String, active: Boolean, status: String, statusColor: Color, modifier: Modifier,
    note: String? = null, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().heightIn(min = 88.dp).onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
        .tvRow(focused, if (active) TvScreenColors.selected else TvScreenColors.navigation)
        .onPreviewKeyEvent {
            if (it.key.isTvConfirmKey()) {
                if (it.type == KeyEventType.KeyUp) onClick()
                true
            } else false
        }.clickable(role = Role.Button, onClick = onClick).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val foreground = if (focused) TvScreenColors.onFocus else Color(AppColors.TEXT_PRIMARY)
        val titleColor = if (active && !focused) TvScreenColors.accent else foreground
        TvScreenLabel((if (active) "✓ " else "") + address.removePrefix("https://"), 18, titleColor,
            weight = FontWeight.Medium, maxLines = 2)
        note?.let { TvScreenLabel(it, 14, foreground, maxLines = 1) }
        TvScreenLabel(status, 14, if (focused) foreground else statusColor, maxLines = 2)
    }
}

@Composable
internal fun SourceDetailsPanel(title: String, address: String, modifier: Modifier,
    onOpenSite: (() -> Unit)? = null,
    openSiteLabel: String = "Пройти проверку на сайте",
    openSiteHint: String = "Чтобы пройти проверку, выделите это поле и нажмите OK.",
    content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 64.dp.toPx() }
    var focused by remember { mutableStateOf(false) }
    val siteAction = if (onOpenSite == null) Modifier else Modifier
        .pointerInput(onOpenSite) { detectTapGestures { onOpenSite() } }
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick(label = openSiteLabel) { onOpenSite(); true }
        }
    LaunchedEffect(address) { scroll.scrollTo(0) }
    Column(modifier.onFocusChanged { focused = it.isFocused }.tvPanel(TvScreenColors.field, focused)
        .onPreviewKeyEvent {
            if (onOpenSite != null && it.key.isTvConfirmKey()) {
                if (it.type == KeyEventType.KeyUp) onOpenSite()
                true
            } else if (it.key == Key.DirectionUp || it.key == Key.DirectionDown) {
                if (it.type == KeyEventType.KeyDown) scope.launch { scroll.scrollBy(if (it.key == Key.DirectionDown) step else -step) }
                true
            } else false
        }.focusable().then(siteAction).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SourceDialogLabel(title, 22)
        SourceDialogLabel(address.removePrefix("https://").ifBlank { "Выберите адрес" }, 16)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        if (onOpenSite == null) {
            if (!touchDevice()) SourceDialogLabel("↑↓ — прокрутить · ← — к адресам", 14)
        } else {
            TvScreenLabel(if (touchDevice()) openSiteLabel else openSiteHint, 15, TvScreenColors.accent, weight = FontWeight.SemiBold)
        }
    }
}

@Composable internal fun SourceDialogLabel(text: String, size: Int, maxLines: Int = 3) {
    TvScreenLabel(text, size, TvScreenColors.text, maxLines = maxLines)
}
