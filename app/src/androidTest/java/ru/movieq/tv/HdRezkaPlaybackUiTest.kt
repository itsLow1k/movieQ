package ru.movieq.tv

import android.net.Uri
import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import ru.movieq.tv.ui.hdrezka.PlaybackCommand
import ru.movieq.tv.ui.hdrezka.VideoGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.*
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.source.hdrezka.HdRezkaQuality
import ru.movieq.tv.data.source.hdrezka.HdRezkaProgress
import ru.movieq.tv.data.source.hdrezka.HdRezkaHttpException
import ru.movieq.tv.data.source.hdrezka.HdRezkaTranslation
import ru.movieq.tv.data.source.hdrezka.HdRezkaSubtitle
import ru.movieq.tv.data.source.hdrezka.HdRezkaEpisode
import ru.movieq.tv.data.settings.PlaybackPreferences
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.ui.hdrezka.HdRezkaPlayback
import ru.movieq.tv.ui.hdrezka.HdRezkaPlayButton
import ru.movieq.tv.ui.hdrezka.HdRezkaPlaybackScreen
import ru.movieq.tv.ui.hdrezka.HdRezkaStream
import ru.movieq.tv.ui.hdrezka.HdRezkaTrackPicker
import ru.movieq.tv.ui.hdrezka.HdRezkaPlaybackOverlay
import ru.movieq.tv.ui.hdrezka.HdRezkaRemoteControls
import ru.movieq.tv.ui.hdrezka.PlaybackAdjustment

@OptIn(UnstableApi::class)
class HdRezkaPlaybackUiTest {
    @get:Rule val compose = createAndroidComposeRule<OfflineSearchDebugActivity>()

