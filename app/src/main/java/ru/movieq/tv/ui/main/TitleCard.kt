package ru.movieq.tv.ui.main

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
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
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.data.poster.PosterLoader
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.domain.model.*
import ru.movieq.tv.domain.poster.PosterSettings
import ru.movieq.tv.ui.common.TorrentPoster
import ru.movieq.tv.ui.common.TvButtonSurface
import ru.movieq.tv.ui.settings.Choice
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel

@Composable
internal fun TitleButton(
    text: String, modifier: Modifier = Modifier, primary: Boolean = false,
    enabled: Boolean = true, icon: HomeIcon? = null, onClick: () -> Unit
) {
    TvButtonSurface(
        modifier.heightIn(min = if (primary) 48.dp else 44.dp),
        primary = primary, enabled = enabled, titleAction = true,
        padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), onClick = onClick
    ) { ink, _ ->
        if (icon != null) HomeGlyph(icon, ink)
        HomeLabel(text, if (primary) 18 else 16, ink,
            weight = if (primary) FontWeight.SemiBold else FontWeight.Medium, maxLines = 2)
    }
}

@Composable
internal fun TitleActions(details: TitleDetails, changed: () -> Unit) {
    val item = details.libraryItem()
    val context = LocalContext.current
    val library = remember { AppPreferences(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val key = remember(item) { TorrentHistoryStore.libraryKey(item) }
    var favorite by remember(key) { mutableStateOf(false) }
    var selecting by rememberSaveable(key) { mutableStateOf(false) }
    var marking by rememberSaveable(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        try {
            favorite = withContext(Dispatchers.IO) {
                library.getTorrentLibraryAsync().any { it.id == key && it.favorite }
            }
        } catch (_: java.io.IOException) {
            Toast.makeText(context, "Не удалось загрузить избранное", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(key, item.genres, item.releaseYear) {
        if (item.genres.isNotBlank() || item.releaseYear > 0) {
            val updated = libraryOperation(context, "Не удалось сохранить сведения о видео") {
                library.rememberLibraryMetadata(item)
            }
            if (updated == true) changed()
        }
    }
    TitleButton(if (favorite) "Из избранного" else "В избранное", Modifier.fillMaxWidth()) {
        scope.launch {
            try {
                favorite = withContext(Dispatchers.IO) { library.toggleTorrentFavoriteAsync(item) }
                changed()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "Не удалось изменить избранное", Toast.LENGTH_SHORT).show()
            }
        }
    }
    TitleButton("В библиотеку", Modifier.fillMaxWidth()) { marking = true }
    if (marking) LibraryItemDialog(item, scope, changed) { marking = false }
    val query = details.relatedQuery
    TitleButton("Искать в другом источнике", Modifier.fillMaxWidth(), enabled = query.isNotBlank()) {
        selecting = true
    }
    if (selecting) RelatedSourcePicker(item.source, query) { selecting = false }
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
internal fun TorrentCard(item: TorrentItem, changed: () -> Unit, close: () -> Unit, play: (TorrentItem, WatchStatus?) -> Unit) {
    val services = PosterServices.get(LocalContext.current)
    val settings by services.settings.collectAsState()
    val details by produceState(TitleDetails.from(item), item, settings) {
        value = TitleDetails.from(item)
        if (settings.isEnabled) value = withContext(Dispatchers.IO) { services.details(item, settings) }
    }
    TorrentCardContent(details, services, settings, changed, close,
        play = { play(details.libraryItem(), null) },
        playWithStatus = { play(details.libraryItem(), it) })
}

@Composable
internal fun TorrentCardContent(
    details: TitleDetails, services: PosterLoader, settings: PosterSettings,
    changed: () -> Unit, close: () -> Unit, play: () -> Unit,
    playWithStatus: ((WatchStatus) -> Unit)? = null
) {
    val context = LocalContext.current
    val item = details.item
    val focus = remember { FocusRequester() }
    var choosingStatus by rememberSaveable(TorrentHistoryStore.libraryKey(item)) { mutableStateOf(false) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Row(Modifier.fillMaxWidth(.88f).padding(vertical = 27.dp).tvDialogPanel()
            .testTag("title-card").padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (settings.isEnabled && details.name.isNotBlank()) TorrentPoster(item, services, settings, Modifier.width(112.dp).height(168.dp), detail = true)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeLabel(listOfNotNull(item.source.label, details.year?.toString(), item.tracker.takeIf { it.isNotBlank() && it != item.source.label })
                    .joinToString(" · "), 16, TvScreenColors.accent)
                HomeLabel(details.name.ifBlank { item.title }, 26, TvScreenColors.text, weight = FontWeight.SemiBold, maxLines = 3)
                if (details.name.isNotBlank() && item.title != details.name)
                    HomeLabel(item.title, 16, TvScreenColors.secondaryText, maxLines = 5)
                HomeLabel(listOf(item.size, item.videoFormat, item.voiceOver, item.seeds.takeIf { it.isNotBlank() }
                    ?.let { "Раздают · $it" }.orEmpty()).filter(String::isNotBlank).joinToString("   "), 15, TvScreenColors.text)
                if (details.genres.isNotBlank()) HomeLabel(details.genres, 15, TvScreenColors.accent)
                if (details.rating.isNotBlank()) HomeLabel(details.rating, 16, TvScreenColors.text)
                if (details.description.isNotBlank()) HomeLabel(details.description, 16, TvScreenColors.secondaryText, maxLines = 7)
            }
            Column(Modifier.width(242.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TitleButton("Открыть в TorrServe", Modifier.fillMaxWidth().focusRequester(focus), primary = true, onClick = play)
                if (playWithStatus != null) TitleButton("Открыть с отметкой", Modifier.fillMaxWidth()) {
                    choosingStatus = true
                }
                TitleActions(details, changed)
                details.trailer?.let { url ->
                    TitleButton("Трейлер", Modifier.fillMaxWidth()) {
                        if (!openTrailer(url) { context.startActivity(it) }) {
                            Toast.makeText(context, "Не удалось открыть трейлер", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                TitleButton("Назад", Modifier.fillMaxWidth(), onClick = close)
            }
        }
        LaunchedEffect(item) { focus.requestFocus() }
    }
    if (choosingStatus && playWithStatus != null) {
        LibraryChoices("Открыть с отметкой", item.title, "", WatchStatus.entries.map { Choice(it.label, it.name) },
            close = { choosingStatus = false }) { playWithStatus(WatchStatus.valueOf(it)) }
    }
}
