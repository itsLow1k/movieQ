package ru.movieq.tv.ui.hdrezka

import ru.movieq.tv.ui.common.touchInsets
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.delay
import ru.movieq.tv.ui.common.TvSwitchIndicator
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel
import ru.movieq.tv.ui.theme.tvRow

internal const val HDREZKA_SEEK_STEP = 10_000L
private const val TRANSPORT_SEEK_STEP = 30_000L
private const val SEEK_REPEAT_INTERVAL_MS = 140L
private const val VOLUME_STEP_PERCENT = 5
private const val TIMELINE = -1
private const val TRANSPORT = -2

private fun seekIncrement(heldMs: Long): Long = when {
    heldMs < 3_000 -> HDREZKA_SEEK_STEP
    heldMs < 5_000 -> 30_000L
    heldMs < 8_000 -> 60_000L
    else -> 90_000L
}

internal data class PlaybackAdjustment(
    val label: String,
    val values: List<String>,
    val current: Int,
    val toggle: Boolean = false,
    val apply: (Int) -> Unit
)

internal class QuickSeekFeedback(val forward: Boolean, val position: Long)

internal enum class PlaybackCommand(val title: String, val episode: Boolean = false) {
    PREVIOUS("Предыдущая серия", episode = true), REWIND("Назад на 30 секунд"),
    TOGGLE("Воспроизвести"), FORWARD("Вперёд на 30 секунд"), NEXT("Следующая серия", episode = true),
    VOLUME("Громкость"), SETTINGS("Настройки");

    fun label(playing: Boolean) = if (this == TOGGLE && playing) "Пауза" else title
}

