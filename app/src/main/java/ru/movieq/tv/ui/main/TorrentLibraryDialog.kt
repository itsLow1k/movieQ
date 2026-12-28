package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.phoneScroll
import java.text.Collator
import java.util.Locale
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.LibraryFolder
import ru.movieq.tv.data.TorrentLibraryEntry
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenHeader
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.settings.Choice
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.theme.tvPanel

internal enum class LibrarySection(val label: String, val watchStatus: WatchStatus? = null) {
    ALL("Все"), FAVORITES("Избранное"), WATCHING("Смотрю", WatchStatus.WATCHING),
    WATCHED("Просмотрено", WatchStatus.WATCHED);

    fun includes(entry: TorrentLibraryEntry) = when (this) {
        ALL -> true
        FAVORITES -> entry.favorite
        else -> entry.watchStatus == watchStatus
    }
}

internal enum class LibrarySort(val label: String, val shortLabel: String) {
    DEFAULT("По умолчанию", "Сортировка"), NAME("По названию", "По названию"),
    YEAR("По году, сначала новые", "По году");

    fun apply(entries: List<TorrentLibraryEntry>): List<TorrentLibraryEntry> {
        if (this == DEFAULT) return entries
        val collator = Collator.getInstance(Locale.forLanguageTag("ru"))
        val byTitle = Comparator<TorrentLibraryEntry> { first, second ->
            collator.compare(first.item.title, second.item.title)
        }
        return entries.sortedWith(if (this == NAME) byTitle
            else compareByDescending<TorrentLibraryEntry> { it.item.releaseYear }.then(byTitle))
    }
}

private const val ALL_GENRES = ""
private const val NO_GENRE = "—"
private fun TorrentLibraryEntry.genreLabels() = item.genres.split(',', ';').map(String::trim).filter(String::isNotEmpty)

internal class TorrentLibraryNavigation {
    var section by mutableStateOf(LibrarySection.ALL)
    var folderId by mutableStateOf<String?>(null)
    var genre by mutableStateOf(ALL_GENRES)
    var sort by mutableStateOf(LibrarySort.DEFAULT)
    var lastIndex by mutableIntStateOf(0)
    var selectedId by mutableStateOf<String?>(null)
    val listState = LazyListState()

    fun clearSelection() {
        lastIndex = 0
        selectedId = null
    }
}

