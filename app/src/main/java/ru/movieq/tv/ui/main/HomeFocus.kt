package ru.movieq.tv.ui.main

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize

// Reveal the label and the whole row together, after the child has requested its own bounds.
@Composable
internal fun Modifier.revealHomeRow(spaceAbove: Dp = 0.dp): Modifier {
    val inset = with(LocalDensity.current) { spaceAbove.toPx() }
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(focused, size, inset) {
        if (focused && size != IntSize.Zero) {
            withFrameNanos { }
            requester.bringIntoView(Rect(0f, -inset, size.width.toFloat(), size.height.toFloat()))
        }
    }
    return bringIntoViewRequester(requester).onSizeChanged { size = it }
        .onFocusChanged { focused = it.hasFocus }.focusGroup()
}

internal class HomeFocus {
    val sourceSelectorFocusRequester = FocusRequester()
    val settingsButtonFocusRequester = FocusRequester()
    val challengeButtonFocusRequester = FocusRequester()
    val serverAppFocusRequester = FocusRequester()
    val helpButtonFocusRequester = FocusRequester()
    val searchInputFocusRequester = FocusRequester()
    val searchButtonFocusRequester = FocusRequester()
    val voiceButtonFocusRequester = FocusRequester()
    val resumeResultsFocusRequester = FocusRequester()
    val historyItems = List(3) { FocusRequester() }
    var lastHistory by mutableStateOf<FocusRequester?>(null)
    var lastSearch by mutableStateOf<FocusRequester?>(null)
    var lastRecent by mutableStateOf<FocusRequester?>(null)

    // The input leads to a query. Returning from a shelf may also restore “Все запросы”.
    fun queryTarget(count: Int): FocusRequester =
        lastHistory?.takeIf { historyItems.indexOf(it) in 0 until count } ?: historyItems.first()

    fun historyTarget(count: Int, enabled: Boolean): FocusRequester =
        if (!enabled || lastHistory == historyMoreFocusRequester) historyMoreFocusRequester else queryTarget(count)

    val libraryButtonFocusRequester = FocusRequester()
    val recentShelfFocusRequester = FocusRequester()
    val continueWatchingFocusRequester = FocusRequester()
    val historyMoreFocusRequester = FocusRequester()
}
