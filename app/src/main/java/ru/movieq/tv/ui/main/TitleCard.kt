package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.*
import ru.movieq.tv.MainActivity
import ru.movieq.tv.RelatedSearchActivity
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.TorrentLibraryEntry
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.domain.model.*
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.ui.common.TorrentPoster
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel

@Composable
internal fun TitleButton(
    text: String, modifier: Modifier = Modifier, primary: Boolean = false,
    enabled: Boolean = true, icon: HomeIcon? = null, selected: Boolean? = null, onClick: () -> Unit
) {
    TvButtonSurface(
        modifier.heightIn(min = if (primary) 48.dp else 44.dp),
        primary = primary, enabled = enabled, selected = selected, titleAction = true,
        padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), onClick = onClick
    ) { ink, _ ->
        if (icon != null) HomeGlyph(icon, ink)
        HomeLabel(text, if (primary) 18 else 16, ink,
            weight = if (primary) FontWeight.SemiBold else FontWeight.Medium, maxLines = 2)
    }
}

@Composable
internal fun TitleActions(details: TitleDetails, firstAction: Modifier = Modifier, changed: () -> Unit) {
    val item = details.libraryItem()
    val context = LocalContext.current
    val library = remember { AppPreferences(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val key = remember(item) { TorrentHistoryStore.libraryKey(item) }
    var entry by remember(key) { mutableStateOf<TorrentLibraryEntry?>(null) }
    var libraryRevision by remember(key) { mutableIntStateOf(0) }
    var selecting by rememberSaveable(key) { mutableStateOf(false) }
    var marking by rememberSaveable(key) { mutableStateOf(false) }
    val libraryChanged = {
        libraryRevision++
        changed()
    }
    LaunchedEffect(key, libraryRevision) {
        val entries = libraryOperation(context, "Не удалось загрузить библиотеку", library::getTorrentLibraryAsync)
        if (entries != null) {
            entry = entries.firstOrNull { it.id == key }
        }
    }
    val watching = entry?.watchStatus == WatchStatus.WATCHING
    TitleButton("Смотрю", firstAction.fillMaxWidth(), selected = watching, icon = HomeIcon.CHECK.takeIf { watching }) {
        scope.launch {
            val saved = libraryOperation(context, "Не удалось изменить статус просмотра") {
                library.toggleWatching(item)
            }
            if (saved != null) libraryChanged()
        }
    }
    val favorite = entry?.favorite == true
    TitleButton("Избранное", Modifier.fillMaxWidth(), selected = favorite, icon = HomeIcon.CHECK.takeIf { favorite }) {
        scope.launch {
            val saved = libraryOperation(context, "Не удалось изменить избранное") {
                library.toggleTorrentFavoriteAsync(item)
            }
            if (saved != null) libraryChanged()
        }
    }
    TitleButton("В библиотеку", Modifier.fillMaxWidth()) { marking = true }
    if (marking) LibraryItemDialog(item, scope, libraryChanged) { marking = false }
    val query = details.relatedQuery
    TitleButton("Искать в другом источнике", Modifier.fillMaxWidth(), enabled = query.isNotBlank()) {
        selecting = true
    }
    if (selecting) RelatedSourcePicker(item.source, query) { selecting = false }
}

@Composable
internal fun RememberTitleMetadata(details: TitleDetails, changed: () -> Unit) {
    val context = LocalContext.current
    val library = remember { AppPreferences(context.applicationContext) }
    val item = details.libraryItem()
    LaunchedEffect(TorrentHistoryStore.libraryKey(item), item.genres, item.releaseYear) {
        if (item.genres.isNotBlank() || item.releaseYear > 0) {
            val updated = libraryOperation(context, "Не удалось сохранить сведения о видео") {
                library.rememberLibraryMetadata(item)
            }
            if (updated == true) changed()
        }
    }
}

private fun TitleDetails.libraryItem() =
    item.copy(genres = genres.ifBlank { item.genres }, releaseYear = year ?: item.releaseYear)

internal fun originOf(source: TorrentSource) = when (source) {
    TorrentSource.RU_TRACKER -> SourceSearchMode.HTML
    TorrentSource.JACRED -> SourceSearchMode.JACRED
    TorrentSource.HD_REZKA -> SourceSearchMode.HD_REZKA
    TorrentSource.RUTOR -> SourceSearchMode.RUTOR
}

@Composable
private fun RelatedSourcePicker(source: TorrentSource, query: String, close: () -> Unit) {
    val context = LocalContext.current
    val host = LocalActivity.current as? MainActivity
    val modes = remember(source) { SourceSearchMode.entries.filter { it != originOf(source) } }
    val focus = remember(modes) { List(modes.size + 1) { FocusRequester() } }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) {
            window?.setDimAmount(.52f)
            focus.first().requestFocus()
        }
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(vertical = 16.dp)
                .tvDialogPanel().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HomeLabel("Искать в другом источнике", 22, TvScreenColors.text)
            HomeLabel(query, 15, TvScreenColors.secondaryText, maxLines = 2)
            modes.forEachIndexed { index, mode ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TitleButton(mode.label, Modifier.fillMaxWidth().testTag("related-${mode.label}")
                        .focusRequester(focus[index]).focusProperties {
                            up = focus.getOrNull(index - 1) ?: FocusRequester.Cancel
                            down = focus[index + 1]
                        }) {
                        close()
                        context.startActivity(Intent(context, RelatedSearchActivity::class.java)
                            .putExtra("target", mode.name).putExtra("query", query))
                    }
                    host?.knownSearchProblem(mode)?.let {
                        HomeLabel(it, 14, TvScreenColors.secondaryText, Modifier.padding(horizontal = 12.dp))
                    }
                }
            }
            TitleButton("Назад", Modifier.fillMaxWidth().focusRequester(focus.last()).focusProperties {
                up = focus[modes.lastIndex]
                down = FocusRequester.Cancel
            }, onClick = close)
        }
    }
}

