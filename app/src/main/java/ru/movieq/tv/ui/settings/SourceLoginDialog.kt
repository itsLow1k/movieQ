package ru.movieq.tv.ui.settings

import ru.movieq.tv.ui.common.phonePortrait
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.ui.common.TvScreenButton

@Composable
internal fun SourceLoginDialog(
    title: String,
    address: String,
    loginLabel: String,
    tagPrefix: String,
    submitLabel: String,
    onDismiss: () -> Unit,
    loadCredentials: suspend () -> Pair<String, String>,
    saveCredentials: suspend (String, String) -> Unit,
    onSubmit: suspend (String, String) -> Unit,
    onBrowser: (() -> Unit)? = null,
    requireCredentials: Boolean = false
) {
    val login = remember { TextFieldState() }
    val password = remember { TextFieldState() }
    val nameFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val visibilityFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val submitFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    var storedCredentials by remember { mutableStateOf("" to "") }
    var saved by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val editedCredentials = login.text.toString().trim() to password.text.toString()

    LaunchedEffect(Unit) {
        try {
            val stored = withContext(Dispatchers.IO) { loadCredentials() }
            storedCredentials = stored
            login.edit { replace(0, length, stored.first) }
            password.edit { replace(0, length, stored.second) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Сохранённые данные недоступны. Введите их заново."
        }
        loaded = true
    }

    fun runAction(progressLabel: String, afterSave: (suspend (String, String) -> Unit)? = null) {
        if (progress != null) return
        val credentials = login.text.toString().trim() to password.text.toString()
        val (name, secret) = credentials
        saved = false
        error = null
        progress = progressLabel
        scope.launch {
            try {
                if (afterSave == null || credentials != storedCredentials) {
                    try {
                        withContext(Dispatchers.IO) { saveCredentials(name, secret) }
                        storedCredentials = credentials
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "Не удалось сохранить данные входа"
                        return@launch
                    }
                }
                if (afterSave == null) saved = true else afterSave(name, secret)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Не удалось войти. Попробуйте открыть сайт."
            } finally {
                progress = null
            }
        }
    }

    SourceEditorWindow(title, address, onDismiss = onDismiss) {
        if (!loaded) {
            SourceDialogLabel("Загружаем данные входа…", 16)
            return@SourceEditorWindow
        }
        val keyboard = LocalSoftwareKeyboardController.current
        SourceEditorField(
            loginLabel, login, Modifier.focusRequester(nameFocus).testTag("$tagPrefix-login-name"),
            next = passwordFocus
        ) { passwordFocus.requestFocus() }
        SourceEditorField(
            "Пароль", password, Modifier.focusRequester(passwordFocus).testTag("$tagPrefix-login-password"),
            next = saveFocus, previous = nameFocus, right = visibilityFocus,
            obfuscation = if (passwordVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            trailing = {
                PasswordVisibilityButton(
                    passwordVisible,
                    Modifier.size(54.dp).focusRequester(visibilityFocus).focusProperties {
                        left = passwordFocus
                        up = nameFocus
                        down = saveFocus
                    }
                ) { passwordVisible = !passwordVisible }
            }
        ) { saveFocus.requestFocus() }
        val status = progress ?: error ?: "Данные сохранены для всех доменов"
            .takeIf { saved && editedCredentials == storedCredentials }
        status?.let { SourceDialogLabel(it, 15, maxLines = 4) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvScreenButton(
                if (phonePortrait()) "Сохранить" else "Сохранить данные",
                Modifier.weight(1f).height(48.dp).focusRequester(saveFocus).focusProperties {
                    up = passwordFocus
                    down = submitFocus
                }.testTag("$tagPrefix-login-save")
            ) {
                keyboard?.hide()
                runAction("Сохраняем данные…")
            }
            if (onBrowser != null) {
                TvScreenButton(
                    if (phonePortrait()) "На сайт" else "Открыть сайт для входа",
                    Modifier.weight(1f).height(48.dp).testTag("$tagPrefix-login-browser")
                ) {
                    keyboard?.hide()
                    runAction("Открываем сайт…") { _, _ -> onBrowser() }
                }
            }
        }
        SourceEditorActions(submitLabel, submitFocus, onSave = {
            if (progress == null) {
                keyboard?.hide()
                if (requireCredentials && (editedCredentials.first.isEmpty() || editedCredentials.second.isEmpty())) {
                    error = "Введите логин и пароль"
                } else {
                    runAction("Входим…", onSubmit)
                }
            }
        }, onCancel = onDismiss)
        SourceDialogFocus(nameFocus)
    }
}