internal class HdRezkaRemoteControls(
    private val player: Player,
    initialVolumePercent: Int,
    initialShowVolume: Boolean,
    private val saveVolume: (Int) -> Unit
) {
    var visible by mutableStateOf(false)
        private set
    var row by mutableIntStateOf(TIMELINE)
        private set
    var command by mutableStateOf(PlaybackCommand.TOGGLE)
        private set
    var settingsOpen by mutableStateOf(false)
        private set
    var volumeEditing by mutableStateOf(false)
        private set
    var volumePercent by mutableIntStateOf(initialVolumePercent)
        private set
    var showVolume by mutableStateOf(initialShowVolume)
        private set
    val canChangeVolume: Boolean get() = player.isCommandAvailable(Player.COMMAND_SET_VOLUME)
    var seekTarget by mutableStateOf<Long?>(null)
        private set
    var quickSeekFeedback by mutableStateOf<QuickSeekFeedback?>(null)
        private set
    var seekStep by mutableLongStateOf(HDREZKA_SEEK_STEP)
        private set
    private var lastSeekTickAt = 0L
    var actionCount by mutableIntStateOf(0)
        private set
    var pending by mutableStateOf<Pair<String, Int>?>(null)
        private set

    fun open(adjustments: Boolean = false) {
        clearQuickSeekFeedback()
        settingsOpen = false
        volumeEditing = false
        visible = true
        row = if (adjustments) 0 else TIMELINE
        actionCount++
    }

    fun resetTransportSelection() {
        command = PlaybackCommand.TOGGLE
        volumeEditing = false
    }

    fun updateVolumeVisibility(visible: Boolean) {
        showVolume = visible
        if (!visible && command == PlaybackCommand.VOLUME) {
            command = PlaybackCommand.SETTINGS
            volumeEditing = false
        }
    }

    fun availableCommands(episodeActions: Map<PlaybackCommand, () -> Unit>) =
        PlaybackCommand.entries.filter { command ->
            (!command.episode || command in episodeActions) && (command != PlaybackCommand.VOLUME || showVolume)
        }

    fun back() {
        when {
            volumeEditing -> volumeEditing = false
            pending != null -> pending = null
            settingsOpen -> {
                settingsOpen = false
                row = TRANSPORT
                command = PlaybackCommand.SETTINGS
            }
            row != TIMELINE -> row = TIMELINE
            seekTarget != null -> seekTarget = null
            else -> visible = false
        }
        actionCount++
    }

    fun dismiss() {
        clearQuickSeekFeedback()
        settingsOpen = false
        volumeEditing = false
        visible = false
        row = TIMELINE
        seekTarget = null
        pending = null
    }

    fun clearQuickSeekFeedback() {
        quickSeekFeedback = null
    }

    fun applyPending(adjustments: List<PlaybackAdjustment>) {
        val (label, index) = pending ?: return
        pending = null
        val adjustment = adjustments.firstOrNull { it.label == label } ?: return
        if (index in adjustment.values.indices && index != adjustment.current) adjustment.apply(index)
    }

    fun activate(action: PlaybackCommand, changingStream: Boolean, episodeActions: Map<PlaybackCommand, () -> Unit>) {
        actionCount++
        if (changingStream) return
        seekTarget = null
        if (action != PlaybackCommand.VOLUME) volumeEditing = false
        when (action) {
            PlaybackCommand.TOGGLE -> togglePlayback()
            PlaybackCommand.PREVIOUS, PlaybackCommand.NEXT -> episodeActions[action]?.invoke()
            PlaybackCommand.REWIND -> skip(-TRANSPORT_SEEK_STEP)
            PlaybackCommand.FORWARD -> skip(TRANSPORT_SEEK_STEP)
            PlaybackCommand.VOLUME -> if (showVolume && canChangeVolume) {
                pending = null
                row = TRANSPORT
                command = PlaybackCommand.VOLUME
                volumeEditing = !volumeEditing
            }
            PlaybackCommand.SETTINGS -> {
                settingsOpen = true
                pending = null
                visible = true
                row = 0
            }
        }
    }

    fun handle(
        event: KeyEvent, adjustments: List<PlaybackAdjustment>, changingStream: Boolean,
        episodeActions: Map<PlaybackCommand, () -> Unit>
    ): Boolean {
        val key = event.keyCode
        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Unit
            else -> return false
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.isCanceled) return true
        actionCount++
        val firstPress = event.repeatCount == 0
        when (key) {
            KeyEvent.KEYCODE_MENU -> if (firstPress) {
                if (settingsOpen) { back(); return true }
                if (visible && row >= 0) back() else {
                    seekTarget = null
                    open(adjustments = true)
                }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (firstPress && !changingStream) togglePlayback()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (firstPress && !changingStream) player.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (firstPress && !changingStream) player.pause()
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (firstPress) {
                val action = if (key == KeyEvent.KEYCODE_MEDIA_NEXT) PlaybackCommand.NEXT else PlaybackCommand.PREVIOUS
                activate(action, changingStream, episodeActions)
            }
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (!changingStream && canSeek() &&
                (firstPress || event.eventTime - lastSeekTickAt >= SEEK_REPEAT_INTERVAL_MS)) {
                seekStep = seekIncrement(event.eventTime - event.downTime)
                lastSeekTickAt = event.eventTime
                val step = if (key == KeyEvent.KEYCODE_MEDIA_REWIND) -seekStep else seekStep
                seekTarget = null
                skip(step)
                if (!visible) open()
            }
            else -> {
                if (!visible) {
                    when (key) {
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (!changingStream && (firstPress || event.eventTime - lastSeekTickAt >= SEEK_REPEAT_INTERVAL_MS)) {
                                val forward = key == KeyEvent.KEYCODE_DPAD_RIGHT
                                val delta = if (forward) HDREZKA_SEEK_STEP else -HDREZKA_SEEK_STEP
                                skip(delta)?.let { position ->
                                    lastSeekTickAt = event.eventTime
                                    quickSeekFeedback = QuickSeekFeedback(forward, position)
                                }
                            }
                        }
                        else -> if (firstPress) open(adjustments = key == KeyEvent.KEYCODE_DPAD_DOWN)
                    }
                    return true
                }
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (!changingStream) applyPending(adjustments)
                        volumeEditing = false
                        val direction = if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        row = (row + direction).coerceIn(if (settingsOpen) 0 else TRANSPORT, adjustments.lastIndex)
                        if (row != TIMELINE) seekTarget = null
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val direction = if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                        if (volumeEditing) {
                            if (!changingStream && canChangeVolume) changeVolume(direction)
                        } else if (row == TRANSPORT) {
                            val commands = availableCommands(episodeActions)
                            val index = commands.indexOf(command).takeIf { it >= 0 } ?: commands.indexOf(PlaybackCommand.TOGGLE)
                            command = commands[(index + direction).coerceIn(commands.indices)]
                        } else if (!changingStream && row == TIMELINE && canSeek()) {
                            if (firstPress || event.eventTime - lastSeekTickAt >= SEEK_REPEAT_INTERVAL_MS) {
                                seekStep = if (firstPress) HDREZKA_SEEK_STEP else seekIncrement(event.eventTime - event.downTime)
                                lastSeekTickAt = event.eventTime
                                seekTarget = ((seekTarget ?: player.currentPosition) + direction * seekStep)
                                    .coerceIn(0L, player.duration)
                            }
                        } else if (!changingStream) adjustments.getOrNull(row)?.takeIf { it.values.size > 1 }?.let {
                            if (it.toggle) {
                                val value = if (direction > 0) 1 else 0
                                if (value != it.current) it.apply(value)
                            } else {
                                val index = pending?.takeIf { pending -> pending.first == it.label }?.second ?: it.current
                                pending = it.label to (index + direction).mod(it.values.size)
                            }
                        }
                    }
                    else -> if (row == TRANSPORT && command in listOf(PlaybackCommand.REWIND, PlaybackCommand.FORWARD)) {
                        if (!changingStream && (firstPress || event.eventTime - lastSeekTickAt >= SEEK_REPEAT_INTERVAL_MS)) {
                            seekStep = seekIncrement(event.eventTime - event.downTime).coerceAtLeast(TRANSPORT_SEEK_STEP)
                            lastSeekTickAt = event.eventTime
                            skip(if (command == PlaybackCommand.REWIND) -seekStep else seekStep)
                        }
                    } else if (firstPress) {
                        if (row == TRANSPORT) {
                            val action = command.takeIf { it in availableCommands(episodeActions) } ?: PlaybackCommand.TOGGLE
                            activate(action, changingStream, episodeActions)
                        } else if (row >= 0) {
                            if (!changingStream) {
                                val adjustment = adjustments.getOrNull(row)
                                when {
                                    adjustment?.toggle == true -> adjustment.apply(1 - adjustment.current)
                                    settingsOpen && pending == null && adjustment != null && adjustment.values.size > 1 ->
                                        adjustment.apply((adjustment.current + 1) % adjustment.values.size)
                                    pending == null && adjustment?.values?.size == 1 -> adjustment.apply(0)
                                    else -> applyPending(adjustments)
                                }
                            }
                        } else {
                            val target = seekTarget
                            if (target == null && !changingStream) togglePlayback()
                            else if (target != null && !changingStream && canSeek()) {
                                player.seekTo(target)
                                seekTarget = null
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    fun seekToFraction(fraction: Float) {
        if (!canSeek()) return
        actionCount++
        seekTarget = null
        player.seekTo((player.duration * fraction.coerceIn(0f, 1f)).toLong())
    }

    fun changeVolume(direction: Int) {
        actionCount++
        val next = (volumePercent + direction * VOLUME_STEP_PERCENT).coerceIn(0, 100)
        if (next == volumePercent) return
        player.volume = next / 100f
        volumePercent = next
        saveVolume(next)
    }

    private fun canSeek() = player.isCurrentMediaItemSeekable && player.duration > 0 &&
        player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

    private fun skip(delta: Long): Long? {
        if (!canSeek()) return null
        val target = (player.currentPosition + delta).coerceIn(0L, player.duration)
        player.seekTo(target)
        return target
    }

    private fun togglePlayback() {
        when {
            player.playbackState == Player.STATE_ENDED -> {
                player.seekToDefaultPosition()
                player.play()
            }
            player.playWhenReady -> player.pause()
            else -> player.play()
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun HdRezkaPlaybackOverlay(
    title: String, currentStream: String, controls: HdRezkaRemoteControls, player: Player,
    adjustments: List<PlaybackAdjustment>, changingStream: Boolean, episodeActions: Map<PlaybackCommand, () -> Unit>,
    status: String?, modifier: Modifier = Modifier,
    fullscreen: Boolean? = null, onFullscreenChange: (Boolean) -> Unit = {}
) {
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    var duration by remember(player) { mutableLongStateOf(player.duration) }
    var buffered by remember(player) { mutableLongStateOf(player.bufferedPosition) }
    var playing by remember(player) { mutableStateOf(player.playWhenReady) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration
            buffered = player.bufferedPosition
            playing = player.playWhenReady
            delay(200)
        }
    }
    LaunchedEffect(controls.actionCount, controls.row, controls.seekTarget, controls.volumeEditing, playing) {
        if (controls.row < 0 && controls.seekTarget == null && !controls.volumeEditing && playing) {
            delay(5_000)
            controls.dismiss()
        }
    }
    val target = controls.seekTarget
    val touch = fullscreen != null
    val transportFocused = !touch && controls.row == TRANSPORT
    val timelineFocused = !touch && controls.row == TIMELINE
    val accent = TvScreenColors.accent
    val secondary = TvScreenColors.secondaryText
    val adjustmentsVisible = !touch && controls.row >= 0
    val gradientMidpoint = TvScreenColors.background.copy(alpha = if (adjustmentsVisible) .38f else .60f)
    val gradientBottom = if (adjustmentsVisible) TvScreenColors.background.copy(alpha = .55f) else TvScreenColors.videoPanel
    Box(modifier.touchInsets().testTag("hdrezka-playback-overlay")) {
        if (!controls.settingsOpen && fullscreen != null) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(
                listOf(TvScreenColors.videoPanel, Color.Transparent)
            )).padding(horizontal = 12.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        TrackText(title, 17, weight = FontWeight.SemiBold)
                        TrackText(currentStream, 13, color = secondary)
                    }
                    Box(Modifier.size(48.dp).testTag("hdrezka-transport-settings")
                        .semantics { contentDescription = "Настройки" }
                        .clickable(enabled = !changingStream, role = Role.Button) {
                            controls.activate(PlaybackCommand.SETTINGS, changingStream, episodeActions)
                        }, contentAlignment = Alignment.Center) {
                        TransportIcon(PlaybackCommand.SETTINGS, playing, Color.White)
                    }
                    FullscreenButton(fullscreen) { onFullscreenChange(!fullscreen) }
                }
                status?.let { TrackText(it, 14, color = accent, lines = 2) }
            }
        }
        if (!controls.settingsOpen) Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(
                Brush.verticalGradient(
                    0f to Color.Transparent, .27f to gradientMidpoint, 1f to gradientBottom
                )
            ).padding(horizontal = if (touch) 12.dp else 36.dp).padding(top = if (touch) 12.dp else 27.dp, bottom = if (touch) 6.dp else 21.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (!touch) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TrackText(title, 22, Modifier.weight(1.6f), weight = FontWeight.SemiBold)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    TrackText(currentStream, 14, color = secondary)
                }
            }
            val commands = controls.availableCommands(episodeActions)
            val focusedCommand = controls.command.takeIf { it in commands } ?: PlaybackCommand.TOGGLE
            Row(
                Modifier.fillMaxWidth().padding(vertical = if (touch) 0.dp else 4.dp).testTag("hdrezka-transport"),
                horizontalArrangement = if (touch) Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    else Arrangement.spacedBy(14.dp)
            ) {
                commands.forEach { action ->
                    val volume = action == PlaybackCommand.VOLUME
                    if (touch && (volume || action == PlaybackCommand.SETTINGS)) return@forEach
                    if (volume || (action == PlaybackCommand.SETTINGS && !controls.showVolume)) Spacer(Modifier.weight(1f))
                    val focused = transportFocused && action == focusedCommand
                    val editing = volume && controls.volumeEditing
                    val enabled = !changingStream && (!volume || controls.canChangeVolume)
                    val label = action.label(playing)
                    val surface = when {
                        editing -> accent
                        focused -> TvScreenColors.focus
                        volume || action == PlaybackCommand.TOGGLE -> TvScreenColors.selected.copy(alpha = .78f)
                        else -> TvScreenColors.background.copy(alpha = .38f)
                    }
                    val foreground = when {
                        !enabled -> secondary.copy(alpha = .55f)
                        editing || focused -> TvScreenColors.onFocus
                        action == PlaybackCommand.TOGGLE -> accent
                        else -> TvScreenColors.text
                    }
                    val buttonSize = if (touch) 48.dp else 44.dp
                    Box(
                        Modifier.size(width = if (volume) 120.dp else buttonSize, height = buttonSize)
                            .testTag("hdrezka-transport-${action.name.lowercase()}")
                            .semantics {
                                selected = focused
                                contentDescription = label
                                if (volume) stateDescription = "${controls.volumePercent}%"
                            }
                            .background(surface, CircleShape)
                            .focusProperties { canFocus = false }
                            .clickable(enabled = enabled, role = Role.Button) {
                                controls.activate(action, changingStream, episodeActions)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (volume) VolumeIndicator(controls.volumePercent, foreground)
                        else TransportIcon(action, playing, foreground)
                    }
                }
            }
            if (touch && (controls.showVolume || duration > 0)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (duration > 0) {
                        TrackText("${playbackTime(target ?: position)} / ${playbackTime(duration)}", 13,
                            Modifier.weight(1f), color = Color.White)
                    }
                    if (controls.showVolume) TouchVolume(controls)
                }
            }
            if (duration > 0) {
                val cursorFraction = animateFloatAsState(
                    targetValue = ((target ?: position).toDouble() / duration).coerceIn(0.0, 1.0).toFloat(),
                    animationSpec = if (target == null) snap() else tween(115, easing = LinearEasing),
                    label = "seek cursor"
                )
                Canvas(
                    Modifier.fillMaxWidth().height(if (touch) 40.dp else 24.dp).testTag("hdrezka-playback-timeline")
                        .then(if (touch && !changingStream) Modifier.pointerInput(controls) {
                            detectTapGestures { point ->
                                val inset = 10.dp.toPx()
                                controls.seekToFraction((point.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))
                            }
                        } else Modifier)
                        .semantics { selected = timelineFocused; contentDescription = "Шкала воспроизведения" }
                        .background(if (timelineFocused) accent.copy(alpha = .10f) else Color.Transparent,
                            RoundedCornerShape(8.dp))
                        .then(if (timelineFocused) Modifier.border(1.dp, accent.copy(alpha = .4f), RoundedCornerShape(8.dp))
                        else Modifier)
                ) {
                    val inset = 10.dp.toPx()
                    val railWidth = (size.width - 2 * inset).coerceAtLeast(0f)
                    fun xAt(value: Long) = inset + (value.toDouble() / duration).coerceIn(0.0, 1.0).toFloat() * railWidth
                    fun line(color: Color, start: Long, end: Long, thickness: Float = 3.dp.toPx()) {
                        if (start != end) drawLine(color, Offset(xAt(start), center.y), Offset(xAt(end), center.y),
                            thickness, StrokeCap.Round)
                    }
                    line(if (timelineFocused) accent.copy(alpha = .42f) else Color.White.copy(alpha = .26f),
                        0, duration, if (timelineFocused) 4.dp.toPx() else 3.dp.toPx())
                    line(Color.White.copy(alpha = .49f), 0, buffered)
                    line(Color.White.copy(alpha = .94f), 0, position)
                    val head = Offset(xAt(position), center.y)
                    drawCircle(if (timelineFocused && target == null) accent else Color.White,
                        (if (timelineFocused) 5.dp else 3.dp).toPx(), head)
                    if (target != null) {
                        val cursor = Offset(inset + cursorFraction.value * railWidth, center.y)
                        drawLine(accent.copy(alpha = .65f), head, cursor, 4.dp.toPx(), StrokeCap.Round)
                        drawCircle(accent.copy(alpha = .22f), 7.dp.toPx(), cursor)
                        drawCircle(accent, 4.dp.toPx(), cursor)
                    }
                }
                if (!touch) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TrackText("${playbackTime(target ?: position)} / ${playbackTime(duration)}", 15,
                        color = if (target != null) accent else Color.White, weight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace)
                    if (target != null && controls.seekStep > HDREZKA_SEEK_STEP) {
                        TrackText("Шаг ${controls.seekStep / 1_000} с", 13, color = accent)
                    }
                    Spacer(Modifier.weight(1f))
                    val hint = when {
                        target != null -> "OK — перейти"
                        controls.row >= 0 -> "↑ Шкала   ← → Значение"
                        controls.volumeEditing -> "← → Громкость   OK — готово"
                        transportFocused -> "OK ${focusedCommand.label(playing)}   ↓ Шкала"
                        else -> "← → Перемотка   ↑ Управление   ↓ Настройки"
                    }
                    TrackText(hint, 13, color = secondary)
                }
            }
            if (adjustmentsVisible) PlaybackAdjustmentRows(adjustments, controls, secondary, enabled = !changingStream, touch = touch)
        }
        if (!touch && !controls.settingsOpen && status != null) {
            TrackText(status, 14,
                Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                    .background(TvScreenColors.scrim, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                color = accent, lines = 2
            )
        }
        if (controls.settingsOpen) {
            Column(
                Modifier.align(Alignment.CenterEnd).padding(horizontal = if (touch) 8.dp else TvLayout.screenHorizontal).width(340.dp)
                    .tvPanel(TvScreenColors.videoPanel).padding(if (touch) 12.dp else TvLayout.panelPadding).testTag("hdrezka-side-settings"),
                verticalArrangement = Arrangement.spacedBy(if (touch) 4.dp else 18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TrackText("Настройки", 22, Modifier.weight(1f), weight = FontWeight.SemiBold)
                    if (touch) TrackText("Готово", 16, Modifier.clickable { controls.back() }.padding(12.dp), color = accent)
                }
                PlaybackAdjustmentRows(adjustments, controls, secondary, enabled = !changingStream, touch = touch)
                if (!touch) TrackText("↑↓  Выбор   ·   ←→ или OK  Изменить", 13, color = secondary, lines = 2)
                status?.let { TrackText(it, 14, color = accent, lines = 2) }
            }
        }
    }
}

