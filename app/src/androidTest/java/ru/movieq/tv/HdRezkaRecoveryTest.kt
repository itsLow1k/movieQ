package ru.movieq.tv

import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaPosterLoader
import ru.movieq.tv.data.source.hdrezka.HdRezkaTitle
import ru.movieq.tv.ui.hdrezka.HdRezkaActivity
import ru.movieq.tv.ui.hdrezka.HdRezkaResults

class HdRezkaRecoveryTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun recreationKeepsTheSelectedSeasonAndBackReturnsToTheGrid() {
        val remote = InstrumentationRegistry.getInstrumentation()
        val context = remote.targetContext
        val app = context.applicationContext as MovieQApp
        val previous = app.hdRezkaResults
        val site = "https://recovery-fixture.invalid/".toHttpUrl()
        val series = HdRezkaTitle(checkNotNull(site.resolve("/series/827-recovery.html")),
            "Сериал для восстановления", "2024", "Сериал")
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                series.url.encodedPath -> """<script>sof.tv.initCDNSeriesEvents(827, 4, {});</script>
                    <ul id="translators-list"><li data-translator_id="4">Дубляж</li></ul>"""
                "/ajax/get_cdn_series/" ->
                    """{"episodes":"<li class='b-simple_episode__item' data-season_id='1' data-episode_id='1'>1</li><li class='b-simple_episode__item' data-season_id='2' data-episode_id='7'>7</li>"}"""
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        fun waitForFocus(target: SemanticsMatcher) {
            compose.waitUntil(8_000) {
                compose.onAllNodes(target and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(target).assertIsDisplayed()
        }
        val poster = hasTestTag("hdrezka-poster-tile") and hasText(series.title)
        val choice = hasTestTag("hdrezka-track-choice")
        val results = HdRezkaResults("тест", listOf(series), HdRezkaClient(site, http), null, 0, 0, 0, HdRezkaPosterLoader())
        try {
            app.hdRezkaResults = results
            val intent = Intent(context, HdRezkaActivity::class.java)
                .putExtra(HdRezkaActivity.EXTRA_QUERY, results.query)
                .putExtra(HdRezkaActivity.EXTRA_RESUME_RESULTS, true)
            ActivityScenario.launch<HdRezkaActivity>(intent).use { scenario ->
                waitForFocus(poster)
                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                val season = hasTestTag("hdrezka-tab-seasons")
                compose.waitUntil(8_000) {
                    compose.onAllNodes(season and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                waitForFocus(choice and hasText("Серия 1"))
                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                waitForFocus(season)
                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitForFocus(choice and hasText("Сезон 1"))
                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                waitForFocus(choice and hasText("Сезон 2"))
                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitForFocus(choice and hasText("Серия 7"))

                // No episode has been started, so playback history cannot restore this season.
                scenario.recreate()
                waitForFocus(choice and hasText("Серия 7"))
                compose.onNodeWithTag("hdrezka-tab-seasons").assertTextContains("Сезон 2", substring = true)
                compose.onNodeWithTag("hdrezka-setup-back").assertIsDisplayed()
                compose.onNode(poster).assertDoesNotExist()

                remote.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                waitForFocus(poster)
                compose.onNodeWithTag("hdrezka-setup-back").assertDoesNotExist()
            }
        } finally {
            app.hdRezkaResults = previous
        }
    }
}
