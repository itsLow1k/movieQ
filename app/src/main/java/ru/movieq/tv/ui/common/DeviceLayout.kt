package ru.movieq.tv.ui.common

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.theme.TvLayout

// Some TV boxes report normal UI mode. Keep Leanback devices on the remote layout.
@Suppress("DEPRECATION")
internal fun Context.isTouchDevice(config: Configuration = resources.configuration) =
    config.uiMode and Configuration.UI_MODE_TYPE_MASK != Configuration.UI_MODE_TYPE_TELEVISION &&
        config.touchscreen != Configuration.TOUCHSCREEN_NOTOUCH &&
        !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
        !packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION)

@Composable
internal fun touchDevice(): Boolean {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    return remember(context, config) { context.isTouchDevice(config) }
}

@Composable
internal fun phonePortrait() = touchDevice() &&
    LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT

@Composable
internal fun Modifier.phoneScroll() =
    if (phonePortrait()) horizontalScroll(rememberScrollState()) else this

@Composable
internal fun Modifier.touchInsets() =
    if (touchDevice()) safeDrawingPadding() else this

@Composable
internal fun NavigationPanels(
    modifier: Modifier,
    tabs: @Composable () -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    if (phonePortrait()) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().phoneScroll(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tabs()
            }
            content(Modifier.weight(1f).fillMaxWidth())
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(TvLayout.columnGap)) {
            Column(Modifier.width(TvLayout.navigationWidth).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp)) { tabs() }
            content(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun DetailPanels(
    modifier: Modifier,
    gap: androidx.compose.ui.unit.Dp,
    sideWidth: androidx.compose.ui.unit.Dp? = null,
    content: @Composable (Modifier, Modifier) -> Unit
) {
    if (phonePortrait()) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content(Modifier.weight(1.5f).fillMaxWidth(), Modifier.weight(1f).fillMaxWidth())
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (sideWidth != null) {
                content(Modifier.weight(1f).fillMaxHeight(), Modifier.width(sideWidth).fillMaxHeight())
            } else {
                content(Modifier.weight(1.5f), Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}