@Composable
private fun FullscreenButton(fullscreen: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).testTag("hdrezka-fullscreen")
        .semantics { contentDescription = if (fullscreen) "Выйти из полноэкранного режима" else "На весь экран" }
        .clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(24.dp)) {
            val unit = size.width / 24f
            for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) {
                val corner = center + Offset(x * unit, y * unit) * (if (fullscreen) 3f else 9f)
                val arm = unit * (if (fullscreen) 6f else -6f)
                drawLine(Color.White, corner, corner + Offset(x * arm, 0f), 2 * unit, StrokeCap.Square)
                drawLine(Color.White, corner, corner + Offset(0f, y * arm), 2 * unit, StrokeCap.Square)
            }
        }
    }
}

@Composable
private fun TouchVolume(controls: HdRezkaRemoteControls) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (step in listOf(-1, 1)) {
            if (step == 1) TrackText("${controls.volumePercent}%", 13, color = Color.White)
            Box(Modifier.size(48.dp).semantics {
                contentDescription = if (step < 0) "Убавить громкость" else "Прибавить громкость"
            }.clickable(enabled = controls.canChangeVolume, role = Role.Button) {
                controls.changeVolume(step)
            }, contentAlignment = Alignment.Center) {
                TrackText(if (step < 0) "−" else "+", 22, color = Color.White)
            }
        }
    }
}

