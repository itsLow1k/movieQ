package ru.movieq.tv.ui.hdrezka

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.IOException
import kotlinx.coroutines.launch
import ru.movieq.tv.data.source.hdrezka.HdRezkaComment
import ru.movieq.tv.data.source.hdrezka.HdRezkaCommentPage
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.main.TitleButton
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.theme.tvPanel

@Composable
internal fun HdRezkaCommentsAction(title: String, modifier: Modifier, loadPage: suspend (Int) -> HdRezkaCommentPage) {
    val button = remember { FocusRequester() }
    var open by rememberSaveable { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(false) }
    TitleButton("Комментарии", modifier.fillMaxWidth().focusRequester(button).testTag("hdrezka-open-comments")) {
        open = true
    }
    if (open) HdRezkaCommentsDialog(title, loadPage) {
        open = false
        restoreFocus = true
    }
    LaunchedEffect(restoreFocus) {
        if (restoreFocus) {
            button.requestFocus()
            restoreFocus = false
        }
    }
}

@Composable
private fun HdRezkaCommentsDialog(
    title: String,
    loadPage: suspend (Int) -> HdRezkaCommentPage,
    close: () -> Unit
) {
    var comments by remember { mutableStateOf(emptyList<HdRezkaComment>()) }
    var nextPage by remember { mutableIntStateOf(1) }
    var attempt by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val back = remember { FocusRequester() }
    val read = remember { FocusRequester() }
    val more = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 112.dp.toPx() }
    val canRead = comments.isNotEmpty()
    val showMore = error != null || (canRead && hasMore)

    LaunchedEffect(attempt) {
        try {
            val result = loadPage(nextPage)
            val knownIds = comments.mapNotNullTo(mutableSetOf()) { it.id.ifBlank { null } }
            val added = result.comments.filter { if (it.id.isNotBlank()) it.id !in knownIds else it !in comments }
            hasMore = result.hasMore && added.isNotEmpty()
            // Return to the new part of the list if it was extended from the footer.
            if ((canRead && added.isNotEmpty()) || (showMore && !hasMore)) {
                (if (canRead) read else back).requestFocus()
            }
            comments = comments + added
            nextPage++
            error = null
        } catch (failure: IOException) {
            error = failure.message ?: "Не удалось загрузить комментарии"
        } finally {
            loading = false
        }
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth(.82f).fillMaxHeight(.86f).tvDialogPanel()
                .testTag("hdrezka-comments").padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TitleButton("Назад", Modifier.focusRequester(back).focusProperties {
                    if (canRead || showMore) down = if (canRead) read else more
                }.testTag("hdrezka-comments-back"), onClick = close)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TvScreenLabel("Комментарии", 22, TvScreenColors.text, weight = FontWeight.SemiBold)
                    TvScreenLabel(title, 15, TvScreenColors.secondaryText, maxLines = 1)
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().then(if (canRead) {
                    Modifier.focusRequester(read).focusProperties {
                        up = back
                        down = if (showMore) more else FocusRequester.Cancel
                    }.onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val delta = when {
                            event.key == Key.DirectionDown && scroll.canScrollForward -> step
                            event.key == Key.DirectionUp && scroll.canScrollBackward -> -step
                            else -> return@onPreviewKeyEvent false
                        }
                        scope.launch { scroll.scrollBy(delta) }
                        true
                    }.focusable().testTag("hdrezka-comments-list")
                } else Modifier).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (comments.isEmpty() && error == null) {
                    TvScreenLabel(if (loading) "Загрузка…" else "Комментариев пока нет", 17, TvScreenColors.secondaryText)
                }
                comments.forEach { comment ->
                    Column(Modifier.fillMaxWidth().tvPanel().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val byline = listOf(comment.author, comment.date).filter(String::isNotBlank).joinToString(" · ")
                        if (byline.isNotEmpty()) TvScreenLabel(byline, 14, TvScreenColors.accent)
                        TvScreenLabel(comment.text, 17, TvScreenColors.text, maxLines = Int.MAX_VALUE)
                    }
                }
            }
            if (!loading) error?.let { TvScreenLabel(it, 15, TvScreenColors.secondaryText, maxLines = 2) }
            if (showMore) {
                TitleButton(
                    when {
                        loading -> "Загрузка…"
                        error != null -> "Повторить"
                        else -> "Ещё комментарии"
                    },
                    Modifier.focusRequester(more).focusProperties { up = if (canRead) read else back }
                        .testTag("hdrezka-comments-more")
                ) {
                    if (!loading) {
                        loading = true
                        attempt++
                    }
                }
            }
        }
        LaunchedEffect(Unit) { back.requestFocus() }
    }
}
