package ru.movieq.tv

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.movieq.tv.debug.OfflineSearchDebugActivity
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.main.MainScreenView
import ru.movieq.tv.ui.state.AuthUiState
import ru.movieq.tv.ui.state.SearchUiState
import ru.movieq.tv.ui.state.TorrServerUiState
import java.io.File

/** Opt-in, repeatable offline diagnostic. Emulator timings are not device benchmarks. */
class MainScreenFrameTimingTest {

    @Test
    @SdkSuppress(minSdkVersion = 24)
    fun remoteNavigationFrameTimings() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("mainScreenTiming") == "1")
        val observeFrames = args.getString("observeFrames", "1") == "1"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scenario = ActivityScenario.launch(OfflineSearchDebugActivity::class.java)
        lateinit var activity: OfflineSearchDebugActivity
        scenario.onActivity { activity = it }
        val metrics = mutableListOf<JSONObject>()
        val thread = HandlerThread("main-screen-frame-metrics").apply { start() }
        lateinit var screen: MainScreenView
        instrumentation.runOnMainSync {
            screen = MainScreenView(activity,
                MutableStateFlow(AuthUiState(authenticated = true, ruTrackerSiteAvailable = true)),
                MutableStateFlow(SearchUiState(
                    history = List(10) { "Recent query $it 1080p" },
                    results = List(10) { TorrentItem(
                        title = "Movie $it — a long title with release information, translation, season and episode [WEBRip 1080p]",
                        url = "local:$it", seeds = "24", peers = "13", size = "58.35 GB", addedDate = "05-Nov-26") }
                )), MutableStateFlow(TorrServerUiState(available = true)),
                object : MainScreenView.Callback {
                    override fun onSettingsRequested() = Unit
                    override fun onVoiceSearchRequested() = Unit
                    override fun onSearchRequested(query: String?) = Unit
                    override fun onHistoryQuerySelected(query: String?) = Unit
                    override fun onClearHistoryRequested() = Unit
                    override fun onTorrentSelected(item: TorrentItem?) = Unit
                })
            activity.setContentView(screen.build())
            if (args.getString("disableRootLayer") == "1") screen.getRoot()?.setLayerType(View.LAYER_TYPE_NONE, null)
            screen.onUserInteraction()
            screen.focusSearchInput()
        }
        fun press(key: Int) {
            instrumentation.sendKeyDownUpSync(key)
            SystemClock.sleep(100)
            instrumentation.waitForIdleSync()
        }
        instrumentation.waitForIdleSync()
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_LEFT) }
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
            synchronized(metrics) {
                metrics.add(JSONObject().put("totalMs", frame.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6)
                    .put("layoutMs", frame.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1e6)
                    .put("drawMs", frame.getMetric(FrameMetrics.DRAW_DURATION) / 1e6)
                    .put("commandMs", frame.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) / 1e6)
                    .put("droppedReports", dropped))
            }
        }
        try {
            if (observeFrames) instrumentation.runOnMainSync { activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
            val startedAt = SystemClock.uptimeMillis()
            repeat(20) { press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_LEFT) }
            SystemClock.sleep(300)
            val focus = synchronized(metrics) { JSONArray(metrics.toList()).also { metrics.clear() } }
            repeat(14) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
            repeat(14) { press(KeyEvent.KEYCODE_DPAD_UP) }
            SystemClock.sleep(300)
            val scroll = synchronized(metrics) { JSONArray(metrics.toList()) }
            File(instrumentation.targetContext.filesDir, "main-screen-timing.json").writeText(
                JSONObject().put("label", args.getString("timingLabel", "unspecified"))
                    .put("observeFrames", observeFrames).put("elapsedMs", SystemClock.uptimeMillis() - startedAt)
                    .put("focus", focus).put("scroll", scroll).toString(2))
        } finally {
            if (observeFrames) instrumentation.runOnMainSync { activity.window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
            scenario.close()
        }
    }
}