@Composable
private fun VolumeIndicator(percent: Int, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TransportIcon(PlaybackCommand.VOLUME, playing = false, color = color)
        Canvas(Modifier.width(30.dp).height(8.dp)) {
            val strokeWidth = 3.dp.toPx()
            val start = Offset(strokeWidth / 2, center.y)
            val end = Offset(size.width - strokeWidth / 2, center.y)
            drawLine(color.copy(alpha = color.alpha * .32f), start, end, strokeWidth, StrokeCap.Round)
            if (percent > 0) {
                val level = start.x + (end.x - start.x) * (percent / 100f)
                drawLine(color, start, Offset(level, center.y), strokeWidth, StrokeCap.Round)
            }
        }
        TrackText("$percent%", 13, Modifier.width(36.dp), color = color, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun TransportIcon(action: PlaybackCommand, playing: Boolean, color: Color) {
    Canvas(Modifier.size(24.dp)) {
        fun triangle(base: Float, tip: Float, top: Float = .21f, bottom: Float = .79f) {
            drawPath(Path().apply {
                moveTo(base * size.width, top * size.height)
                lineTo(tip * size.width, (top + bottom) * .5f * size.height)
                lineTo(base * size.width, bottom * size.height)
                close()
            }, color)
        }
        fun bar(left: Float, width: Float) {
            drawRect(color, Offset(left * size.width, .21f * size.height), Size(width * size.width, .58f * size.height))
        }
        when (action) {
            PlaybackCommand.PREVIOUS -> {
                bar(.17f, .1f)
                triangle(.81f, .35f)
            }
            PlaybackCommand.REWIND -> {
                triangle(.51f, .07f)
                triangle(.93f, .49f)
            }
            PlaybackCommand.TOGGLE -> if (playing) {
                bar(.25f, .16f)
                bar(.59f, .16f)
            } else triangle(.28f, .81f, .15f, .85f)
            PlaybackCommand.FORWARD -> {
                triangle(.07f, .51f)
                triangle(.49f, .93f)
            }
            PlaybackCommand.NEXT -> {
                triangle(.19f, .65f)
                bar(.73f, .1f)
            }
            PlaybackCommand.VOLUME -> {
                val unit = size.width / 24f
                drawPath(Path().apply {
                    moveTo(3 * unit, 9 * unit)
                    lineTo(7 * unit, 9 * unit)
                    lineTo(12 * unit, 5 * unit)
                    lineTo(12 * unit, 19 * unit)
                    lineTo(7 * unit, 15 * unit)
                    lineTo(3 * unit, 15 * unit)
                    close()
                }, color)
                for (radius in listOf(5f, 9f)) {
                    drawArc(color, startAngle = -42f, sweepAngle = 84f, useCenter = false,
                        topLeft = Offset((12f - radius) * unit, (12f - radius) * unit),
                        size = Size(2 * radius * unit, 2 * radius * unit),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * unit, cap = StrokeCap.Round))
                }
            }
            PlaybackCommand.SETTINGS -> {
                val radius = size.minDimension * .3f
                drawCircle(color, radius, style = androidx.compose.ui.graphics.drawscope.Stroke(size.width * .1f))
                repeat(8) { tooth ->
                    val angle = tooth * Math.PI / 4
                    val direction = Offset(kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
                    drawLine(color, center + direction * radius, center + direction * (radius * 1.4f),
                        size.width * .13f, StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun PlaybackAdjustmentRows(
    adjustments: List<PlaybackAdjustment>, controls: HdRezkaRemoteControls, secondary: Color, enabled: Boolean, touch: Boolean
) {
    val list = rememberLazyListState()
    LaunchedEffect(controls.row, adjustments.size) {
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == controls.row }
        if (controls.row in adjustments.indices && (item == null ||
                item.offset < layout.viewportStartOffset || item.offset + item.size > layout.viewportEndOffset)
        ) list.scrollToItem(controls.row)
    }
    LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = if (controls.settingsOpen) 200.dp else 148.dp)
            .padding(top = 5.dp).testTag("hdrezka-adjustments"),
        state = list, verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        itemsIndexed(adjustments, key = { _, value -> value.label }) { index, item ->
            val focused = !touch && index == controls.row
            val choice = controls.pending?.takeIf { it.first == item.label }?.second ?: item.current
            val toggle = if (item.toggle) {
                Modifier.focusProperties { canFocus = false }
                    .toggleable(choice == 1, enabled = enabled, role = Role.Switch) { item.apply(if (it) 1 else 0) }
            } else if (touch && item.values.size > 1) {
                Modifier.clickable(enabled = enabled) { item.apply((choice + 1) % item.values.size) }
            } else Modifier
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) { selected = focused }
                    .heightIn(min = if (touch) 48.dp else 0.dp)
                    .testTag("hdrezka-player-row")
                    .tvRow(
                        focused,
                        idleSurface = Color.Transparent
                    )
                    .then(toggle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TrackText(
                    item.label, 15, Modifier.weight(if (controls.settingsOpen && !touch) 2f else 1f),
                    color = if (focused) TvScreenColors.onFocus else secondary, lines = if (controls.settingsOpen) 2 else 1
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (item.toggle) {
                        TvSwitchIndicator(choice == 1, focused)
                    } else {
                        val value = item.values.getOrNull(choice).orEmpty()
                        if (value.isNotEmpty()) TrackText(
                            if (focused && item.values.size > 1) "‹  $value  ›" else value,
                            15, color = if (focused) TvScreenColors.onFocus else TvScreenColors.text,
                            lines = if (controls.settingsOpen) 2 else 1
                        )
                    }
                }
            }
        }
    }
}
