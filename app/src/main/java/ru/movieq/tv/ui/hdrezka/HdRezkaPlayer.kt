package ru.movieq.tv.ui.hdrezka

import ru.movieq.tv.FailureAt
import ru.movieq.tv.FailureKind
import ru.movieq.tv.Metrics
import ru.movieq.tv.Metric
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import ru.movieq.tv.ui.common.touchDevice
import android.content.res.ColorStateList
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.KeyEvent
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import ru.movieq.tv.data.settings.SearchSourcePreferences
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.DefaultTrackNameProvider
import androidx.media3.ui.PlayerView
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.settings.PlaybackPreferences
import ru.movieq.tv.data.source.hdrezka.HdRezkaBrowserSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaHttpException
import ru.movieq.tv.data.source.hdrezka.HdRezkaPremiumRequiredException
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.data.source.hdrezka.preferredQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.ui.common.TvActionButton
import ru.movieq.tv.ui.main.HomeButton
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

internal const val STREAM_UNAVAILABLE =
    "Сервер HDRezka временно недоступен. Попробуйте ещё раз через несколько минут."

internal fun Throwable.isStreamUnavailable() = this is HdRezkaHttpException && code == 503

internal data class HdRezkaStream(
    val translation: HdRezkaTranslation,
    val qualities: List<HdRezkaQuality>,
    val quality: HdRezkaQuality
)

internal data class HdRezkaPlayback(
    val title: String,
    val referer: String,
    val translations: List<HdRezkaTranslation>,
    val initial: HdRezkaStream,
    val progressKey: String? = null,
    val onReady: (HdRezkaStream) -> Unit = {},
    val loadPrevious: (suspend (HdRezkaStream) -> HdRezkaPlayback)? = null,
    val loadNext: (suspend (HdRezkaStream) -> HdRezkaPlayback)? = null,
    val continueWatching: Boolean = false,
    val loadQualities: suspend (HdRezkaTranslation) -> List<HdRezkaQuality>
)

private fun HdRezkaStream.withServers(urls: List<okhttp3.HttpUrl>): HdRezkaStream {
    val replacement = quality.copy(url = urls.first(), alternatives = urls.drop(1))
    return copy(quality = replacement, qualities = qualities.map { if (it == quality) replacement else it })
}

private data class PreviousStream(
    val stream: HdRezkaStream, val position: Long, val playback: HdRezkaPlayback, val resumeAfterError: Boolean? = null
)

internal fun playbackTime(position: Long): String = DateUtils.formatElapsedTime(position.coerceAtLeast(0) / 1_000)

