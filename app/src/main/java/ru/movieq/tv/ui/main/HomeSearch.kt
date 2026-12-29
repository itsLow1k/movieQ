package ru.movieq.tv.ui.main

import ru.movieq.tv.ui.common.phoneScroll
import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.touchDevice
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.StateFlow
import ru.movieq.tv.R
import ru.movieq.tv.ui.common.TvActionButton
import ru.movieq.tv.ui.common.isTvConfirmKey
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.SearchUiState
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvField
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.theme.tvPanel

internal class HomeSearch(
    private val authState: StateFlow<AuthUiState>,
    private val searchState: StateFlow<SearchUiState>,
    private val focus: HomeFocus,
    private val callback: MainScreenView.Callback,
    private val onUserInteraction: () -> Unit,
    private val hideKeyboard: () -> Unit,
    private val requestComposeFocus: (FocusRequester) -> Unit
) {
    private var query by mutableStateOf(searchState.value.query)
    private var voiceState by mutableStateOf(VoiceSearchController.State.IDLE)
    val voiceActive get() = voiceState != VoiceSearchController.State.IDLE
    private var pendingVoiceFocus by mutableStateOf<FocusRequester?>(null)
    private var queryHistoryVisible by mutableStateOf(false)


    @Composable
    fun SearchForm(
        search: SearchUiState,
        recoveryAvailable: Boolean,
        compact: Boolean,
        afterHistory: FocusRequester?,
        buttonsUp: FocusRequester
    ) {
        val searchEnabled = !search.inProgress && voiceState == VoiceSearchController.State.IDLE
        val downTarget = when {
            searchEnabled && search.history.isNotEmpty() -> focus.queryTarget(search.history.size)
            else -> afterHistory
        }
        val buttonDown = if (searchEnabled && search.history.isNotEmpty()) focus.historyMoreFocusRequester else downTarget
        LaunchedEffect(pendingVoiceFocus, voiceState, search.inProgress, searchEnabled) {
            val target = pendingVoiceFocus ?: return@LaunchedEffect
            if (voiceState != VoiceSearchController.State.IDLE || search.inProgress) return@LaunchedEffect
            // The enabled buttons and their focus targets must be applied before requesting focus.
            withFrameNanos { }
            if (target === focus.searchButtonFocusRequester && !searchEnabled) focus.searchInputFocusRequester.requestFocus()
            else target.requestFocus()
            pendingVoiceFocus = null
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SearchInput(
                modifier = Modifier.weight(1f).height(54.dp)
                    .focusRequester(focus.searchInputFocusRequester)
                    .focusProperties {
                        left = focus.sourceSelectorFocusRequester
                        right = focus.voiceButtonFocusRequester
                        up = focus.sourceSelectorFocusRequester
                    },
                nextFocusRequester = focus.voiceButtonFocusRequester,
                downFocusRequester = downTarget
            )
            VoiceSearchButton(
                Modifier.size(52.dp).focusRequester(focus.voiceButtonFocusRequester)
                    .onFocusChanged { if (it.isFocused) focus.lastSearch = focus.voiceButtonFocusRequester }
                    .focusProperties {
                        left = if (voiceActive) focus.sourceSelectorFocusRequester else focus.searchInputFocusRequester
                        if (searchEnabled) right = focus.searchButtonFocusRequester
                        up = buttonsUp
                        buttonDown?.let { down = it }
                    },
                enabled = !search.inProgress
            ) {
                hideKeyboard()
                callback.onVoiceSearchRequested()
            }
            HomeButton(
                if (search.inProgress) "Поиск…" else "Искать",
                Modifier.width(if (phonePortrait()) 52.dp else if (compact) 104.dp else 144.dp).height(54.dp).focusRequester(focus.searchButtonFocusRequester)
                    .onFocusChanged { if (it.isFocused) focus.lastSearch = focus.searchButtonFocusRequester }
                    .focusProperties {
                        right = FocusRequester.Cancel
                        left = focus.voiceButtonFocusRequester
                        up = if (recoveryAvailable) focus.serverAppFocusRequester else buttonsUp
                        buttonDown?.let { down = it }
                    },
                primary = true,
                icon = if (phonePortrait()) HomeIcon.SEARCH else null,
                iconOnly = phonePortrait(),
                enabled = searchEnabled,
                onClick = { requestSearch() }
            )
        }
    }

    @Composable
    private fun SearchInput(
        modifier: Modifier = Modifier,
        nextFocusRequester: FocusRequester,
        downFocusRequester: FocusRequester?
    ) {

        if (voiceState != VoiceSearchController.State.IDLE) {
            VoiceSearchStatus(modifier)
            return
        }
        var editing by remember { mutableStateOf(false) }
        var focused by remember { mutableStateOf(false) }
        val keyboardController = LocalSoftwareKeyboardController.current
        val focusManager = LocalFocusManager.current
        val selectionColors = remember {
            TextSelectionColors(
                handleColor = TvScreenColors.accent,
                backgroundColor = TvScreenColors.accent.copy(alpha = 0.32f)
            )
        }
        fun finishInputAndSearch() {
            editing = false
            requestSearch(hideKeyboardBeforeSearch = false)
            hideKeyboard()
        }

        fun leaveInputFocus(): Boolean {
            editing = false
            hideKeyboard()
            nextFocusRequester.requestFocus()
            return true
        }

        fun moveDown(): Boolean {
            editing = false
            hideKeyboard()
            if (downFocusRequester != null) downFocusRequester.requestFocus()
            else focusManager.moveFocus(FocusDirection.Down)
            return true
        }

        fun startEditing(): Boolean {
            editing = true
            keyboardController?.show()
            return true
        }

        fun focusSource(): Boolean {
            editing = false
            hideKeyboard()
            focus.sourceSelectorFocusRequester.requestFocus()
            return true
        }

        CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
            BasicTextField(
                value = query,
                onValueChange = { setSearchQuery(it) },
                readOnly = !touchDevice() && !editing,
                singleLine = true,
                textStyle = TextStyle(color = color(AppColors.TEXT_PRIMARY), fontSize = 20.sp),
                cursorBrush = SolidColor(TvScreenColors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { finishInputAndSearch() }),
                modifier = modifier
                    .testTag("search-input")
                    .onFocusChanged {
                        focused = it.isFocused
                        if (focused) focus.lastSearch = focus.searchInputFocusRequester
                    }
                    .tvField(focused, focusedWidth = 3.dp)
                    .padding(horizontal = 18.dp, vertical = 10.dp)
                    .onPreviewKeyEvent {
                        when {
                            it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp -> focusSource()
                            it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft && !editing -> focusSource()
                            it.type == KeyEventType.KeyUp && it.key.isTvConfirmKey() && !editing -> startEditing()
                            it.type == KeyEventType.KeyUp && it.key.isTvConfirmKey() -> {
                                finishInputAndSearch()
                                true
                            }
                            it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown -> moveDown()
                            it.type == KeyEventType.KeyDown && isLeaveSearchInputKey(it.key) -> leaveInputFocus()

                            else -> false
                        }
                    },
                decorationBox = { inner ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!phonePortrait()) HomeGlyph(HomeIcon.SEARCH, if (focused) TvScreenColors.accent else color(AppColors.TEXT_MUTED))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) HomeLabel(if (phonePortrait()) "Что ищем?" else "Фильм или сериал", if (phonePortrait()) 16 else 19, color(AppColors.TEXT_SECONDARY), maxLines = 1)
                            inner()
                        }
                    }
                }
            )
        }
    }

    @Composable
    fun HistoryPreview(search: SearchUiState, enabled: Boolean, compact: Boolean, dense: Boolean, afterHistory: FocusRequester?) {
        val history = search.history
        if (history.isEmpty()) return
        val titleAbove = compact && enabled
        Column(Modifier.fillMaxWidth().testTag("history-preview").revealHomeRow(spaceAbove = 76.dp)
            .focusProperties { afterHistory?.let { down = it } }
            .padding(vertical = if (dense) 0.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (titleAbove) {
                HomeLabel("Последние запросы:", 17, color(AppColors.TEXT_PRIMARY), weight = FontWeight.SemiBold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!titleAbove) {
                    HomeLabel("Последние запросы:", 17, color(AppColors.TEXT_PRIMARY),
                        modifier = if (enabled) Modifier else Modifier.weight(1f),
                        weight = FontWeight.SemiBold, maxLines = 1)
                }
                if (enabled) {
                    Row(Modifier.weight(1f).phoneScroll(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        history.take(focus.historyItems.size).forEachIndexed { index, item ->
                            HomeButton(item, (if (phonePortrait()) Modifier else Modifier.weight(1f, fill = false)).height(44.dp)
                                .focusRequester(focus.historyItems[index])
                                .onFocusChanged { if (it.isFocused) focus.lastHistory = focus.historyItems[index] }
                                .focusProperties {
                                    left = focus.historyItems.getOrNull(index - 1) ?: FocusRequester.Cancel
                                    right = focus.historyItems.getOrNull(index + 1)?.takeIf { index + 1 < history.size }
                                        ?: focus.historyMoreFocusRequester
                                },
                                outlined = true) {
                                if (authState.value.ruTrackerSearchAvailable) {
                                    setSearchQuery(item)
                                    callback.onHistoryQuerySelected(item)
                                }
                            }
                        }
                    }
                }
                HomeButton("Все запросы", Modifier.height(44.dp).focusRequester(focus.historyMoreFocusRequester)
                    .onFocusChanged { if (it.isFocused) focus.lastHistory = focus.historyMoreFocusRequester }
                    .focusProperties {
                        right = FocusRequester.Cancel
                        if (enabled && !voiceActive && !search.inProgress) up = focus.searchButtonFocusRequester
                        left = if (enabled) focus.historyItems[minOf(history.size, focus.historyItems.size) - 1]
                            else FocusRequester.Cancel
                    },
                    outlined = true, icon = HomeIcon.LIBRARY) {
                    onUserInteraction()
                    hideKeyboard()
                    queryHistoryVisible = true
                }
            }
        }
    }

    fun closeHistoryIfShowing(): Boolean {
        if (!queryHistoryVisible) return false
        closeQueryHistory()
        return true
    }

    fun clearPendingVoiceFocus() {
        pendingVoiceFocus = null
    }

    fun focusSearchButton() {
        pendingVoiceFocus = focus.searchButtonFocusRequester
    }

    @Composable
    fun HistoryDialogIfOpen(history: List<String>, enabled: Boolean) {
        if (queryHistoryVisible) QueryHistoryDialog(history, enabled)
    }

    private fun closeQueryHistory() {
        queryHistoryVisible = false
        requestComposeFocus(if (searchState.value.history.isNotEmpty()) focus.historyMoreFocusRequester else
            if (authState.value.ruTrackerReady && authState.value.ruTrackerSearchAvailable) focus.searchInputFocusRequester else focus.settingsButtonFocusRequester)
    }

    @Composable
    private fun QueryHistoryDialog(history: List<String>, enabled: Boolean) {
        val close = remember { FocusRequester() }
        var confirming by remember { mutableStateOf(false) }
        Dialog(onDismissRequest = { if (confirming) confirming = false else closeQueryHistory() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            LaunchedEffect(confirming, history.isEmpty()) { close.requestFocus() }
            Column(Modifier.width(620.dp).heightIn(max = 450.dp)
                .tvDialogPanel().padding(TvLayout.panelPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (confirming) {
                        HomeLabel("Очистить историю запросов?", 20, color(AppColors.TEXT_PRIMARY), Modifier.weight(1f))
                        TvActionButton("Отмена", Modifier.focusRequester(close)) { confirming = false }
                    } else {
                        HomeLabel("Последние запросы:", 22, color(AppColors.TEXT_PRIMARY), Modifier.weight(1f))
                        TvActionButton("Закрыть", Modifier.focusRequester(close), onClick = ::closeQueryHistory)
                    }
                }
                if (confirming) {
                    HomeLabel("Все запросы будут удалены. Библиотека и избранное сохранятся.", 16, color(AppColors.TEXT_SECONDARY))
                    HomeButton("Удалить все запросы", Modifier.height(48.dp)) {
                        confirming = false
                        callback.onClearHistoryRequested()
                    }
                    return@Column
                }
                if (history.isEmpty()) HomeLabel("Запросов пока нет", 16, color(AppColors.TEXT_SECONDARY))
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("query-history-list"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(history) { item ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                HomeButton(item, Modifier.heightIn(min = 44.dp), enabled = enabled, textMaxLines = 2, outlined = true) {
                                    queryHistoryVisible = false
                                    setSearchQuery(item)
                                    callback.onHistoryQuerySelected(item)
                                }
                            }
                            TvActionButton("Удалить") { callback.onRemoveHistoryQuery(item) }
                        }
                    }
                }
                HomeButton("Очистить историю", Modifier.height(44.dp), enabled = history.isNotEmpty()) { confirming = true }
            }
        }
    }

    @Composable
    private fun VoiceSearchStatus(modifier: Modifier) {
        Row(
            modifier = modifier
                .tvPanel(TvScreenColors.selected)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val transition = rememberInfiniteTransition(label = "voiceDots")
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(3) { index ->
                    val pulse by transition.animateFloat(
                        initialValue = 0.3f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(500),
                            repeatMode = RepeatMode.Reverse,
                            initialStartOffset = StartOffset(index * 160)
                        ),
                        label = "voiceDot$index"
                    )
                    Box(Modifier.size(7.dp).graphicsLayer {
                        alpha = pulse
                        translationY = -4.dp.toPx() * pulse
                    }.background(TvScreenColors.accent, CircleShape))
                }
            }
            HomeLabel(
                when (voiceState) {
                    VoiceSearchController.State.STARTING -> "Включаю микрофон…"
                    VoiceSearchController.State.PROCESSING -> "Распознаю речь…"
                    else -> "Произнесите запрос…"
                },
                20, color(AppColors.TEXT_PRIMARY), modifier = Modifier.weight(1f)
            )
            HomeLabel("Назад — отмена", 13, color(AppColors.TEXT_SECONDARY))
        }
    }

    @Composable
    private fun VoiceSearchButton(modifier: Modifier = Modifier, enabled: Boolean, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        Box(
            modifier = modifier
                .background(
                    when {
                        focused -> TvScreenColors.focus
                        voiceState != VoiceSearchController.State.IDLE -> TvScreenColors.selected
                        else -> TvScreenColors.field
                    },
                    CircleShape
                )
                .border(1.dp, if (focused) Color.Transparent else TvScreenColors.divider, CircleShape)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = if (voiceState == VoiceSearchController.State.IDLE) "Голосовой поиск" else "Отменить голосовой ввод" }
                .onKeyEvent {
                    if (enabled && it.type == KeyEventType.KeyUp && it.key.isTvConfirmKey()) {
                        onClick()
                        true
                    } else false
                }
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (voiceState == VoiceSearchController.State.IDLE) {
                Image(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(23.dp),
                    colorFilter = ColorFilter.tint(if (focused) TvScreenColors.onFocus else color(AppColors.TEXT_PRIMARY)))
            } else {
                Box(Modifier.size(14.dp).background(if (focused) TvScreenColors.onFocus else TvScreenColors.accent, RoundedCornerShape(3.dp)))
            }
        }
    }

    private fun requestSearch(hideKeyboardBeforeSearch: Boolean = true) {
        if (!authState.value.ruTrackerSearchAvailable) return
        if (hideKeyboardBeforeSearch) hideKeyboard()
        callback.onSearchRequested(query.trim())
    }

    fun setSearchQuery(query: String?) {
        this.query = query.orEmpty()
        callback.onSearchQueryChanged(this.query)
    }
    fun restoreSourceQuery(value: String) {
        pendingVoiceFocus = null
        query = value
    }

    fun setVoiceSearchState(state: VoiceSearchController.State) {
        if (state != VoiceSearchController.State.IDLE) pendingVoiceFocus = null
        voiceState = state
    }
    fun focusVoiceButton() { pendingVoiceFocus = focus.voiceButtonFocusRequester }

    private fun isLeaveSearchInputKey(key: Key): Boolean =
        key == Key.DirectionRight

    private fun color(value: Int): Color = Color(value)
}