@Composable
internal fun TorrentLibraryDialog(
    entries: List<TorrentLibraryEntry>, folders: List<LibraryFolder>, loading: Boolean,
    navigation: TorrentLibraryNavigation, changed: () -> Unit,
    onOpen: (TorrentItem) -> Unit, onFavorite: (TorrentItem) -> Unit,
    onRemove: (TorrentItem) -> Unit, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val library = remember { AppPreferences(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var removal by remember { mutableStateOf<TorrentLibraryEntry?>(null) }
    var managingItem by remember { mutableStateOf<TorrentItem?>(null) }
    var choosingFolder by remember { mutableStateOf(false) }
    var choosingGenre by remember { mutableStateOf(false) }
    var choosingSort by remember { mutableStateOf(false) }
    var editingFolder by remember { mutableStateOf(false) }
    var folderToEdit by remember { mutableStateOf<LibraryFolder?>(null) }
    var folderToRemove by remember { mutableStateOf<LibraryFolder?>(null) }
    val activeFolder = folders.firstOrNull { it.id == navigation.folderId }
    val sectionEntries = remember(entries, activeFolder, navigation.section) {
        entries.filter { if (activeFolder != null) activeFolder.id in it.folderIds else navigation.section.includes(it) }
    }
    val genres = remember(entries) {
        entries.flatMap { it.genreLabels() }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    }
    val filtered = remember(sectionEntries, navigation.genre, navigation.sort) {
        navigation.sort.apply(sectionEntries.filter {
            when (navigation.genre) {
                ALL_GENRES -> true
                NO_GENRE -> it.genreLabels().isEmpty()
                else -> it.genreLabels().any { genre -> genre.equals(navigation.genre, ignoreCase = true) }
            }
        })
    }
    val ids = remember(filtered) { filtered.map { it.id } }
    val requesters = remember(ids) { ids.map { FocusRequester() } }
    val tabs = remember { LibrarySection.entries.associateWith { FocusRequester() } }
    val foldersButton = remember { FocusRequester() }
    val genreButton = remember { FocusRequester() }
    val sortButton = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    val detailsFocus = remember { FocusRequester() }
    val activeTab = tabs.getValue(navigation.section)
    var initialized by remember { mutableStateOf(false) }
    var focusedTab by remember { mutableStateOf<LibrarySection?>(null) }
    var lastTab by remember { mutableStateOf(navigation.section) }
    var listUp by remember(navigation.genre, activeFolder?.id) {
        mutableStateOf(if (navigation.genre != ALL_GENRES) genreButton else foldersButton)
    }
    val sortUp = if (lastTab == LibrarySection.WATCHING) lastTab else LibrarySection.WATCHED
    val selected = filtered.firstOrNull { it.id == navigation.selectedId }
        ?: filtered.getOrNull(navigation.lastIndex.coerceAtMost(filtered.lastIndex))

    val listFocus = requesters.getOrNull(filtered.indexOf(selected)) ?: FocusRequester.Default

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.tvScreen(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TvScreenHeader("Библиотека", "Закрыть", Modifier.focusRequester(close)
                .focusProperties { down = activeTab }, onClose = onDismiss)
            Column(Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.phoneScroll(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibrarySection.entries.forEach { section ->
                        val count = entries.count(section::includes)
                        TvScreenButton("${section.label} ($count)", (if (phonePortrait()) Modifier.widthIn(min = 100.dp, max = 200.dp) else Modifier.weight(1f)).height(48.dp)
                            .focusRequester(tabs.getValue(section))
                            .onFocusChanged {
                                if (it.isFocused && initialized) {
                                    focusedTab = section
                                    lastTab = section
                                    if (activeFolder != null || navigation.section != section) {
                                        navigation.section = section
                                        navigation.folderId = null
                                        navigation.clearSelection()
                                    }
                                } else if (focusedTab == section) {
                                    focusedTab = null
                                }
                            }
                            .focusProperties {
                                up = close
                                down = when (section) {
                                    LibrarySection.ALL -> foldersButton
                                    LibrarySection.FAVORITES -> genreButton
                                    else -> sortButton
                                }
                            }, sectionSelected = activeFolder == null && section == navigation.section) {
                            if (activeFolder == null && section == navigation.section && selected != null) {
                                listFocus.requestFocus()
                                return@TvScreenButton
                            }
                            navigation.section = section
                            navigation.folderId = null
                            navigation.clearSelection()
                        }
                    }
                }
                Row(Modifier.phoneScroll(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvScreenButton(activeFolder?.name ?: "Папки", (if (phonePortrait()) Modifier.widthIn(min = 100.dp, max = 200.dp) else Modifier.weight(1f)).height(48.dp)
                        .focusRequester(foldersButton).onFocusChanged { if (it.isFocused) listUp = foldersButton }.focusProperties {
                            up = tabs.getValue(LibrarySection.ALL)
                            if (selected != null) down = listFocus
                        }, sectionSelected = activeFolder != null, showDisclosure = true) { choosingFolder = true }
                    TvScreenButton(when (navigation.genre) {
                        ALL_GENRES -> "Жанры"
                        NO_GENRE -> "Без жанра"
                        else -> navigation.genre
                    }, (if (phonePortrait()) Modifier.widthIn(min = 100.dp, max = 200.dp) else Modifier.weight(1f)).height(48.dp).focusRequester(genreButton).onFocusChanged { if (it.isFocused) listUp = genreButton }.focusProperties {
                        up = tabs.getValue(LibrarySection.FAVORITES)
                        if (selected != null) down = listFocus
                    }, sectionSelected = navigation.genre != ALL_GENRES, showDisclosure = true) { choosingGenre = true }
                    TvScreenButton(navigation.sort.shortLabel, (if (phonePortrait()) Modifier.widthIn(min = 100.dp, max = 200.dp) else Modifier.weight(1f)).height(48.dp)
                        .focusRequester(sortButton).onFocusChanged { if (it.isFocused) listUp = sortButton }.focusProperties {
                            up = tabs.getValue(sortUp)
                            if (selected != null) down = listFocus
                        }, sectionSelected = navigation.sort != LibrarySort.DEFAULT, showDisclosure = true) { choosingSort = true }
                }
                if (filtered.isEmpty()) {
                    val message = when {
                        loading -> "Загружаю библиотеку…"
                        navigation.genre != ALL_GENRES -> "В этом разделе нет записей с выбранным жанром."
                        activeFolder != null -> "Добавляйте записи в папку через «В библиотеку»."
                        navigation.section == LibrarySection.FAVORITES -> "Добавляйте записи в избранное из карточки."
                        navigation.section.watchStatus != null -> "Отметьте видео из карточки или при открытии раздачи."
                        else -> "Здесь появятся открытые и сохранённые видео."
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TvScreenLabel(message, 17, Color(AppColors.TEXT_SECONDARY))
                    }
                }
                if (selected != null) BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val compact = maxWidth < 610.dp
                    val list: @Composable (Modifier) -> Unit = { modifier ->
                        LazyColumn(
                            modifier.testTag("torrent-library-list").focusGroup(),
                            state = navigation.listState, verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(filtered, key = { _, entry -> entry.id }) { index, entry ->
                                TvScreenButton(
                                    entry.item.title, Modifier.fillMaxWidth().height(64.dp)
                                        .focusRequester(requesters[index]).onFocusChanged {
                                            if (it.isFocused) {
                                                navigation.lastIndex = index
                                                navigation.selectedId = entry.id
                                            }
                                        }.focusProperties {
                                            if (index == 0) up = listUp
                                            right = detailsFocus
                                            if (compact && index == filtered.lastIndex) down = detailsFocus
                                        },
                                    sectionSelected = entry.id == selected.id, caption = listOfNotNull(
                                        "★".takeIf { entry.favorite }, entry.item.source.label,
                                        entry.item.releaseYear.takeIf { it > 0 }?.toString(), entry.watchStatus?.label).joinToString(" · "),
                                    showDisclosure = true, onClick = {
                                        navigation.lastIndex = index
                                        navigation.selectedId = entry.id
                                        onOpen(entry.item)
                                    }
                                )
                            }
                        }
                    }
                    val details: @Composable (Modifier) -> Unit = { modifier ->
                        LibraryDetails(selected, compact, modifier, detailsFocus, listFocus,
                            onOpen = { onOpen(selected.item) },
                            onFavorite = { onFavorite(selected.item) },
                            onManage = { managingItem = selected.item },
                            onRemove = { removal = selected })
                    }
                    if (compact) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            list(Modifier.weight(1f).fillMaxWidth())
                            details(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            list(Modifier.weight(1f).fillMaxHeight())
                            details(Modifier.widthIn(min = 260.dp, max = 370.dp).fillMaxWidth(.44f).fillMaxHeight())
                        }
                    }
                }
            }
        }
        LaunchedEffect(ids, navigation.section, activeFolder?.id, navigation.genre, navigation.sort) {
            if (focusedTab != null) {
                if (requesters.isNotEmpty()) navigation.listState.scrollToItem(0)
                return@LaunchedEffect
            }
            withFrameNanos { }
            initialized = true
            if (requesters.isEmpty()) {
                (if (activeFolder != null || navigation.genre != ALL_GENRES) listUp else activeTab).requestFocus()
            } else {
                val index = ids.indexOf(navigation.selectedId).takeIf { it >= 0 }
                    ?: navigation.lastIndex.coerceIn(requesters.indices)
                if (navigation.listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                    navigation.listState.scrollToItem(index)
                    withFrameNanos { }
                }
                requesters[index].requestFocus()
            }
        }
    }

    managingItem?.let { item ->
        LibraryItemDialog(item, scope, changed) { managingItem = null }
    }
    if (choosingFolder) {
        val options = folders.map { Choice(it.name, it.id) } + Choice("Создать папку", "new") +
            if (activeFolder != null) listOf(Choice("Переименовать папку", "rename"), Choice("Удалить папку", "delete"))
            else emptyList()
        LibraryChoices("Папки", "", activeFolder?.id.orEmpty(), options, { choosingFolder = false }) {
            when (it) {
                "new", "rename" -> {
                    folderToEdit = if (it == "rename") activeFolder else null
                    editingFolder = true
                }
                "delete" -> folderToRemove = activeFolder
                else -> {
                    navigation.folderId = it
                    navigation.clearSelection()
                }
            }
        }
    }
    if (editingFolder) {
        LibraryFolderEditor(folderToEdit, folders, close = { editingFolder = false }) { name ->
            val id = folderToEdit?.id
            scope.launch {
                libraryOperation(context, "Не удалось сохранить папку") { library.saveFolder(id, name) }?.let {
                    navigation.folderId = it
                    if (id == null) navigation.clearSelection()
                    changed()
                }
            }
        }
    }
    folderToRemove?.let { folder ->
        LibraryChoices("Удалить папку?", folder.name, "cancel",
            listOf(Choice("Оставить", "cancel"), Choice("Удалить папку", "delete")), { folderToRemove = null }) {
            if (it == "delete") scope.launch {
                if (libraryOperation(context, "Не удалось удалить папку") { library.removeFolder(folder.id) } != null) {
                    navigation.folderId = null
                    navigation.clearSelection()
                    changed()
                }
            }
        }
    }
    if (choosingGenre) {
        val options = listOf(Choice("Все жанры", ALL_GENRES), Choice("Без жанра", NO_GENRE)) +
            genres.map { Choice(it, it) }
        LibraryChoices("Жанры", "", navigation.genre, options, { choosingGenre = false }) {
            navigation.genre = it
            navigation.clearSelection()
        }
    }
    if (choosingSort) {
        LibraryChoices("Сортировка", "", navigation.sort.name, LibrarySort.entries.map { Choice(it.label, it.name) },
            { choosingSort = false }) { navigation.sort = LibrarySort.valueOf(it) }
    }

    removal?.let { entry ->
        val isVideo = entry.item.source == TorrentSource.HD_REZKA
        val cancel = remember { FocusRequester() }
        Dialog(onDismissRequest = { removal = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth(.85f)
                .tvDialogPanel().padding(TvLayout.panelPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TvScreenLabel(if (isVideo) "Удалить видео из библиотеки?" else "Удалить торрент?", 26,
                    Color(AppColors.TEXT_PRIMARY), weight = FontWeight.SemiBold)
                TvScreenLabel(entry.item.title, 17, Color(AppColors.TEXT_PRIMARY))
                TvScreenLabel(if (isVideo) "Видео будет удалено из всех разделов и папок."
                    else "Раздача будет удалена из всех разделов и папок вместе с локальным файлом. Данные в TorrServe останутся.",
                    15, Color(AppColors.TEXT_SECONDARY))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TvScreenButton("Оставить", Modifier.height(48.dp).focusRequester(cancel)) { removal = null }
                    TvScreenButton(if (isVideo) "Удалить видео" else "Удалить торрент", Modifier.height(48.dp)) {
                        removal = null
                        onRemove(entry.item)
                    }
                }
            }
            LaunchedEffect(entry.id) { cancel.requestFocus() }
        }
    }
}

