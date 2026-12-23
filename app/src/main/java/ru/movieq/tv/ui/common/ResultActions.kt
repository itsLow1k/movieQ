package ru.movieq.tv.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

@Composable
internal fun Modifier.resultActionKeys(
    itemKey: Any, onOpen: () -> Unit, onFavorite: (() -> Unit)?
): Modifier {
    var longConfirm by remember(itemKey) { mutableStateOf(false) }
    return onPreviewKeyEvent {
        when {
            it.key == Key.Menu && onFavorite != null -> {
                if (it.type == KeyEventType.KeyUp) onFavorite()
                true
            }
            it.key.isTvConfirmKey() -> {
                if (it.type == KeyEventType.KeyDown) {
                    if (it.nativeKeyEvent.repeatCount == 0) longConfirm = false
                    else if (!longConfirm && onFavorite != null) {
                        longConfirm = true
                        onFavorite()
                    }
                } else if (it.type == KeyEventType.KeyUp) {
                    if (!longConfirm) onOpen()
                    longConfirm = false
                }
                true
            }
            else -> false
        }
    }
}
