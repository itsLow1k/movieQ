package ru.movieq.tv.ui.settings

import ru.movieq.tv.ui.common.phonePortrait
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.TvSwitchIndicator
import ru.movieq.tv.ui.common.isTvConfirmKey
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvRow

internal enum class SettingsSection(val title: String) {
    ACCOUNT("Источник поиска"),
    CURSOR("Курсор"),
    TORR_SERVER("TorrServer"),
    SEARCH("Поиск и история"),
    NETWORK("Сеть"),
    ADVANCED("Дополнительно")
}

internal class SettingsRows(
    private val sourceMode: () -> SourceSearchMode,
    private val selectedSection: () -> SettingsSection
) {
    private val lastFocusedSetting = mutableMapOf<SettingsSection, String>()
    private val settingFocus = mutableMapOf<String, FocusRequester>()
    val doneButtonFocus = FocusRequester()
    private class ScrollAnchor { var coordinates: LayoutCoordinates? = null }
    private data class GroupScrollAnchor(val firstRow: String, val anchor: ScrollAnchor)
    private val localGroupScrollAnchor = staticCompositionLocalOf<GroupScrollAnchor?> { null }
    val localScrollViewport = staticCompositionLocalOf { 0f }
    private fun rowOrder(section: SettingsSection): List<String> = when (section) {
        SettingsSection.ACCOUNT -> when (sourceMode()) {
            SourceSearchMode.JACRED -> listOf("jacRedUrl")
            SourceSearchMode.RUTOR -> listOf("rutorOrigin", "pages", "mode")
            SourceSearchMode.HD_REZKA -> listOf("hdRezkaLogin", "hdRezkaOrigin", "hdRezkaHidePremium",
                "hdRezkaHidePremiumTranslations", "hdRezkaAutoNext") + ru.movieq.tv.data.settings.HdRezkaFeature.entries.map { it.key }
            SourceSearchMode.HTML -> listOf("domain", "login", "cookies", "pages", "mode")
        }
        SettingsSection.TORR_SERVER -> listOf("server", "serverApp", "package", "timeout")
        SettingsSection.SEARCH -> buildList {
            if (sourceMode() != SourceSearchMode.HD_REZKA) {
                addAll(listOf("sort", "results", "posterEnabled", "posterProvider", "posterTmdb", "posterKinopoisk"))
            }
            addAll(listOf("history", "queries", "clear", "clearNow", "recent", "files"))
        }
        SettingsSection.CURSOR -> listOf("cursorStep", "cursorAcceleration", "cursorSpeed", "cursorDelay", "cursorReset")
        SettingsSection.ADVANCED -> listOf("appUpdate", "terms", "newYear", "logs")
        SettingsSection.NETWORK -> listOf("proxyMode", "proxyAddress", "proxyAuth")
    }

    fun enterSection(section: SettingsSection) {
        val firstId = rowOrder(section).first()
        val target = lastFocusedSetting[section]?.let(settingFocus::get)
            ?: settingFocus["${section.name}:$firstId"]
            ?: settingFocus.entries.firstOrNull { it.key.startsWith("${section.name}:") }?.value
        target?.let { runCatching { it.requestFocus() } }
    }

    fun focus(section: SettingsSection, id: String) {
        settingFocus["${section.name}:$id"]?.requestFocus()
    }

    fun restoreFocus(section: SettingsSection, fallback: String) {
        val target = lastFocusedSetting[section]?.let(settingFocus::get)
            ?: settingFocus["${section.name}:$fallback"]
        target?.requestFocus()
    }

    @Composable
    fun SettingRow(
        id: String,
        title: String,
        value: String = "",
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        checked: Boolean? = null,
        opensExternal: Boolean = false,
        onClick: () -> Unit
    ) {
        val section = selectedSection()
        val key = section.name + ":" + id
        val focus = remember(key) { FocusRequester() }
        DisposableEffect(key, enabled) {
            if (enabled) settingFocus[key] = focus
            onDispose { if (settingFocus[key] === focus) settingFocus.remove(key) }
        }
        var focused by remember { mutableStateOf(false) }
        val groupAnchor = localGroupScrollAnchor.current
        val rowRequester = remember { BringIntoViewRequester() }
        val rowAnchor = remember { ScrollAnchor() }
        val viewportHeight = localScrollViewport.current
        LaunchedEffect(focused) {
            if (focused) {
                // Request one region after focus relocation is scheduled. Losing focus cancels it.
                withFrameNanos { }
                val row = rowAnchor.coordinates?.takeIf { it.isAttached } ?: return@LaunchedEffect
                val heading = groupAnchor?.takeIf { id == it.firstRow }?.anchor?.coordinates?.takeIf { it.isAttached }
                val headingTop = heading?.let { row.localPositionOf(it, Offset.Zero).y }
                val top = settingsRevealTop(headingTop, row.size.height.toFloat(), viewportHeight)
                rowRequester.bringIntoView(Rect(0f, top, row.size.width.toFloat(), row.size.height.toFloat()))
            }
        }
        Row(modifier.fillMaxWidth().bringIntoViewRequester(rowRequester)
            .onGloballyPositioned { rowAnchor.coordinates = it }.focusRequester(focus)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) lastFocusedSetting[section] = key
            }
            .heightIn(min = 52.dp)
            .tvRow(focused, TvScreenColors.panelTop)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .onPreviewKeyEvent {
                if (enabled && (it.key == Key.DirectionDown || it.key == Key.DirectionUp)) {
                    if (it.type == KeyEventType.KeyDown) {
                        val rows = rowOrder(section)
                        val index = rows.indexOf(id)
                        val candidates = if (it.key == Key.DirectionDown) rows.drop(index + 1)
                            else rows.take(index).asReversed()
                        val target = candidates.firstNotNullOfOrNull { next -> settingFocus[section.name + ":" + next] }
                        if (target != null) target.requestFocus()
                        else if (it.key == Key.DirectionUp) doneButtonFocus.requestFocus()
                    }
                    true
                } else if (enabled && it.key.isTvConfirmKey()) {
                    if (it.type == KeyEventType.KeyUp) onClick()
                    true
                } else false
            }
            .then(if (checked == null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                else Modifier.toggleable(checked, enabled = enabled, role = Role.Switch) { onClick() })
            .padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val textColor = if (focused) TvScreenColors.onFocus else color(AppColors.TEXT_PRIMARY)
            val valueColor = if (focused) TvScreenColors.onFocus.copy(alpha = .8f) else color(AppColors.TEXT_SECONDARY)
            if (phonePortrait()) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    TvScreenLabel(title, 16, textColor, weight = FontWeight.Medium)
                    if (value.isNotBlank()) TvScreenLabel(value, 14, valueColor, maxLines = 3)
                }
            } else {
                TvScreenLabel(title, 17, textColor, Modifier.weight(1.25f), weight = FontWeight.Medium, maxLines = 2)
                if (value.isNotBlank()) {
                    TvScreenLabel(value, 16, valueColor, Modifier.weight(1f), maxLines = 2, align = TextAlign.End)
                }
            }
            if (checked == null) {
                TvScreenLabel(if (opensExternal) "↗" else "›", 22, valueColor, Modifier.width(14.dp), align = TextAlign.Center)
            } else {
                TvSwitchIndicator(checked, focused)
            }
        }
    }

    @Composable
    fun Group(title: String, firstRow: String, content: @Composable ColumnScope.() -> Unit) {
        val header = remember { ScrollAnchor() }
        CompositionLocalProvider(localGroupScrollAnchor provides GroupScrollAnchor(firstRow, header)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 5.dp)
                    .onGloballyPositioned { header.coordinates = it },
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvScreenLabel(title, 15, TvScreenColors.accent, weight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f).height(1.dp).background(TvScreenColors.divider))
                }
                content()
            }
        }
    }

}

@Composable
internal fun SettingsText(text: String, modifier: Modifier = Modifier, maxLines: Int = 3) =
    TvScreenLabel(text, 15, color(AppColors.TEXT_SECONDARY), modifier = modifier, maxLines = maxLines)

private fun color(value: Int): Color = Color(value)