internal fun openTrailer(url: String, launch: (Intent) -> Unit): Boolean {
    val safe = TitleDetails.trailerUrl(url) ?: return false
    return try {
        launch(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(safe)))
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

@Composable
internal fun TorrentCard(item: TorrentItem, changed: () -> Unit, close: () -> Unit, play: (TorrentItem) -> Unit) {
    val services = PosterServices.get(LocalContext.current)
    val settings by services.settings.collectAsStateWithLifecycle()
    val details by produceState(TitleDetails.from(item), item, settings) {
        value = TitleDetails.from(item)
        if (settings.isEnabled) value = withContext(Dispatchers.IO) { services.details(item, settings) }
    }
    TorrentCardContent(details, services, settings, changed, close) { play(details.libraryItem()) }
}

@Composable
internal fun TorrentCardContent(
    details: TitleDetails, services: PosterLoader, settings: PosterSettings,
    changed: () -> Unit, close: () -> Unit, play: () -> Unit
) {
    val context = LocalContext.current
    val item = details.item
    val focus = remember { FocusRequester() }
    var more by rememberSaveable(item.url) { mutableStateOf(false) }
    val name = details.name.ifBlank { item.title }
    val metadata = listOfNotNull(item.source.label, details.year?.toString(),
        item.tracker.takeIf { it.isNotBlank() && it != item.source.label }).joinToString(" · ")
    val release = listOf(item.size, item.videoFormat, item.voiceOver,
        item.seeds.takeIf(String::isNotBlank)?.let { "Раздают · $it" }.orEmpty())
        .filter(String::isNotBlank).joinToString(" · ")
    val facts = listOf(details.genres, details.rating).filter(String::isNotBlank).joinToString(" · ")
    RememberTitleMetadata(details, changed)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth(.90f).widthIn(max = 820.dp).padding(vertical = 24.dp)
            .tvDialogPanel().testTag("title-card").padding(20.dp)) {
            val compact = phonePortrait() || maxHeight < 420.dp
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    if (!phonePortrait() && settings.isEnabled && details.name.isNotBlank()) {
                        val width = if (compact) 90.dp else 128.dp
                        TorrentPoster(item, services, settings, Modifier.size(width, width * 1.5f), detail = true)
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TitleCardHeading(name, metadata, details.description, compact, originalName = item.title)
                        if (name != item.title) TvScreenLabel(item.title, 15, TvScreenColors.secondaryText, maxLines = 2)
                        if (release.isNotBlank()) TvScreenLabel(release, 16, TvScreenColors.text)
                        if (facts.isNotBlank()) TvScreenLabel(facts, 15, TvScreenColors.secondaryText, maxLines = 2)
                    }
                }
                val phone = phonePortrait()
                if (phone) TitleButton("Открыть в TorrServe", Modifier.fillMaxWidth().focusRequester(focus), primary = true, onClick = play)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!phone) TitleButton("Открыть в TorrServe", Modifier.focusRequester(focus), primary = true, onClick = play)
                    TitleButton("Ещё", Modifier.testTag("title-more")) { more = true }
                    TitleButton("Назад", onClick = close)
                }
            }
        }
        LaunchedEffect(item) { focus.requestFocus() }
        if (more) {
            TitleMorePanel({ more = false }) { first ->
                TitleActions(details, first, changed)
                details.trailer?.let { url ->
                    TitleButton("Трейлер", Modifier.fillMaxWidth()) {
                        if (!openTrailer(url) { context.startActivity(it) }) {
                            Toast.makeText(context, "Не удалось открыть трейлер", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }
}
