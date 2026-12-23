package ru.movieq.tv.ui.main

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
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.movieq.tv.data.TorrentLibraryEntry
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenHeader
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.theme.tvPanel

internal class TorrentLibraryNavigation {
    var favoritesOnly by mutableStateOf(false)
    var lastIndex by mutableIntStateOf(0)
    var selectedId by mutableStateOf<String?>(null)
    val listState = LazyListState()
}

@Composable
internal fun TorrentLibraryDialog(
    entries: List<TorrentLibraryEntry>, loading: Boolean, navigation: TorrentLibraryNavigation,
    onOpen: (TorrentItem) -> Unit, onFavorite: (TorrentItem) -> Unit,
    onRemove: (TorrentItem) -> Unit, onDismiss: () -> Unit
) {
    var removal by remember { mutableStateOf<TorrentLibraryEntry?>(null) }
    val filtered = if (navigation.favoritesOnly) entries.filter { it.favorite } else entries
    val ids = filtered.map { it.id }
    val requesters = remember(ids) { ids.map { FocusRequester() } }
    val allTab = remember { FocusRequester() }
    val favoritesTab = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    val listFocus = remember { FocusRequester() }
    val detailsFocus = remember { FocusRequester() }
    val activeTab = if (navigation.favoritesOnly) favoritesTab else allTab
    val selected = filtered.firstOrNull { it.id == navigation.selectedId }
        ?: filtered.getOrNull(navigation.lastIndex.coerceAtMost(filtered.lastIndex))

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.tvScreen(), verticalArrangement = Arrangement.spacedBy(TvLayout.screenGap)) {
            TvScreenHeader("Библиотека", "Закрыть", Modifier.focusRequester(close)
                .focusProperties { down = activeTab }, onClose = onDismiss)
            Column(Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvScreenButton("Все (${entries.size})", Modifier.height(46.dp).focusRequester(allTab)
                        .focusProperties {
                            up = close
                            right = favoritesTab
                            if (filtered.isNotEmpty()) down = listFocus
                        },
                        sectionSelected = !navigation.favoritesOnly) {
                        navigation.favoritesOnly = false
                        navigation.lastIndex = 0
                        navigation.selectedId = null
                    }
                    TvScreenButton("Избранное (${entries.count { it.favorite }})", Modifier.height(46.dp)
                        .focusRequester(favoritesTab).focusProperties {
                            up = close
                            left = allTab
                            if (filtered.isNotEmpty()) down = listFocus
                        },
                        sectionSelected = navigation.favoritesOnly) {
                        navigation.favoritesOnly = true
                        navigation.lastIndex = 0
                        navigation.selectedId = null
                    }
                }
                if (loading) {
                    TvScreenLabel("Обновление истории…", 15, TvScreenColors.accent)
                } else if (filtered.isEmpty()) {
                    val message = if (navigation.favoritesOnly)
                        "В избранном пока пусто. Удерживайте OK на результате поиска, чтобы закрепить его."
                    else "Здесь появятся открытые раздачи и видео."
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TvScreenLabel(message, 17, Color(AppColors.TEXT_SECONDARY))
                    }
                }
                if (selected != null) BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val compact = maxWidth < 610.dp
                    val list: @Composable (Modifier) -> Unit = { modifier ->
                        LazyColumn(
                            modifier.testTag("torrent-library-list").focusRequester(listFocus).focusRestorer().focusGroup(),
                            state = navigation.listState, verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(filtered, key = { _, entry -> entry.id }) { index, entry ->
                                TvScreenButton(
                                    entry.item.title, Modifier.fillMaxWidth().height(62.dp)
                                        .focusRequester(requesters[index]).onFocusChanged {
                                            if (it.isFocused) {
                                                navigation.lastIndex = index
                                                navigation.selectedId = entry.id
                                            }
                                        }.focusProperties {
                                            if (index == 0) up = activeTab
                                            right = detailsFocus
                                            if (compact && index == filtered.lastIndex) down = detailsFocus
                                        },
                                    sectionSelected = entry.id == selected.id, caption = entry.item.source.label,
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
        LaunchedEffect(ids, navigation.favoritesOnly) {
            withFrameNanos { }
            if (requesters.isEmpty()) {
                activeTab.requestFocus()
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

    removal?.let { entry ->
        val isVideo = entry.item.source == TorrentSource.HD_REZKA
        val cancel = remember { FocusRequester() }
        Dialog(onDismissRequest = { removal = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth(.85f)
                .tvDialogPanel().padding(TvLayout.panelPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TvScreenLabel(if (isVideo) "Удалить видео из истории?" else "Удалить торрент?", 26,
                    Color(AppColors.TEXT_PRIMARY), weight = FontWeight.SemiBold)
                TvScreenLabel(entry.item.title, 17, Color(AppColors.TEXT_PRIMARY))
                TvScreenLabel(if (isVideo) "Запись и отметка избранного будут удалены."
                    else "Запись, отметка избранного и локальный файл будут удалены. Данные в TorrServe останутся.",
                    15, Color(AppColors.TEXT_SECONDARY))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TvScreenButton("Оставить", Modifier.height(46.dp).focusRequester(cancel)) { removal = null }
                    TvScreenButton(if (isVideo) "Удалить видео" else "Удалить торрент", Modifier.height(46.dp)) {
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
    onOpen: () -> Unit, onFavorite: () -> Unit, onRemove: () -> Unit
) {
    val details = listOfNotNull(
        entry.item.source.label, entry.item.episode?.label,
        entry.storage.label.takeIf(String::isNotEmpty), "★ Избранное".takeIf { entry.favorite }
    ).joinToString(" · ")
    val returnToList = Modifier.focusProperties {
        if (compact) up = listFocus else left = listFocus
    }
    Column(modifier.testTag("library-details").tvPanel(TvScreenColors.panelTop)
        .padding(if (compact) 10.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TvScreenLabel(entry.item.title, if (compact) 19 else 26, TvScreenColors.text,
            weight = FontWeight.SemiBold, maxLines = 2)
        TvScreenLabel(details, 14, TvScreenColors.secondaryText, maxLines = 2)
        if (compact) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TvScreenButton("Открыть", Modifier.weight(1f).height(44.dp).focusRequester(detailsFocus)
                    .then(returnToList), primary = true, onClick = onOpen)
                TvScreenButton(if (entry.favorite) "Убрать" else "В избранное",
                    Modifier.weight(1.2f).height(44.dp).then(returnToList), onClick = onFavorite)
                TvScreenButton("Удалить", Modifier.weight(1f).height(44.dp).then(returnToList), onClick = onRemove)
            }
        } else {
            Spacer(Modifier.height(6.dp))
            TvScreenButton("Открыть", Modifier.fillMaxWidth().height(46.dp).focusRequester(detailsFocus)
                .then(returnToList), primary = true, onClick = onOpen)
            TvScreenButton(if (entry.favorite) "Убрать из избранного" else "В избранное",
                Modifier.fillMaxWidth().height(46.dp).then(returnToList), onClick = onFavorite)
            TvScreenButton("Удалить", Modifier.fillMaxWidth().height(46.dp).then(returnToList), onClick = onRemove)
        }
    }
}