@Composable
private fun LibraryDetails(
    entry: TorrentLibraryEntry, compact: Boolean, modifier: Modifier,
    detailsFocus: FocusRequester, listFocus: FocusRequester,
    onOpen: () -> Unit, onFavorite: () -> Unit, onManage: () -> Unit, onRemove: () -> Unit
) {
    val details = listOfNotNull(
        entry.item.source.label, entry.item.episode?.label,
        entry.storage.label.takeIf(String::isNotEmpty), "★ Избранное".takeIf { entry.favorite }, entry.watchStatus?.label
    ).joinToString(" · ")
    val returnToList = Modifier.focusProperties {
        if (compact) up = listFocus else left = listFocus
    }
    Column(modifier.testTag("library-details").tvPanel(TvScreenColors.panelTop)
        .padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        TvScreenLabel(entry.item.title, if (compact) 19 else 21, TvScreenColors.text,
            weight = FontWeight.SemiBold, maxLines = 2)
        TvScreenLabel(details, 14, TvScreenColors.secondaryText, maxLines = 2)
        if (compact) {
            Row(Modifier.phoneScroll(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                TvScreenButton("Открыть", (if (phonePortrait()) Modifier else Modifier.weight(1f)).height(42.dp).focusRequester(detailsFocus)
                    .then(returnToList), primary = true, onClick = onOpen)
                TvScreenButton(if (entry.favorite) "Убрать" else "В избранное",
                    (if (phonePortrait()) Modifier else Modifier.weight(1.2f)).height(42.dp).then(returnToList), onClick = onFavorite)
                TvScreenButton("Статус и папки", (if (phonePortrait()) Modifier else Modifier.weight(1.2f)).height(42.dp).then(returnToList), onClick = onManage)
                TvScreenButton("Удалить", (if (phonePortrait()) Modifier else Modifier.weight(1f)).height(42.dp).then(returnToList), onClick = onRemove)
            }
        } else {
            Spacer(Modifier.weight(1f))
            TvScreenButton("Открыть", Modifier.fillMaxWidth().height(42.dp).focusRequester(detailsFocus)
                .then(returnToList), primary = true, onClick = onOpen)
            TvScreenButton(if (entry.favorite) "Убрать из избранного" else "В избранное",
                Modifier.fillMaxWidth().height(42.dp).then(returnToList), onClick = onFavorite)
            TvScreenButton("Статус и папки", Modifier.fillMaxWidth().height(42.dp).then(returnToList), onClick = onManage)
            TvScreenButton("Удалить", Modifier.fillMaxWidth().height(42.dp).then(returnToList), onClick = onRemove)
        }
    }
}