    @Test fun phoneControlsFitBothOrientationsWithVolumeAndEpisodes() {
        val activity = compose.activity
        compose.runOnUiThread {
            activity.setContent {
                var fullscreen by remember { mutableStateOf(false) }
                val player = remember {
                    ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(
                        DataSource.Factory { ByteArrayDataSource(wave()) })).build().apply {
                        setMediaItem(androidx.media3.common.MediaItem.fromUri("https://fixture.example/phone.wav"))
                        prepare()
                    }
                }
                DisposableEffect(player) { onDispose { player.release() } }
                val controls = remember { HdRezkaRemoteControls(player, 100, true) {}.apply { open() } }
                val size = if (fullscreen) Modifier.size(568.dp, 280.dp) else Modifier.size(320.dp, 520.dp)
                Box(Modifier.fillMaxSize()) {
                    HdRezkaPlaybackOverlay("Очень длинное название сериала · Сезон 1 · Серия 3",
                        "Оригинал · 1080p", controls, player,
                        List(5) { PlaybackAdjustment("Параметр $it", listOf("Вписать", "Заполнить"), 0) {} },
                        false, mapOf(PlaybackCommand.PREVIOUS to {}, PlaybackCommand.NEXT to {}),
                        null, size.background(Color.Black), fullscreen) { fullscreen = it }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onNodeWithTag("hdrezka-playback-timeline").isDisplayed() }
        for (label in listOf("На весь экран", "Выйти из полноэкранного режима")) {
            val button = compose.onNodeWithContentDescription(label).assertIsDisplayed().assertWidthIsEqualTo(48.dp)
            val gear = compose.onNodeWithTag("hdrezka-transport-settings").assertIsDisplayed()
            assertEquals(gear.getUnclippedBoundsInRoot().right, button.getUnclippedBoundsInRoot().left)
            for (name in listOf("previous", "rewind", "toggle", "forward", "next")) {
                compose.onNodeWithTag("hdrezka-transport-$name").assertIsDisplayed().assertWidthIsEqualTo(48.dp)
            }
            compose.onNodeWithContentDescription("Прибавить громкость").assertIsDisplayed()
            compose.onNodeWithTag("hdrezka-playback-timeline").assertIsDisplayed()
            compose.onNodeWithTag("hdrezka-adjustments").assertDoesNotExist()
            gear.performClick()
            compose.onNodeWithText("Готово").assertIsDisplayed().performClick()
            button.performClick()
        }
        compose.onNodeWithContentDescription("На весь экран").assertIsDisplayed()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test fun settingsKeepTheVideoVisibleThroughThePanel() {
        val activity = compose.activity
        val frame = mutableStateOf(Color.Transparent)
        val adjustments = listOf(
            PlaybackAdjustment("Масштаб", listOf("Вписать", "Заполнить"), 0) {},
            PlaybackAdjustment("Подтверждать выход из плеера", listOf("Выкл.", "Вкл."), 1) {},
            PlaybackAdjustment("Показывать громкость", listOf("Выкл.", "Вкл."), 0, toggle = true) {}
        )
        compose.runOnUiThread {
            activity.setContent {
                val player = remember {
                    ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(
                        DataSource.Factory { ByteArrayDataSource(wave()) })).build().apply {
                        setMediaItem(androidx.media3.common.MediaItem.fromUri("https://fixture.example/overlay.wav"))
                        seekTo(5_000)
                        prepare()
                    }
                }
                DisposableEffect(player) { onDispose { player.release() } }
                val controls = remember(player) { HdRezkaRemoteControls(player, 100, false) {}.apply { open() } }
                Box(Modifier.fillMaxSize()) {
                    Image(painterResource(R.drawable.home_cinema), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(frame.value))
                    HdRezkaPlaybackOverlay("Вечерний сеанс", "Оригинал · 1080p", controls, player,
                        adjustments, false, emptyMap(), null, Modifier.fillMaxSize())
                }
            }
        }
        fun capturePreview(name: String) {
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            java.io.File(activity.filesDir, "ux-$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        compose.waitUntil(5_000) { compose.onNodeWithTag("hdrezka-playback-timeline").isDisplayed() }
        capturePreview("player-controls")
        compose.onNodeWithTag("hdrezka-transport-settings").performClick()
        val panel = compose.onNodeWithTag("hdrezka-side-settings").assertIsDisplayed()
        capturePreview("player-settings")
        fun panelRedOver(color: Color): Float {
            compose.runOnIdle { frame.value = color }
            val pixels = panel.captureToImage().toPixelMap()
            return pixels[pixels.width / 2, pixels.height / 16].red
        }
        val dark = panelRedOver(Color.Black)
        val light = panelRedOver(Color.White)
        assertTrue("The video must show through a darkened panel", light - dark in 0.10f..0.60f)
    }

    @Test fun restartBeginsAtZeroAndClearsSavedPositionWhenReady() {
        val context = compose.activity
        val key = "hdrezka-restart-fixture"
        val progress = HdRezkaProgress(context)
        val source = HdRezkaTranslation(1, "Оригинал")
        val quality = HdRezkaQuality("720p", "https://fixture.example/restart.wav".toHttpUrl())
        val playback = HdRezkaPlayback("Повторный просмотр", "https://fixture.example/", listOf(source),
            HdRezkaStream(source, listOf(quality), quality), progressKey = key
        ) { listOf(quality) }
        val sample = wave(60)
        lateinit var player: ExoPlayer
        val remote = InstrumentationRegistry.getInstrumentation()
        try {
            progress.save(key, 25_000, 60_000)
            compose.runOnUiThread {
                context.setContent {
                    player = remember {
                        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(
                            DataSource.Factory { ByteArrayDataSource(sample) })).build()
                    }
                    HdRezkaPlaybackScreen(playback, player, context.lifecycle) {}
                }
            }
            compose.onNodeWithTag("hdrezka-resume-dialog").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(Player.STATE_IDLE, player.playbackState)
                assertEquals(25_000L, progress.position(key))
            }
            compose.onNodeWithTag("hdrezka-resume-continue").assertIsFocused()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("hdrezka-resume-restart").assertIsFocused()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(10_000) {
                var ready = false
                remote.runOnMainSync { ready = player.playbackState == Player.STATE_READY }
                ready
            }
            compose.runOnIdle {
                assertTrue(player.currentPosition < 5_000)
                assertEquals(0L, progress.position(key))
            }
        } finally {
            progress.save(key, 0, 60_000)
        }
    }

    @Test fun seriesSelectionAndCompletionSurviveReopeningTheStore() {
        val context = compose.activity
        val key = "hdrezka-selection-fixture"
        val translation = HdRezkaTranslation(7, "Студия")
        val store = HdRezkaProgress(context)
        try {
            store.rememberSelection(key, HdRezkaEpisode(4, 2), translation, "720p")
            store.save(key, 99_000, 100_000)
            val reopened = HdRezkaProgress(context)
            assertEquals(HdRezkaEpisode(4, 2), reopened.lastEpisode(key))
            assertEquals(7, reopened.translation(key))
            assertEquals("720p", reopened.quality(key))
            assertTrue(reopened.completed(key))
            assertEquals(0L, reopened.position(key))
            reopened.save(key, 25_000, 100_000)
            assertFalse(store.completed(key))
            assertEquals(25_000L, store.position(key))
        } finally {
            context.getSharedPreferences("hdrezka_progress", android.content.Context.MODE_PRIVATE)
                .edit().apply {
                    listOf("", ".season", ".episode", ".translation", ".quality", ".completed").forEach { remove(key + it) }
                }.commit()
        }
    }

    @Test fun malformedHls3001RecoversOnBackup() = exerciseMalformedHls(true)

    @Test fun malformedHls3001ExhaustsEveryServer() = exerciseMalformedHls(false)

    private fun exerciseMalformedHls(workingBackup: Boolean) {
        val context = compose.activity
        val voice = HdRezkaTranslation(1, "Оригинал")
        val backup = ("https://backup.example/" + if (workingBackup) "ok.wav" else "empty.m3u8").toHttpUrl()
        val quality = HdRezkaQuality("720p", "https://fixture.example/empty.m3u8".toHttpUrl(),
            alternatives = listOf(backup))
        val playback = HdRezkaPlayback("Тест HLS", "https://fixture.example/", listOf(voice),
            HdRezkaStream(voice, listOf(quality), quality)) { listOf(quality) }
        val empty = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXT-X-ENDLIST\n".toByteArray()
        val sample = wave()
        val failures = java.util.concurrent.CopyOnWriteArrayList<Int>()
        lateinit var player: ExoPlayer
        compose.runOnUiThread {
            val source = DataSource.Factory { ByteArrayDataSource { uri ->
                if (uri.lastPathSegment == "ok.wav") sample else empty
            } }
            player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    failures.add(error.errorCode)
                }
            })
            context.setContent { HdRezkaPlaybackScreen(playback, player, context.lifecycle) {} }
        }
        compose.waitUntil(12_000) {
            var done = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                done = player.currentMediaItem?.localConfiguration?.uri.toString() == backup.toString() &&
                    (if (workingBackup) player.isPlaying else failures.size >= 2)
            }
            done
        }
        assertEquals(if (workingBackup) listOf(3001) else listOf(3001, 3001), failures.toList())
    }

    @Test fun brokenStreamFallsBackAtSavedPosition() {
        val context = compose.activity
        val key = "hdrezka-server-fallback-fixture"
        val progress = HdRezkaProgress(context)
        val voice = HdRezkaTranslation(1, "Оригинал")
        val backup = "https://backup.example/ok.wav".toHttpUrl()
        val quality = HdRezkaQuality("720p", "https://fixture.example/broken.wav".toHttpUrl(),
            alternatives = listOf(backup))
        val playback = HdRezkaPlayback("Тест", "https://fixture.example/", listOf(voice),
            HdRezkaStream(voice, listOf(quality), quality), progressKey = key, continueWatching = true
        ) { listOf(quality) }
        val sample = wave(60)
        val attempted = AtomicBoolean()
        lateinit var player: ExoPlayer
        try {
            progress.save(key, 22_000L, 60_000L)
            compose.runOnUiThread {
                val source = ResolvingDataSource.Factory(DataSource.Factory { ByteArrayDataSource(sample) }) { request ->
                    if (request.uri.host == "fixture.example") {
                        attempted.set(true)
                        throw java.io.FileNotFoundException("Missing stream")
                    }
                    request
                }
                player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
                context.setContent { HdRezkaPlaybackScreen(playback, player, context.lifecycle) {} }
            }
            compose.waitUntil(12_000) {
                var ready = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    ready = attempted.get() && player.isPlaying && player.currentPosition >= 22_000L &&
                        player.currentMediaItem?.localConfiguration?.uri.toString() == backup.toString()
                }
                ready
            }
        } finally {
            progress.save(key, 0, 60_000L)
        }
    }

    @Test fun directContinuationSeeksToSavedPositionWithoutAPrompt() {
        val context = compose.activity
        val key = "hdrezka-direct-continue-fixture"
        val progress = HdRezkaProgress(context)
        val source = HdRezkaTranslation(1, "Оригинал")
        val quality = HdRezkaQuality("720p", "https://fixture.example/continue.wav".toHttpUrl())
        val playback = HdRezkaPlayback("Продолжение", "https://fixture.example/", listOf(source),
            HdRezkaStream(source, listOf(quality), quality), progressKey = key, continueWatching = true
        ) { listOf(quality) }
        val sample = wave(60)
        lateinit var player: ExoPlayer
        val remote = InstrumentationRegistry.getInstrumentation()
        try {
            progress.save(key, 22_000L, 60_000L)
            compose.runOnUiThread {
                context.setContent {
                    player = remember {
                        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(
                            DataSource.Factory { ByteArrayDataSource(sample) })).build()
                    }
                    HdRezkaPlaybackScreen(playback, player, context.lifecycle) {}
                }
            }
            compose.waitUntil(10_000) {
                var ready = false
                remote.runOnMainSync { ready = player.playbackState == Player.STATE_READY && player.currentPosition >= 22_000L }
                ready
            }
            compose.onNodeWithTag("hdrezka-resume-dialog").assertDoesNotExist()
        } finally {
            progress.save(key, 0, 60_000L)
        }
    }

    @Test fun leavingDuringBufferingPreservesTheSavedPosition() {
        val activity = compose.activity
        val progress = HdRezkaProgress(activity)
        val key = "hdrezka-early-exit-fixture"
        val voice = HdRezkaTranslation(1, "Оригинал")
        val quality = HdRezkaQuality("720p", "https://fixture.example/blocked.wav".toHttpUrl())
        val playback = HdRezkaPlayback("Серия", "https://fixture.example/", listOf(voice),
            HdRezkaStream(voice, listOf(quality), quality), progressKey = key, continueWatching = true
        ) { listOf(quality) }
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = ResolvingDataSource.Factory(DataSource.Factory { ByteArrayDataSource(wave(60)) }) { request ->
            requested.countDown()
            release.await(10, TimeUnit.SECONDS)
            request
        }
        try {
            progress.save(key, 25_000L, 60_000L)
            lateinit var player: ExoPlayer
            compose.runOnUiThread {
                player = ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
                activity.setContent { HdRezkaPlaybackScreen(playback, player, activity.lifecycle) {} }
            }
            compose.waitForIdle()
            assertTrue(requested.await(5, TimeUnit.SECONDS))
            compose.runOnUiThread {
                assertEquals(Player.STATE_BUFFERING, player.playbackState)
                activity.setContent {}
            }
            compose.waitForIdle()
            assertEquals(25_000L, progress.position(key))
        } finally {
            release.countDown()
            progress.save(key, 0, 60_000L)
        }
    }

    @Test fun playerSettingsDisableExitConfirmationForTheCurrentPlayback() {
        val context = compose.activity
        val preferences = PlaybackPreferences(context)
        val previous = preferences.confirmExit
        val saved = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val visibilityKey = "show_hdrezka_volume"
        val previousVisibility = saved.all[visibilityKey] as? Boolean
        val source = HdRezkaTranslation(1, "Оригинал")
        val quality = HdRezkaQuality("720p", "https://fixture.example/exit.wav".toHttpUrl())
        val playback = HdRezkaPlayback("Выход", "https://fixture.example/", listOf(source),
            HdRezkaStream(source, listOf(quality), quality)) { listOf(quality) }
        var closed = false
        try {
            preferences.confirmExit = true
            saved.edit().remove(visibilityKey).apply()
            compose.runOnUiThread {
                context.setContent {
                    val player = remember {
                        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(
                            DataSource.Factory { ByteArrayDataSource(wave()) })).build()
                    }
                    HdRezkaPlaybackScreen(playback, player, context.lifecycle) { closed = true }
                }
            }
            compose.waitForIdle()
            val remote = InstrumentationRegistry.getInstrumentation()
            fun press(key: Int) = remote.sendKeyDownUpSync(key)
            val adjustment = hasTestTag("hdrezka-player-row")
            val confirmation = compose.onNode(adjustment and hasText("Подтверждать выход из плеера"))

            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithTag("hdrezka-transport-volume").assertDoesNotExist()
            press(KeyEvent.KEYCODE_DPAD_UP)
            repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            compose.onNodeWithTag("hdrezka-transport-settings").assertIsSelected()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            val scale = compose.onNode(adjustment and hasText("Масштаб"))
            scale.assertIsSelected().assertTextContains("‹  Вписать  ›")
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            scale.assertTextContains("‹  Заполнить  ›")
            confirmation.assertIsDisplayed()
            compose.onNode(adjustment and hasText("Показывать громкость")).assertIsOff()
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            confirmation.assertIsSelected().assertTextContains("‹  Вкл.  ›")
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            confirmation.assertTextContains("‹  Выкл.  ›")
            compose.runOnIdle { assertFalse(PlaybackPreferences(context).confirmExit) }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            confirmation.assertTextContains("‹  Вкл.  ›")
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            confirmation.assertTextContains("‹  Выкл.  ›")
            compose.runOnIdle { assertFalse(PlaybackPreferences(context).confirmExit) }

            press(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("hdrezka-side-settings").assertDoesNotExist()
            compose.runOnIdle { assertFalse(closed) }
            press(KeyEvent.KEYCODE_BACK)
            compose.runOnIdle { assertTrue(closed) }
        } finally {
            preferences.confirmExit = previous
            if (previousVisibility == null) saved.edit().remove(visibilityKey).apply()
            else preferences.showHdRezkaVolume = previousVisibility
        }
    }

    @Test fun remoteAdjustsAndRemembersPlayerVolume() {
        val activity = compose.activity
        val preferences = PlaybackPreferences(activity)
        val previousVolume = preferences.hdRezkaVolumePercent
        val previousVisibility = preferences.showHdRezkaVolume
        val source = HdRezkaTranslation(1, "Оригинал")
        val quality = HdRezkaQuality("720p", "https://fixture.example/volume.wav".toHttpUrl())
        val playback = HdRezkaPlayback("Громкость плеера", "https://fixture.example/", listOf(source),
            HdRezkaStream(source, listOf(quality), quality)) { listOf(quality) }
        val sample = wave()
        val playbackInstance = mutableIntStateOf(0)
        lateinit var player: ExoPlayer
        val remote = InstrumentationRegistry.getInstrumentation()
        fun press(key: Int) = remote.sendKeyDownUpSync(key)
        try {
            preferences.hdRezkaVolumePercent = 10
            preferences.showHdRezkaVolume = true
            compose.runOnUiThread {
                activity.setContent {
                    key(playbackInstance.intValue) {
                        val engine = remember {
                            val sourceFactory = DataSource.Factory { ByteArrayDataSource(sample) }
                            ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(sourceFactory)).build()
                        }
                        player = engine
                        HdRezkaPlaybackScreen(playback, engine, activity.lifecycle) {}
                    }
                }
            }
            compose.runOnIdle { assertEquals(.10f, player.volume, .001f) }
            press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_UP)
            repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            val volume = compose.onNodeWithTag("hdrezka-transport-volume")
            volume.assertIsSelected().assertTextContains("10%")
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            repeat(3) { press(KeyEvent.KEYCODE_DPAD_LEFT) }
            volume.assertIsSelected().assertTextContains("0%")
            compose.runOnIdle { assertEquals(0f, player.volume, .001f) }
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            volume.assertIsSelected().assertTextContains("5%")
            press(KeyEvent.KEYCODE_BACK)
            volume.assertIsSelected()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.onNodeWithTag("hdrezka-transport-forward").assertIsSelected()

            repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            repeat(2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
            val showVolume = compose.onNode(hasTestTag("hdrezka-player-row") and hasText("Показывать громкость"))
            showVolume.assertIsSelected().assertIsOn()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            showVolume.assertIsOff()
            press(KeyEvent.KEYCODE_BACK)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_UP)
            compose.onNodeWithTag("hdrezka-transport-settings").assertIsSelected()
            volume.assertDoesNotExist()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.onNodeWithTag("hdrezka-transport-forward").assertIsSelected()

            compose.runOnIdle { playbackInstance.intValue++ }
            compose.runOnIdle {
                assertFalse(preferences.showHdRezkaVolume)
                assertEquals(5, preferences.hdRezkaVolumePercent)
                assertEquals(.05f, player.volume, .001f)
            }
            press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            volume.assertDoesNotExist()
            press(KeyEvent.KEYCODE_DPAD_UP)
            repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            repeat(2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
            showVolume.assertIsSelected().assertIsOff()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            showVolume.assertIsOn()
            press(KeyEvent.KEYCODE_BACK)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            volume.assertIsDisplayed().assertTextContains("5%")
        } finally {
            preferences.hdRezkaVolumePercent = previousVolume
            preferences.showHdRezkaVolume = previousVisibility
        }
    }

    @Test fun remoteKeepsTimelineFocusAndMovesBothWaysAcrossSeasons() {
        val source = HdRezkaTranslation(1, "Оригинал")
        val first = HdRezkaQuality("720p", "https://fixture.example/first.wav".toHttpUrl())
        val second = first.copy(url = "https://fixture.example/second.wav".toHttpUrl())
        val firstStream = HdRezkaStream(source, listOf(first), first)
        val nextKey = "hdrezka-season-switch-fixture"
        val progress = HdRezkaProgress(compose.activity)
        progress.save(nextKey, 30_000L, 60_000L)
        lateinit var playback: HdRezkaPlayback
        val next = HdRezkaPlayback("Сезон 2 · Серия 1", "https://fixture.example/", listOf(source),
            HdRezkaStream(source, listOf(second), second), progressKey = nextKey, loadPrevious = { playback }
        ) { listOf(second) }
        playback = HdRezkaPlayback("Сезон 1 · Серия 9", next.referer, listOf(source), firstStream,
            loadNext = {
                assertEquals(firstStream, it)
                next
            }
        ) { listOf(first) }
        val activity = compose.activity
        val sample = wave(60)
        val showVolume = PlaybackPreferences(activity).showHdRezkaVolume
        var closed = false
        lateinit var player: ExoPlayer
        compose.runOnUiThread {
            activity.setContent {
                player = remember {
                    val factory = DataSource.Factory { ByteArrayDataSource(sample) }
                    ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
                }
                HdRezkaPlaybackScreen(playback, player, activity.lifecycle) { closed = true }
            }
        }
        val remote = InstrumentationRegistry.getInstrumentation()
        fun press(key: Int) = remote.sendKeyDownUpSync(key)
        fun waitForPlayer(predicate: () -> Boolean) = compose.waitUntil(10_000) {
            var matches = false
            remote.runOnMainSync { matches = predicate() }
            matches
        }
        compose.waitForIdle()
        waitForPlayer { player.playbackState == Player.STATE_READY }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        val timeline = compose.onNodeWithTag("hdrezka-playback-timeline")
        timeline.assertIsSelected()
        compose.onNodeWithTag("hdrezka-adjustments").assertDoesNotExist()
        compose.onNodeWithTag("hdrezka-transport-previous").assertDoesNotExist()
        val nextEpisode = compose.onNodeWithTag("hdrezka-transport-next").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        if (showVolume) {
            val volume = compose.onNodeWithTag("hdrezka-transport-volume").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(volume.left > nextEpisode.right)
            assertTrue(volume.bottom < timeline.fetchSemanticsNode().boundsInRoot.top)
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag("hdrezka-transport-toggle").assertIsSelected()
        timeline.assertIsNotSelected()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertFalse(player.playWhenReady)
            player.seekTo(7_000)
        }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag("hdrezka-transport-rewind").assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForPlayer { player.currentPosition == 0L }
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        compose.onNodeWithTag("hdrezka-transport-forward").assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForPlayer { player.currentPosition == 30_000L }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        timeline.assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithText("OK — перейти").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        timeline.assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("hdrezka-transport-next").assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForPlayer {
            player.playbackState == Player.STATE_READY &&
                player.currentMediaItem?.localConfiguration?.uri.toString() == second.url.toString()
        }
        compose.onNodeWithText(next.title).assertIsDisplayed()
        compose.onNodeWithTag("hdrezka-transport-next").assertDoesNotExist()
        compose.onNodeWithTag("hdrezka-transport-previous").assertExists()
        compose.runOnIdle { assertTrue(player.playWhenReady); assertTrue(player.currentPosition in 29_000L..40_000L) }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        timeline.assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val adjustment = hasTestTag("hdrezka-player-row")
        compose.onNode(adjustment and hasText("Озвучка")).assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNode(adjustment and hasText("Качество")).assertIsSelected()
        compose.onNode(adjustment and hasText("Масштаб")).assertDoesNotExist()
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("hdrezka-playback-overlay").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        timeline.assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_UP)
        repeat(if (showVolume) 5 else 4) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        compose.onNodeWithTag("hdrezka-transport-settings").assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("hdrezka-side-settings").assertIsDisplayed()
        compose.onNode(adjustment and hasText("Масштаб")).assertIsSelected().assertIsDisplayed()
        compose.onNode(adjustment and hasText("Озвучка")).assertDoesNotExist()
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("hdrezka-side-settings").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_UP)
        repeat(if (showVolume) 5 else 4) { press(KeyEvent.KEYCODE_DPAD_LEFT) }
        compose.onNodeWithTag("hdrezka-transport-previous").assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForPlayer {
            player.playbackState == Player.STATE_READY &&
                player.currentMediaItem?.localConfiguration?.uri.toString() == first.url.toString()
        }
        assertTrue(progress.position(nextKey) >= 29_000L)
        progress.save(nextKey, 0, 60_000L)
        compose.onNodeWithText(playback.title).assertIsDisplayed()
        compose.onNodeWithTag("hdrezka-transport-previous").assertDoesNotExist()
        press(KeyEvent.KEYCODE_BACK)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Нажмите «Назад» ещё раз, чтобы выйти").assertIsDisplayed()
        compose.runOnIdle { assertFalse(closed) }
        press(KeyEvent.KEYCODE_BACK)
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test fun remoteSeeksWithHiddenControlsAndPreviewsOnTheTimeline() {
        val source = HdRezkaTranslation(1, "Оригинал")
        val quality = HdRezkaQuality("720p", "https://fixture.example/seek.wav".toHttpUrl())
        val playback = HdRezkaPlayback(
            "Перемотка", "https://fixture.example/", listOf(source), HdRezkaStream(source, listOf(quality), quality),
            progressKey = "hdrezka-seek-remote-fixture"
        ) { listOf(quality) }
        val activity = compose.activity
        val store = HdRezkaProgress(activity)
        val key = checkNotNull(playback.progressKey)
        val remote = InstrumentationRegistry.getInstrumentation()
        val sample = wave(300)
        lateinit var player: ExoPlayer
        fun position(): Long {
            var value = 0L
            remote.runOnMainSync { value = player.currentPosition }
            return value
        }
        try {
            store.save(key, 25_000, 300_000)
            compose.runOnUiThread {
                activity.setContent {
                    player = remember {
                        val sources = DataSource.Factory { ByteArrayDataSource(sample) }
                        ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(sources)).build()
                    }
                    HdRezkaPlaybackScreen(playback, player, activity.lifecycle) {}
                }
            }
            compose.waitForIdle()
            compose.onNodeWithTag("hdrezka-resume-continue").performClick()
            compose.waitUntil(10_000) { position() >= 25_000 }
            compose.waitUntil(10_000) {
                var ready = false
                remote.runOnMainSync { ready = player.playbackState == Player.STATE_READY && player.duration > 0 }
                ready
            }
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE)
            compose.runOnIdle {
                assertFalse(player.playWhenReady)
                player.seekTo(20_000)
            }
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithTag("hdrezka-quick-seek").assertIsDisplayed().assertTextContains("+10 с  ·  00:30")
            compose.onNodeWithTag("hdrezka-playback-overlay").assertDoesNotExist()
            assertEquals(30_000L, position())
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.onNodeWithTag("hdrezka-quick-seek").assertIsDisplayed().assertTextContains("−10 с  ·  00:20")
            compose.onNodeWithTag("hdrezka-playback-overlay").assertDoesNotExist()
            assertEquals(20_000L, position())
            compose.mainClock.advanceTimeBy(1_400)
            compose.onNodeWithTag("hdrezka-quick-seek").assertDoesNotExist()
            compose.runOnIdle { assertFalse(player.playWhenReady) }
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithTag("hdrezka-playback-timeline").assertIsDisplayed()
            assertEquals(20_000L, position())
            val downTime = SystemClock.uptimeMillis() - 8_300
            for ((repeat, elapsed) in listOf(0L, 100L, 2_900L, 3_100L, 5_100L, 8_100L).withIndex()) {
                remote.sendKeySync(KeyEvent(downTime, downTime + elapsed, KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_DPAD_RIGHT, repeat))
            }
            remote.sendKeySync(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_DPAD_RIGHT, 0))
            compose.onNodeWithText("03:40 / 05:00").assertIsDisplayed()
            compose.onNodeWithText("Шаг 90 с").assertIsDisplayed()
            assertEquals(20_000L, position())
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) { position() == 220_000L }
            compose.runOnIdle { assertFalse(player.playWhenReady) }
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.onNodeWithText("03:30 / 05:00").assertIsDisplayed()
            compose.onNodeWithText("Шаг 90 с").assertDoesNotExist()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertEquals(220_000L, position())
            compose.onNodeWithText("OK — перейти").assertDoesNotExist()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("hdrezka-playback-overlay").assertDoesNotExist()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_REWIND)
            compose.waitUntil(5_000) { position() == 210_000L }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(210_000L, store.position(key))
        } finally {
            store.save(key, 0, 300_000)
        }
    }

    @Test fun longTrackListsKeepSelectionInsideTheParametersDialog() {
        val translations = List(25) { HdRezkaTranslation(it + 1, "Озвучка ${it + 1}") }
        val qualities = List(25) {
            HdRezkaQuality("Поток ${it + 1}", "https://fixture.example/${it + 1}.m3u8".toHttpUrl())
        }
        var playbackStarted = false
        val activity = compose.activity
        compose.runOnUiThread {
            activity.setContent {
                var open by remember { mutableStateOf(false) }
                var quality by remember { mutableStateOf(qualities.first()) }
                var translation by remember { mutableStateOf(translations.first()) }
                Row {
                    HdRezkaPlayButton(true, Modifier) { playbackStarted = true }
                    ru.movieq.tv.ui.main.TitleButton("Озвучка и качество") { open = true }
                }
                if (open) HdRezkaTrackPicker(translations, translation, qualities, quality,
                    busy = false, notice = null, onTranslation = { translation = it },
                    onQuality = { quality = it }, close = { open = false })
            }
        }

        val remote = InstrumentationRegistry.getInstrumentation()
        val parameters = compose.onNodeWithText("Озвучка и качество").assertHasClickAction()
        parameters.performSemanticsAction(SemanticsActions.RequestFocus)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        val list = compose.onNodeWithTag("hdrezka-track-list")
        val audio = compose.onNodeWithTag("hdrezka-tab-audio")
        val quality = compose.onNodeWithTag("hdrezka-tab-quality")
        quality.assertIsFocused()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        audio.assertIsFocused()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        list.performScrollToIndex(21)
        val voice = compose.onNode(hasTestTag("hdrezka-track-choice") and hasText("Озвучка 22"))
        voice.performSemanticsAction(SemanticsActions.RequestFocus)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        voice.assertIsSelected().assertIsFocused()
        quality.performSemanticsAction(SemanticsActions.RequestFocus)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        list.performScrollToIndex(21)
        val stream = compose.onNode(hasTestTag("hdrezka-track-choice") and hasText("Поток 22"))
        stream.performSemanticsAction(SemanticsActions.RequestFocus)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        stream.assertIsSelected().assertIsFocused()
        compose.runOnIdle { assertFalse(playbackStarted) }
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        parameters.assertIsFocused()
        compose.runOnIdle { assertFalse(playbackStarted) }
    }

    @Test fun unavailableEpisodeRetriesOnlyOnConfirmation() {
        var attempts = 0
        val player = startEpisodePair {
            if (++attempts == 1) throw HdRezkaHttpException(503, "HTTP 503")
        }
        waitForEpisode(player, "first.wav")
        val remote = InstrumentationRegistry.getInstrumentation()
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_NEXT)
        compose.onNodeWithText("Сервер HDRezka временно недоступен", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, attempts)
            assertTrue(!player.playWhenReady)
        }
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForEpisode(player, "second.wav")
        compose.runOnIdle { assertEquals(2, attempts) }
        compose.onNodeWithText("Повторить").assertDoesNotExist()
    }

    @Test fun cancellingUnavailableEpisodeResumesCurrentStream() {
        var attempts = 0
        val player = startEpisodePair {
            attempts++
            throw HdRezkaHttpException(503, "HTTP 503")
        }
        waitForEpisode(player, "first.wav")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_NEXT)
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Повторить").assertDoesNotExist()
        waitForEpisode(player, "first.wav")
        compose.runOnIdle {
            assertEquals(1, attempts)
            assertTrue(player.playWhenReady)
        }
    }

    @Test fun previousEpisodeFailureDoesNotBlockTheNextEpisode() {
        val firstRequested = CountDownLatch(1)
        val failFirst = CountDownLatch(1)
        val resolving = AtomicBoolean()
        val releaseNext = CompletableDeferred<Unit>()
        try {
            val player = startEpisodePair(onFirstRequest = {
                firstRequested.countDown()
                failFirst.await(15, TimeUnit.SECONDS)
                throw FileNotFoundException("Previous episode failed")
            }) {
                resolving.set(true)
                releaseNext.await()
            }
            assertTrue(firstRequested.await(5, TimeUnit.SECONDS))
            val remote = InstrumentationRegistry.getInstrumentation()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_NEXT)
            compose.waitUntil(5_000) { resolving.get() }
            failFirst.countDown()
            val error = "Не удалось воспроизвести это качество"
            compose.waitUntil(10_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            releaseNext.complete(Unit)
            waitForEpisode(player, "second.wav")
            compose.onNodeWithText(error).assertDoesNotExist()
            compose.runOnIdle { assertTrue(player.playWhenReady) }
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.onNodeWithText("Серия 2").assertIsDisplayed()
        } finally {
            failFirst.countDown()
            releaseNext.complete(Unit)
        }
    }

    @Test fun episodeTimeoutCancelsUrlLookupAndResumesThePreviousEpisode() {
        val resolving = AtomicBoolean()
        val finished = AtomicBoolean()
        val releaseNext = CompletableDeferred<Unit>()
        try {
            val player = startEpisodePair(switchTimeoutMs = 2_000) {
                resolving.set(true)
                try {
                    releaseNext.await()
                } finally {
                    finished.set(true)
                }
            }
            waitForEpisode(player, "first.wav")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_NEXT)
            compose.waitUntil(5_000) { resolving.get() }
            compose.waitUntil(5_000) { finished.get() }
            releaseNext.complete(Unit)
            compose.onNodeWithTag("hdrezka-playback-loading").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals("first.wav", player.currentMediaItem?.localConfiguration?.uri?.lastPathSegment)
                assertTrue(player.playWhenReady)
            }
        } finally {
            releaseNext.complete(Unit)
        }
    }

    @Test fun doubleTapSeeksTenSecondsInBothDirections() {
        val activity = compose.activity
        lateinit var player: ExoPlayer
        lateinit var controls: HdRezkaRemoteControls
        compose.runOnUiThread {
            player = ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(
                DataSource.Factory { ByteArrayDataSource(wave(60)) })).build()
            player.setMediaItem(androidx.media3.common.MediaItem.fromUri("https://fixture.example/touch.wav"))
            player.prepare()
            controls = HdRezkaRemoteControls(player, 100, false) {}
            activity.setContent {
                DisposableEffect(player) { onDispose { player.release() } }
                VideoGestures(controls, false)
            }
        }
        waitForEpisode(player, "touch.wav")
        val video = compose.onNodeWithTag("hdrezka-gestures")
        video.performTouchInput { doubleClick(centerRight - androidx.compose.ui.geometry.Offset(60f, 0f)) }
        compose.runOnIdle {
            assertEquals(10_000L, player.currentPosition)
            assertFalse(controls.visible)
        }
        video.performTouchInput { doubleClick(centerLeft + androidx.compose.ui.geometry.Offset(60f, 0f)) }
        compose.runOnIdle { assertEquals(0L, player.currentPosition) }
        video.performTouchInput { click() }
        compose.waitUntil(2_000) { controls.visible }
    }

    @Test fun disabledAutoNextLeavesThePlayerAtTheEnd() {
        val preferences = SearchSourcePreferences(compose.activity)
        val original = preferences.autoPlayNextEpisode
        try {
            preferences.autoPlayNextEpisode = false
            val player = startEpisodePair { error("Unexpected next episode request") }
            waitForEpisode(player, "first.wav")
            compose.runOnIdle { player.seekTo(player.duration - 150) }
            compose.waitUntil(5_000) {
                var ended = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    ended = player.playbackState == Player.STATE_ENDED
                }
                ended
            }
            compose.onNodeWithText("Смотреть сейчас").assertDoesNotExist()
        } finally {
            preferences.autoPlayNextEpisode = original
        }
    }

    @Test fun endOfEpisodeAllowsCancellationAndAutoStartsTheNextEpisode() {
        val player = startEpisodePair {}
        waitForEpisode(player, "first.wav")
        compose.runOnIdle { player.seekTo(player.duration - 150) }
        compose.waitUntil(5_000) { compose.onNodeWithText("Отмена").isDisplayed() }
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Смотреть сейчас").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(Player.STATE_ENDED, player.playbackState)
            player.seekTo(player.duration - 200)
            player.play()
        }
        waitForEpisode(player, "second.wav")
        compose.runOnIdle { assertTrue(player.playWhenReady) }
    }

    private fun startEpisodePair(
        switchTimeoutMs: Long = 20_000,
        onFirstRequest: () -> Unit = {},
        resolveNext: suspend () -> Unit
    ): ExoPlayer {
        val voice = HdRezkaTranslation(1, "Оригинал")
        val first = HdRezkaQuality("720p", "https://fixture.example/first.wav".toHttpUrl())
        val second = first.copy(url = "https://fixture.example/second.wav".toHttpUrl())
        val next = HdRezkaPlayback("Серия 2", "https://fixture.example/", listOf(voice),
            HdRezkaStream(voice, listOf(second), second)) { listOf(second) }
        val playback = HdRezkaPlayback("Серия 1", next.referer, listOf(voice),
            HdRezkaStream(voice, listOf(first), first), loadNext = {
                resolveNext()
                next
            }) { listOf(first) }
        val activity = compose.activity
        val sample = wave(60)
        val source = ResolvingDataSource.Factory(DataSource.Factory { ByteArrayDataSource(sample) }) { request ->
            if (request.uri.lastPathSegment == "first.wav") onFirstRequest()
            request
        }
        lateinit var player: ExoPlayer
        compose.runOnUiThread {
            player = ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
            activity.setContent { HdRezkaPlaybackScreen(playback, player, activity.lifecycle, switchTimeoutMs) {} }
        }
        compose.waitForIdle()
        return player
    }

    private fun waitForEpisode(player: ExoPlayer, file: String) {
        val remote = InstrumentationRegistry.getInstrumentation()
        compose.waitUntil(10_000) {
            var ready = false
            remote.runOnMainSync {
                ready = player.playbackState == Player.STATE_READY &&
                    player.currentMediaItem?.localConfiguration?.uri?.lastPathSegment == file
            }
            ready
        }
    }

    @Test fun stalledQualityRollsBackAndAnotherQualityStillWorks() {
        val voice = HdRezkaTranslation(1, "Оригинал")
        val low = HdRezkaQuality("480p", "https://fixture.example/low.wav".toHttpUrl())
        val slow = low.copy(title = "720p", url = "https://fixture.example/slow.wav".toHttpUrl())
        val high = low.copy(title = "1080p", url = "https://fixture.example/high.wav".toHttpUrl())
        val choices = listOf(high, slow, low)
        val playback = HdRezkaPlayback("Тест", "https://fixture.example/", listOf(voice),
            HdRezkaStream(voice, choices, low)) { choices }
        val remote = InstrumentationRegistry.getInstrumentation()
        val activity = compose.activity
        val sample = wave()
        val stalled = AtomicBoolean()
        val gate = CountDownLatch(1)
        lateinit var player: ExoPlayer
        compose.runOnUiThread {
            val source = ResolvingDataSource.Factory(DataSource.Factory { ByteArrayDataSource(sample) }) { request ->
                if (request.uri.lastPathSegment == "slow.wav") {
                    stalled.set(true)
                    gate.await(10, TimeUnit.SECONDS)
                }
                request
            }
            player = ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
            activity.setContent { HdRezkaPlaybackScreen(playback, player, activity.lifecycle, switchTimeoutMs = 2_000) {} }
        }
        fun ready(target: HdRezkaQuality) = compose.waitUntil(10_000) {
            var ok = false
            remote.runOnMainSync {
                ok = player.playbackState == Player.STATE_READY &&
                    player.currentMediaItem?.localConfiguration?.uri.toString() == target.url.toString()
            }
            ok
        }
        ready(low)
        compose.runOnIdle { player.pause(); player.seekTo(7_000) }
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        try {
            compose.waitUntil(5_000) { stalled.get() }
            ready(low)
            compose.onNodeWithTag("hdrezka-playback-loading").assertDoesNotExist()
            remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            ready(high)
            compose.runOnIdle {
                assertFalse(player.playWhenReady)
                assertEquals(7_000L, player.currentPosition)
            }
        } finally { gate.countDown() }
    }

    @Test fun changingQualityAndTranslationKeepsThePositionAndPauseState() {
        val original = HdRezkaTranslation(1, "Оригинал")
        val dubbed = HdRezkaTranslation(2, "Дубляж")
        val subtitle = HdRezkaSubtitle("Русские", "https://fixture.example/subtitles.vtt".toHttpUrl())
        val low = HdRezkaQuality("720p", "https://fixture.example/720.wav".toHttpUrl(), subtitles = listOf(subtitle))
        val high = low.copy(title = "1080p", url = "https://fixture.example/1080.wav".toHttpUrl())
        val dubbedLow = low.copy(url = "https://fixture.example/dubbed-720.wav".toHttpUrl(), subtitles = emptyList())
        val dubbedHigh = high.copy(url = "https://fixture.example/dubbed-1080.wav".toHttpUrl(), subtitles = emptyList())
        val broken = HdRezkaQuality("480p", "https://fixture.example/broken.wav".toHttpUrl())
        val brokenRequested = AtomicBoolean()
        val allowHighQuality = CountDownLatch(1)
        val allowTranslation = CompletableDeferred<Unit>()
        val allowDubbedStream = CountDownLatch(1)
        val playback = HdRezkaPlayback(
            "Тестовый фильм", "https://fixture.example/", listOf(original, dubbed),
            HdRezkaStream(original, listOf(high, low), low)
        ) { translation ->
            assertEquals(dubbed, translation)
            allowTranslation.await()
            listOf(dubbedHigh, dubbedLow, broken)
        }
        val sample = wave()
        val vtt = "WEBVTT\n\n00:00:00.000 --> 00:00:10.000\nТестовые субтитры\n"
        val subtitleData = Uri.parse("data:text/vtt;base64," + Base64.encodeToString(vtt.toByteArray(), Base64.NO_WRAP))
        lateinit var player: ExoPlayer
        val activity = compose.activity
        compose.runOnUiThread {
            activity.setContent {
                val engine = remember {
                    val sources = DefaultDataSource.Factory(activity, DataSource.Factory { ByteArrayDataSource(sample) })
                    val factory = ResolvingDataSource.Factory(sources) { request ->
                        if (request.uri.lastPathSegment == "1080.wav" && !allowHighQuality.await(10, TimeUnit.SECONDS)) {
                            throw FileNotFoundException("Quality fixture timed out")
                        }
                        if (request.uri.lastPathSegment == "dubbed-1080.wav" && !allowDubbedStream.await(10, TimeUnit.SECONDS)) {
                            throw FileNotFoundException("Dubbed stream fixture timed out")
                        }
                        if (request.uri.lastPathSegment == "broken.wav") {
                            brokenRequested.set(true)
                            throw FileNotFoundException("Missing fixture")
                        }
                        if (request.uri.lastPathSegment == "subtitles.vtt") request.withUri(subtitleData) else request
                    }
                    ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
                }
                player = engine
                HdRezkaPlaybackScreen(playback, engine, activity.lifecycle, onClose = {})
            }
        }

        fun waitReady(quality: HdRezkaQuality) {
            compose.waitUntil(10_000) {
                var ready = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    ready = player.playbackState == Player.STATE_READY &&
                        player.currentMediaItem?.localConfiguration?.uri.toString() == quality.url.toString()
                }
                ready
            }
        }

        compose.waitForIdle()
        waitReady(low)
        compose.runOnIdle { player.pause(); player.seekTo(7_000) }
        val remote = InstrumentationRegistry.getInstrumentation()
        val row = hasTestTag("hdrezka-player-row")
        val qualityRow = compose.onNode(row and hasText("Качество"))
        val audioRow = compose.onNode(row and hasText("Звуковая дорожка"))
        val subtitleRow = compose.onNode(row and hasText("Субтитры"))
        val speedRow = compose.onNode(row and hasText("Скорость"))
        val spinner = compose.onNodeWithTag("hdrezka-playback-loading")
        fun waitForSpinner() = compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("hdrezka-playback-loading").fetchSemanticsNodes().isNotEmpty()
        }
        fun press(key: Int) = remote.sendKeyDownUpSync(key)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("hdrezka-playback-timeline").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("hdrezka-playback-timeline").assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNode(row and hasText("Озвучка")).assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        qualityRow.assertIsSelected()
        audioRow.assertExists()
        subtitleRow.assertTextContains("Русские")
        val qualityBounds = qualityRow.fetchSemanticsNode().boundsInRoot
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        try {
            waitForSpinner()
            spinner.assertIsDisplayed()
            compose.onNodeWithText("Оригинал · 1080p").assertIsDisplayed()
            compose.onNodeWithText("Переключаем на 1080p…").assertIsDisplayed()
            subtitleRow.assertTextContains("Русские")
            assertEquals(qualityBounds, qualityRow.fetchSemanticsNode().boundsInRoot)
            compose.runOnIdle { assertFalse(player.playWhenReady) }
        } finally {
            allowHighQuality.countDown()
        }
        waitReady(high)
        spinner.assertDoesNotExist()
        compose.onNodeWithText("Оригинал · 1080p").assertIsDisplayed()
        subtitleRow.assertTextContains("Русские")
        assertEquals(qualityBounds, qualityRow.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle {
            assertFalse(player.playWhenReady)
            assertEquals(7_000L, player.currentPosition)
        }

        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNode(row and hasText("Озвучка")).assertIsSelected()
        compose.runOnIdle { player.play() }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForSpinner()
        spinner.assertIsDisplayed()
        compose.onNodeWithText("Дубляж · 1080p").assertIsDisplayed()
        compose.onNodeWithText("Загружаем озвучку «Дубляж»…").assertIsDisplayed()
        compose.runOnIdle { assertFalse(player.playWhenReady) }
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        qualityRow.assertIsSelected()
        subtitleRow.assertTextContains("Русские")
        compose.runOnIdle { assertFalse(player.playWhenReady) }
        try {
            allowTranslation.complete(Unit)
            val switchingDub = hasText("Переключаем озвучку на «Дубляж»…")
            compose.waitUntil(5_000) { compose.onAllNodes(switchingDub).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(switchingDub).assertIsDisplayed()
            compose.onNodeWithText("Переключаем на 1080p…").assertDoesNotExist()
        } finally {
            allowDubbedStream.countDown()
        }
        waitReady(dubbedHigh)
        spinner.assertDoesNotExist()
        compose.onNodeWithText("Дубляж · 1080p").assertIsDisplayed()
        subtitleRow.assertTextContains("Выкл")
        assertEquals(qualityBounds, qualityRow.fetchSemanticsNode().boundsInRoot)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        audioRow.assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        subtitleRow.assertIsSelected().assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        subtitleRow.assertTextContains("Выкл")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        speedRow.assertIsSelected().assertIsDisplayed()
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_UP) }
        qualityRow.assertIsSelected()
        compose.runOnIdle {
            assertTrue(player.playWhenReady)
            assertTrue(player.currentPosition >= 7_000L)
            player.pause()
            player.seekTo(7_000)
        }

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitReady(dubbedLow)
        compose.onNodeWithText("Дубляж · 720p").assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.waitUntil(10_000) { brokenRequested.get() }
        waitReady(dubbedLow)
        compose.onNodeWithText("Дубляж · 720p").assertIsDisplayed()
        compose.onNodeWithText("Выбранный поток недоступен. Восстановили прежний.").assertIsDisplayed()
        compose.runOnIdle {
            assertFalse(player.playWhenReady)
            assertEquals(7_000L, player.currentPosition)
        }

        press(KeyEvent.KEYCODE_BACK)
        compose.onNode(row and hasText("Качество")).assertDoesNotExist()
        compose.onNodeWithTag("hdrezka-playback-overlay").assertDoesNotExist()
        press(KeyEvent.KEYCODE_MENU)
        compose.onNode(row and hasText("Озвучка")).assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnIdle { player.play() }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        waitReady(dubbedHigh)
        compose.runOnIdle {
            assertTrue(player.playWhenReady)
            assertTrue(player.currentPosition >= 7_000L)
        }
    }

    private fun wave(seconds: Int = 20): ByteArray {
        val sampleRate = 8_000
        val byteRate = sampleRate * 2
        val length = byteRate * seconds
        return ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + length)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(length)
        }.array()
    }
}