private val playbackCalls = ExternalNetwork.calls {
    cookieJar(HdRezkaSession())
    followSslRedirects(false)
    addInterceptor { chain ->
        if (!chain.request().url.isHttps) throw IOException("Требуется HTTPS для видео HDRezka")
        val request = HdRezkaBrowserSession.userAgent?.let {
            chain.request().newBuilder().header("User-Agent", it).build()
        } ?: chain.request()
        chain.proceed(request)
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun HdRezkaPlayer(
    playback: HdRezkaPlayback, lifecycle: Lifecycle, onClose: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(playback) {
        val dataSource = OkHttpDataSource.Factory(playbackCalls)
            .setDefaultRequestProperties(mapOf("Referer" to playback.referer))
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setSeekBackIncrementMs(HDREZKA_SEEK_STEP)
            .setSeekForwardIncrementMs(HDREZKA_SEEK_STEP)
            .build()
    }
    HdRezkaPlaybackScreen(playback, player, lifecycle, onClose = onClose)
}

@OptIn(UnstableApi::class)
@Composable
internal fun HdRezkaPlaybackScreen(
    playback: HdRezkaPlayback, player: Player, lifecycle: Lifecycle,
    switchTimeoutMs: Long = 20_000L, onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = if (touchDevice()) LocalActivity.current else null
    val fullscreen = activity != null && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (activity != null) {
        DisposableEffect(activity) {
            val original = activity.requestedOrientation
            onDispose { activity.requestedOrientation = original }
        }
        if (fullscreen) DisposableEffect(activity) {
            val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            val behavior = bars.systemBarsBehavior
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            onDispose {
                bars.show(WindowInsetsCompat.Type.systemBars())
                bars.systemBarsBehavior = behavior
            }
        }
    }
    fun setFullscreen(enabled: Boolean) {
        activity?.requestedOrientation = if (enabled) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    val back = remember { FocusRequester() }
    // ExoPlayer and the stream lookup deadline use the main looper even when UI frames are paused.
    val scope = rememberCoroutineScope { Dispatchers.Main.immediate }
    val videoServers = remember(player) { ru.movieq.tv.data.network.ServerHealth() }
    var workingHost by remember(player) { mutableStateOf<String?>(null) }
    var tryingBackup by remember(player) { mutableStateOf(false) }
    fun prioritizeServers(candidate: HdRezkaStream): HdRezkaStream {
        val quality = candidate.quality
        if (quality.alternatives.isEmpty()) return candidate
        val urls = (listOf(quality.url) + quality.alternatives).sortedBy { it.host != workingHost }
        return candidate.withServers(videoServers.ordered(urls) { it.host })
    }
    var currentPlayback by remember(player) { mutableStateOf(playback) }
    var stream by remember(player) { mutableStateOf(playback.initial) }
    var previous by remember(player) { mutableStateOf<PreviousStream?>(null) }
    var loadingTranslation by remember(player) { mutableStateOf<HdRezkaTranslation?>(null) }
    var loadingEpisode by remember(player) { mutableStateOf<PlaybackCommand?>(null) }
    var resumeAfterSwitch by remember(player) { mutableStateOf<Boolean?>(null) }
    var switchDeadline by remember(player) { mutableLongStateOf(0L) }
    var retryDecision by remember(player) { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var notice by remember(player) { mutableStateOf<String?>(null) }
    var failed by remember(player) { mutableStateOf(false) }
    val autoNext = remember(context) { SearchSourcePreferences(context).autoPlayNextEpisode }
    var countdown by remember(player) { mutableStateOf<Int?>(null) }
    val playbackPreferences = remember(context) { PlaybackPreferences(context) }
    val controls = remember(player, playbackPreferences) {
        HdRezkaRemoteControls(player, playbackPreferences.hdRezkaVolumePercent, playbackPreferences.showHdRezkaVolume) {
            playbackPreferences.hdRezkaVolumePercent = it
        }
    }
    var zoom by remember(player) { mutableStateOf(false) }
    var speed by remember(player) { mutableFloatStateOf(player.playbackParameters.speed) }
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    val progress = remember(context) { HdRezkaProgress(context) }
    val savedPosition = remember(player) { playback.progressKey?.let(progress::position) ?: 0L }
    var startAt by remember(player) {
        mutableStateOf(savedPosition.takeIf { it == 0L || playback.continueWatching })
    }
    var pendingRestart by remember(player) { mutableStateOf(false) }
    var framePending by remember(player) { mutableStateOf(false) }
    var preparingSince by remember(player) { mutableStateOf(0L) }
    var mediaReady by remember(player) { mutableStateOf(false) }
    fun saveProgress() {
        val progressKey = currentPlayback.progressKey ?: return
        if (!mediaReady || startAt == null || failed || previous != null) return
        when (player.playbackState) {
            Player.STATE_READY -> progress.save(progressKey, player.currentPosition, player.duration)
            Player.STATE_ENDED -> progress.save(progressKey, player.duration, player.duration)
        }
    }

    LaunchedEffect(player, currentPlayback.progressKey) {
        if (currentPlayback.progressKey == null) return@LaunchedEffect
        while (true) {
            delay(15_000)
            saveProgress()
        }
    }
    var confirmExit by remember(playbackPreferences) { mutableStateOf(playbackPreferences.confirmExit) }
    var exitRequestedAt by remember(player) { mutableStateOf<Long?>(null) }
    LaunchedEffect(exitRequestedAt) {
        if (exitRequestedAt != null) {
            delay(2_500)
            exitRequestedAt = null
        }
    }
    BackHandler {
        if (fullscreen && !controls.settingsOpen && !failed) {
            setFullscreen(false)
        } else if (controls.visible) {
            if (controls.volumeEditing || controls.seekTarget != null) controls.back() else controls.dismiss()
            exitRequestedAt = null
        } else if (!confirmExit || exitRequestedAt?.let { SystemClock.elapsedRealtime() - it < 2_500 } == true) {
            saveProgress()
            onClose()
        } else {
            exitRequestedAt = SystemClock.elapsedRealtime()
        }
    }

    var operation by remember(player) { mutableStateOf<PlaybackOperation?>(null) }
    fun startMedia(selected: HdRezkaStream, position: Long, resume: Boolean, stage: String? = null) {
        if (stage != null) {
            operation?.cancel()
            operation = PlaybackOperation(stage)
        }
        val label = currentPlayback.title + " · " + selected.quality.title
        val item = MediaItem.Builder().setUri(selected.quality.url.toString())
            .setSubtitleConfigurations(selected.quality.subtitles.mapIndexed { index, subtitle ->
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(subtitle.url.toString()))
                    .setLabel(subtitle.title)
                    .setMimeType(when (subtitle.url.pathSegments.last().substringAfterLast('.').lowercase()) {
                        "vtt" -> MimeTypes.TEXT_VTT
                        "ass", "ssa" -> MimeTypes.TEXT_SSA
                        "ttml", "xml" -> MimeTypes.APPLICATION_TTML
                        else -> MimeTypes.APPLICATION_SUBRIP
                    })
                    .setSelectionFlags(if (index == 0) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            })
            .setMediaMetadata(MediaMetadata.Builder().setTitle(label).build()).build()
        failed = false
        if (preparingSince > 0) Metrics.hit(Metric.SWITCH)
        framePending = true
        mediaReady = false
        player.setMediaItem(item, position)
        player.playWhenReady = resume
        preparingSince = android.os.SystemClock.elapsedRealtime()
        player.prepare()
    }

    fun pauseForSwitch(resume: Boolean = player.playWhenReady) {
        switchDeadline = SystemClock.elapsedRealtime() + switchTimeoutMs
        resumeAfterSwitch = resume
        player.pause()
    }

    fun finishSwitch() {
        val resume = resumeAfterSwitch == true
        tracks = player.currentTracks
        resumeAfterSwitch = null
        if (resume && !failed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) player.play()
    }

    fun report(message: String) {
        notice = message
        if (!controls.visible) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    // Resolving a URL and buffering its media share one deadline.
    fun remainingSwitchTime() = (switchDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    suspend fun <T : Any> resolveStream(failure: String, load: suspend () -> T): T? {
        while (true) {
            try {
                val result = withTimeoutOrNull(remainingSwitchTime()) { load() }
                if (result == null) {
                    val stage = if (loadingEpisode != null) "episodeurl" else "voiceurl"
                    Metrics.failure(FailureAt.STREAM, reason = FailureKind.TIMEOUT,
                        playback = playbackContext(stage, 'q', 'u', 'f', 'x', 0, 0, switchTimeoutMs))
                    report("Время ожидания потока истекло")
                }
                return result
            } catch (error: CancellationException) {
                throw error
            } catch (error: HdRezkaPremiumRequiredException) {
                report(error.message.orEmpty())
                return null
            } catch (error: Exception) {
                if (!error.isStreamUnavailable()) {
                    report(failure)
                    return null
                }
                val decision = CompletableDeferred<Boolean>()
                retryDecision = decision
                val retry = try {
                    decision.await()
                } finally {
                    retryDecision = null
                }
                if (!retry) return null
                switchDeadline = SystemClock.elapsedRealtime() + switchTimeoutMs
            }
        }
    }

    fun changeStream(next: HdRezkaStream, stage: String) {
        if (!failed && next.quality.url == stream.quality.url && next.quality.subtitles == stream.quality.subtitles) {
            if (next.quality.title != stream.quality.title || next.translation != stream.translation) {
                report("HDRezka вернула тот же поток. Выберите другой вариант.")
            }
            finishSwitch()
            return
        }
        val position = player.currentPosition.coerceAtLeast(0)
        if (!failed) previous = PreviousStream(stream, position, currentPlayback)
        stream = prioritizeServers(next)
        startMedia(stream, position, resume = false, stage = stage)
    }

    fun selectTranslation(translation: HdRezkaTranslation) {
        if (translation == stream.translation || resumeAfterSwitch != null) return
        notice = null
        loadingTranslation = translation
        pauseForSwitch()
        scope.launch {
            val next = resolveStream("Не удалось переключить озвучку") {
                val qualities = currentPlayback.loadQualities(translation)
                if (qualities.isEmpty()) throw IOException("Нет доступных качеств")
                val quality = qualities.preferredQuality(stream.quality.title)
                HdRezkaStream(translation, qualities, quality)
            }
            loadingTranslation = null
            if (next == null) finishSwitch() else changeStream(next, "voice")
        }
    }

    fun switchEpisode(direction: PlaybackCommand) {
        val load = (if (direction == PlaybackCommand.PREVIOUS) currentPlayback.loadPrevious else currentPlayback.loadNext)
            ?: return
        if (resumeAfterSwitch != null) return
        // An ended stream can still have playWhenReady set. Never auto-retry a failed next episode.
        val wasPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        saveProgress()
        loadingEpisode = direction
        pauseForSwitch(resume = true)
        notice = null
        scope.launch {
            val failure = if (direction == PlaybackCommand.PREVIOUS) "Не удалось открыть предыдущую серию"
                else "Не удалось открыть следующую серию"
            val next = resolveStream(failure) { load(stream) }
            loadingEpisode = null
            if (next == null) {
                resumeAfterSwitch = resumeAfterSwitch == true && wasPlaying
                finishSwitch()
                return@launch
            }
            // The outgoing stream may have failed while we were resolving the next episode.
            if (!failed) previous = PreviousStream(stream, player.currentPosition.coerceAtLeast(0), currentPlayback, wasPlaying)
            currentPlayback = next
            stream = prioritizeServers(next.initial)
            controls.resetTransportSelection()
            val position = next.progressKey?.let(progress::position) ?: 0L
            startMedia(stream, position, resume = false, stage = "episode")
        }
    }

    fun recoverStream(error: PlaybackException? = null) {
        val active = operation?.takeUnless { it.finished }
            ?: PlaybackOperation("playing").also { operation = it }
        val url = stream.quality.url
        val format = when (url.encodedPath.substringAfterLast('.').lowercase()) {
            "m3u8" -> 'h'
            "mp4" -> 'm'
            else -> 'o'
        }
        val phase = if (!framePending) 'f' else if (mediaReady) 'r' else 'l'
        val action = if (stream.quality.alternatives.isNotEmpty()) 'n' else if (previous != null) 'b' else 'f'
        val chain = generateSequence<Throwable>(error) { it.cause }.take(6).toList()
        val http = chain.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode ?: 0
        val point = if (error?.errorCode == 3001 && chain.any {
                it.message?.startsWith("Loading finished before preparation is complete.") == true
            }) "hlsend" else "none"
        Metrics.failure(FailureAt.PLAYER, error, reason = if (error == null) FailureKind.TIMEOUT else null,
            media = error?.errorCode ?: 0, http = http, point = point,
            playback = playbackContext(active.stage, phase, format, action, 'x', stream.quality.alternatives.size,
                active.attempts, SystemClock.elapsedRealtime() - preparingSince))
        videoServers.record(stream.quality.url.host, false)
        val alternatives = stream.quality.alternatives
        if (alternatives.isNotEmpty()) {
            active.retry()
            tryingBackup = true
            val position = player.currentPosition.coerceAtLeast(0)
            val resume = player.playWhenReady && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (resumeAfterSwitch != null) switchDeadline = SystemClock.elapsedRealtime() + switchTimeoutMs
            stream = stream.withServers(videoServers.ordered(alternatives) { it.host })
            startMedia(stream, position, resume)
            return
        }
        active.exhaust()
        tryingBackup = false
        val old = previous
        if (old == null) {
            active.fail()
            Metrics.hit(Metric.PLAYER_ERROR)
            failed = true
            if (loadingTranslation == null && loadingEpisode == null) resumeAfterSwitch = null
            return
        }
        previous = null
        currentPlayback = old.playback
        stream = old.stream
        old.resumeAfterError?.let { resumeAfterSwitch = resumeAfterSwitch == true && it }
        switchDeadline = SystemClock.elapsedRealtime() + switchTimeoutMs
        startMedia(old.stream, old.position, resume = false)
        report(if (old.resumeAfterError != null) "Эта серия недоступна. Восстановили прежнюю."
            else "Выбранный поток недоступен. Восстановили прежний.")
    }

    var buffering by remember(player) { mutableStateOf(false) }
    // A buffering source may never send READY or an error. Bound both the switch and its rollback.
    val awaitingMedia = resumeAfterSwitch != null && loadingTranslation == null && loadingEpisode == null
    LaunchedEffect(player, awaitingMedia, previous, switchDeadline, stream, buffering) {
        if (!buffering || (!awaitingMedia && !tryingBackup && stream.quality.alternatives.isEmpty())) return@LaunchedEffect
        delay(if (awaitingMedia) remainingSwitchTime() else switchTimeoutMs)
        if (player.playbackState == Player.STATE_BUFFERING) {
            if (stream.quality.alternatives.isEmpty()) player.stop()
            recoverStream()
        }
    }

    DisposableEffect(player, lifecycle) {
        if (controls.canChangeVolume) player.volume = controls.volumePercent / 100f
        val listener = object : Player.Listener {
            override fun onTracksChanged(updated: Tracks) {
                if (resumeAfterSwitch == null) tracks = updated
            }

            override fun onPlaybackParametersChanged(parameters: PlaybackParameters) { speed = parameters.speed }

            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                if ((playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) &&
                    loadingTranslation == null && loadingEpisode == null
                ) {
                    previous = null
                    if (resumeAfterSwitch != null) finishSwitch()
                }
                if (playbackState == Player.STATE_READY) {
                    if (!mediaReady) Metrics.videoReady(preparingSince)
                    mediaReady = true
                    tryingBackup = false
                    workingHost = stream.quality.url.host
                    videoServers.record(stream.quality.url.host, true)
                    if (pendingRestart) {
                        if (currentPlayback.progressKey == playback.progressKey) {
                            currentPlayback.progressKey?.let { progress.save(it, 0, player.duration) }
                        }
                        pendingRestart = false
                    }
                    currentPlayback.onReady(stream)
                }
                countdown = null
                if (playbackState == Player.STATE_ENDED) {
                    saveProgress()
                    if (autoNext && currentPlayback.loadNext != null && mediaReady && player.playWhenReady &&
                        resumeAfterSwitch == null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        controls.dismiss()
                        countdown = 5
                    }
                }
            }

            override fun onRenderedFirstFrame() {
                if (framePending && preparingSince > 0) {
                    framePending = false
                    operation?.ready()
                    Metrics.firstFrame(preparingSince)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!mediaReady) Metrics.hit(Metric.EARLY)
                recoverStream(error)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                countdown = null
                saveProgress()
                controls.dismiss()
                if (resumeAfterSwitch != null) resumeAfterSwitch = false
                player.pause()
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            saveProgress()
            lifecycle.removeObserver(observer)
            operation?.cancel()
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, startAt) {
        startAt?.let { startMedia(stream, it, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED), stage = "open") }
    }
    LaunchedEffect(failed) {
        if (failed) {
            withFrameNanos { }
            back.requestFocus()
        }
    }
    val resources = androidx.compose.ui.platform.LocalResources.current
    val trackNames = remember(resources) { DefaultTrackNameProvider(resources) }
    val changingStream = resumeAfterSwitch != null
    val selectedTranslation = loadingTranslation ?: stream.translation
    val episodeActions: Map<PlaybackCommand, () -> Unit> = buildMap {
        if (currentPlayback.loadPrevious != null) put(PlaybackCommand.PREVIOUS) { switchEpisode(PlaybackCommand.PREVIOUS) }
        if (currentPlayback.loadNext != null) put(PlaybackCommand.NEXT) { switchEpisode(PlaybackCommand.NEXT) }
    }
    val settings = if (controls.settingsOpen) {
        listOf(
            PlaybackAdjustment("Масштаб", listOf("Вписать", "Заполнить"), if (zoom) 1 else 0) { zoom = it == 1 },
            PlaybackAdjustment("Подтверждать выход из плеера", listOf("Выкл.", "Вкл."), if (confirmExit) 1 else 0) {
                confirmExit = it == 1
                playbackPreferences.confirmExit = confirmExit
            },
            PlaybackAdjustment("Показывать громкость", listOf("Выкл.", "Вкл."), if (controls.showVolume) 1 else 0, toggle = true) {
                controls.updateVolumeVisibility(it == 1)
                playbackPreferences.showHdRezkaVolume = it == 1
            }
        )
    } else emptyList()
    val playbackOptions = buildList {
        val translations = currentPlayback.translations
        val qualities = stream.qualities
        add(PlaybackAdjustment("Озвучка", translations.map { if (it.requiresPremium) "${it.title} · Премиум" else it.title },
            translations.indexOf(selectedTranslation).coerceAtLeast(0)
        ) { selectTranslation(translations[it]) })
        add(PlaybackAdjustment("Качество", qualities.map {
            if (it.requiresPremium) "${it.title} · Премиум" else it.title
        }, qualities.indexOf(stream.quality).coerceAtLeast(0)) {
            if (resumeAfterSwitch == null) {
                notice = null
                pauseForSwitch()
                changeStream(stream.copy(quality = qualities[it]), "quality")
            }
        })
        add(trackAdjustment(player, tracks, C.TRACK_TYPE_AUDIO, "Звуковая дорожка", trackNames::getTrackName))
        add(trackAdjustment(player, tracks, C.TRACK_TYPE_TEXT, "Субтитры", trackNames::getTrackName))
        val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f)
        add(PlaybackAdjustment("Скорость", speeds.map { "$it×" }, speeds.indexOf(speed).takeIf { it >= 0 } ?: 2) {
            player.setPlaybackSpeed(speeds[it])
        })
    }
    val adjustments = when {
        !controls.settingsOpen -> playbackOptions
        activity != null -> settings + playbackOptions
        else -> settings
    }
    LaunchedEffect(controls.pending, changingStream) {
        if (controls.pending != null && !changingStream) {
            delay(450)
            controls.applyPending(adjustments)
        }
    }
    val seekFeedback = controls.quickSeekFeedback
    LaunchedEffect(seekFeedback) {
        if (seekFeedback != null) {
            delay(1_200)
            controls.clearQuickSeekFeedback()
        }
    }
    val quickSeekFeedback = seekFeedback.takeUnless { failed || changingStream }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = {
                HdRezkaVideoView(it).apply {
                    this.player = player
                    setOnClickListener {
                        when {
                            !controls.visible -> controls.open()
                            activity != null && !controls.settingsOpen -> controls.dismiss()
                            else -> controls.back()
                        }
                    }
                    requestFocus()
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                if (!failed && startAt != null && !view.hasFocus()) view.requestFocus()
                view.onKey = { event ->
                    controls.handle(event, adjustments, resumeAfterSwitch != null, episodeActions)
                }
                view.setShowBuffering(
                    if (changingStream || quickSeekFeedback != null) PlayerView.SHOW_BUFFERING_NEVER
                    else PlayerView.SHOW_BUFFERING_ALWAYS
                )
                view.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            onRelease = { it.player = null }
        )
        if (activity != null && !failed && startAt != null) {
            VideoGestures(controls, changingStream)
        }
        if (quickSeekFeedback != null) {
            val forward = quickSeekFeedback.forward
            val sign = if (forward) "+" else "−"
            TrackText("$sign${HDREZKA_SEEK_STEP / 1_000} с  ·  ${playbackTime(quickSeekFeedback.position)}", 15,
                Modifier.align(if (forward) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 32.dp)
                    .background(TvScreenColors.videoPanel, RoundedCornerShape(TvLayout.controlRadius.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
                    .testTag("hdrezka-quick-seek"),
                color = Color.White.copy(alpha = .9f))
        }
        if (controls.visible && !failed) {
            HdRezkaPlaybackOverlay(
                currentPlayback.title, selectedTranslation.title + " · " + stream.quality.title,
                controls, player, adjustments,
                changingStream = changingStream,
                episodeActions = episodeActions,
                fullscreen = if (activity != null) fullscreen else null,
                onFullscreenChange = ::setFullscreen,
                status = when {
                    loadingTranslation != null -> "Загружаем озвучку «${selectedTranslation.title}»…"
                    loadingEpisode == PlaybackCommand.PREVIOUS -> "Загружаем предыдущую серию…"
                    loadingEpisode == PlaybackCommand.NEXT -> "Загружаем следующую серию…"
                    previous?.resumeAfterError != null -> "Открываем серию…"
                    else -> previous?.let { old ->
                        if (old.stream.translation != stream.translation) {
                            "Переключаем озвучку на «${stream.translation.title}»…"
                        } else "Переключаем на ${stream.quality.title}…"
                    } ?: notice
                },
                modifier = Modifier.fillMaxSize()
            )
        }
        if (changingStream && !failed && retryDecision == null) {
            AndroidView(
                factory = { viewContext ->
                    ProgressBar(viewContext).apply {
                        isIndeterminate = true
                        indeterminateTintList = ColorStateList.valueOf(TvScreenColors.accent.toArgb())
                        contentDescription = "Загрузка видео"
                    }
                },
                modifier = Modifier.align(Alignment.Center).size(48.dp).testTag("hdrezka-playback-loading")
            )
        }
        retryDecision?.let { decision ->
            Dialog(onDismissRequest = { decision.complete(false) }) {
                val retry = remember { FocusRequester() }
                Column(Modifier.widthIn(max = 400.dp).fillMaxWidth()
                    .tvPanel(TvScreenColors.videoPanel).padding(TvLayout.panelPadding),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TrackText(STREAM_UNAVAILABLE, 17, lines = 5)
                    HomeButton("Повторить", Modifier.fillMaxWidth().height(48.dp).focusRequester(retry),
                        primary = true) { decision.complete(true) }
                    HomeButton("Отмена", Modifier.fillMaxWidth().height(48.dp)) { decision.complete(false) }
                }
                LaunchedEffect(Unit) { retry.requestFocus() }
            }
        }
        countdown?.let { seconds ->
            fun playNext() {
                if (countdown == null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                countdown = null
                switchEpisode(PlaybackCommand.NEXT)
            }
            LaunchedEffect(seconds) {
                delay(1_000)
                if (countdown == seconds) {
                    if (seconds == 1) playNext() else countdown = seconds - 1
                }
            }
            Dialog(onDismissRequest = { countdown = null }) {
                val cancel = remember { FocusRequester() }
                Column(Modifier.widthIn(max = 400.dp).fillMaxWidth()
                    .tvPanel(TvScreenColors.videoPanel).padding(TvLayout.panelPadding),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TrackText("Следующая серия через $seconds с", 18, lines = 2)
                    HomeButton("Смотреть сейчас", Modifier.fillMaxWidth().height(48.dp), primary = true) { playNext() }
                    HomeButton("Отмена", Modifier.fillMaxWidth().height(48.dp).focusRequester(cancel)) { countdown = null }
                }
                LaunchedEffect(Unit) { cancel.requestFocus() }
            }
        }
        if (exitRequestedAt != null) {
            TrackText("Нажмите «Назад» ещё раз, чтобы выйти", 17,
                Modifier.align(Alignment.BottomCenter).padding(28.dp)
                    .tvPanel(TvScreenColors.videoPanel).padding(16.dp))
        }
        if (failed) {
            Column(
                Modifier.align(Alignment.Center).tvPanel(TvScreenColors.videoPanel).padding(TvLayout.panelPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                TrackText("Не удалось воспроизвести это качество", 19, color = TvScreenColors.error)
                TvActionButton("К выбору качества", Modifier.focusRequester(back), onClick = onClose)
            }
        }
        if (startAt == null) {
            val continueFocus = remember { FocusRequester() }
            Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                val windowFocused = LocalWindowInfo.current.isWindowFocused
                val inputMode = LocalInputModeManager.current
                Column(
                    Modifier.widthIn(max = 440.dp).fillMaxWidth(.8f)
                        .tvPanel(TvScreenColors.videoPanel).padding(TvLayout.panelPadding)
                        .testTag("hdrezka-resume-dialog"),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TrackText("Продолжить просмотр", 24, weight = FontWeight.SemiBold)
                        TrackText(playback.title, 16, color = TvScreenColors.secondaryText, lines = 2)
                    }
                    HomeButton("▶  Продолжить с ${playbackTime(savedPosition)}",
                        Modifier.fillMaxWidth().height(52.dp).focusRequester(continueFocus)
                            .testTag("hdrezka-resume-continue"),
                        primary = true
                    ) { startAt = savedPosition }
                    HomeButton("С начала", Modifier.fillMaxWidth().height(48.dp)
                        .testTag("hdrezka-resume-restart"), outlined = true) {
                        pendingRestart = true
                        startAt = 0L
                    }
                    TrackText("Назад — к выбору видео", 13, color = TvScreenColors.secondaryText)
                }
                LaunchedEffect(windowFocused) {
                    if (windowFocused) {
                        inputMode.requestInputMode(InputMode.Keyboard)
                        withFrameNanos { }
                        continueFocus.requestFocus()
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
private fun trackAdjustment(
    player: Player, tracks: Tracks, type: Int, label: String, name: (Format) -> String
): PlaybackAdjustment {
    val choices = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).filter(group::isTrackSupported).map { group to it }
    }
    val subtitles = type == C.TRACK_TYPE_TEXT
    val off = "Выкл"
    if (choices.isEmpty()) return PlaybackAdjustment(label, listOf(if (subtitles) off else "Недоступно"), 0) {}
    val names = choices.mapIndexed { ordinal, (group, index) ->
        val format = group.getTrackFormat(index)
        if (subtitles) format.label?.takeIf { it.isNotBlank() }
            ?: format.language?.takeIf { it != "und" && it.isNotBlank() }
            ?: if (choices.size == 1) "Язык не указан" else "Язык не указан · дорожка ${ordinal + 1}"
        else name(format)
    }
    if (!subtitles && choices.size == 1) return PlaybackAdjustment(label, names, 0) {}
    val selected = choices.indexOfFirst { (group, index) -> group.isTrackSelected(index) }
    val values = if (subtitles) listOf(off) + names else names
    return PlaybackAdjustment(label, values, if (subtitles) selected + 1 else selected.coerceAtLeast(0)) { value ->
        val track = choices.getOrNull(if (subtitles) value - 1 else value)
        val parameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
            .setTrackTypeDisabled(type, track == null)
        track?.let { (group, index) ->
            parameters.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        }
        player.trackSelectionParameters = parameters.build()
    }
}

@Composable
internal fun VideoGestures(controls: HdRezkaRemoteControls, changingStream: Boolean) {
    Box(Modifier.fillMaxSize().testTag("hdrezka-gestures").pointerInput(controls, changingStream) {
        detectTapGestures(
            onTap = {
                when {
                    !controls.visible -> controls.open()
                    controls.settingsOpen -> controls.back()
                    else -> controls.dismiss()
                }
            },
            onDoubleTap = { point ->
                if (!controls.settingsOpen && !changingStream) controls.quickSeek(point.x >= size.width / 2f)
            }
        )
    })
}

@OptIn(UnstableApi::class)
private class HdRezkaVideoView(context: Context) : PlayerView(context) {
    var onKey: (KeyEvent) -> Boolean = { false }

    init {
        useController = false
        setKeepContentOnPlayerReset(true)
        keepScreenOn = true
        isFocusableInTouchMode = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = onKey(event) || super.dispatchKeyEvent(event)
}
