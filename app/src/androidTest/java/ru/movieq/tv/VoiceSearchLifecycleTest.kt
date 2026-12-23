package ru.movieq.tv

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.ui.main.SpeechRecognitionSession
import ru.movieq.tv.ui.main.VoiceSearchController

class VoiceSearchLifecycleTest {
    private class Session : SpeechRecognitionSession {
        lateinit var listener: RecognitionListener
        var starts = 0
        var cancels = 0
        var destroys = 0
        override fun setRecognitionListener(listener: RecognitionListener) { this.listener = listener }
        override fun startListening(intent: Intent) { starts++; listener.onReadyForSpeech(Bundle()) }
        override fun cancel() { cancels++; listener.onError(SpeechRecognizer.ERROR_CLIENT) }
        override fun destroy() { destroys++ }
        fun results(text: String) = listener.onResults(Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
        })
    }

    @Test fun repeatedResultsAndReturnFromSearchDoNotCancelCompletedRecognition() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val sessions = mutableListOf<Session>()
                val results = mutableListOf<String>()
                var closed = 0
                val controller = VoiceSearchController(activity, results::add, {}, { closed++ }, { true },
                    { Session().also(sessions::add) })
                repeat(5) { run ->
                    controller.start()
                    assertEquals(VoiceSearchController.State.LISTENING, controller.state)
                    val oldListener = sessions.single().listener
                    sessions.single().results("  Запрос $run  ")
                    assertEquals(VoiceSearchController.State.IDLE, controller.state)
                    // MainActivity closes voice input when entering search/settings.
                    controller.close(restoreFocus = false)
                    oldListener.onError(SpeechRecognizer.ERROR_AUDIO)
                    assertEquals(VoiceSearchController.State.IDLE, controller.state)
                }
                assertEquals((0..4).map { "Запрос $it" }, results)
                assertEquals(0, closed)
                assertEquals(5, sessions.single().starts)
                assertEquals(0, sessions.single().cancels)
                assertEquals(0, sessions.single().destroys)
                controller.destroy()
                controller.destroy()
                assertEquals(1, sessions.single().destroys)
            }
        }
    }

    @Test fun audioErrorDiscardsBrokenSessionAndNextAttemptCanSucceed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val sessions = mutableListOf<Session>()
                val results = mutableListOf<String>()
                var closed = 0
                val controller = VoiceSearchController(activity, results::add, {}, { closed++ }, { true },
                    { Session().also(sessions::add) })
                controller.start()
                val failed = sessions.single()
                failed.listener.onError(SpeechRecognizer.ERROR_AUDIO)
                assertEquals(VoiceSearchController.State.IDLE, controller.state)
                assertEquals(1, closed)
                assertEquals(0, failed.cancels)
                assertEquals(1, failed.destroys)
                controller.start()
                failed.results("Устаревший результат")
                assertEquals(VoiceSearchController.State.LISTENING, controller.state)
                sessions.last().results("Повторный запрос")
                assertEquals(listOf("Повторный запрос"), results)
                controller.destroy()
            }
        }
    }

    @Test fun cancellationAndBackgroundCleanupAllowFreshStartAndIgnoreLateCallbacks() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val sessions = mutableListOf<Session>()
                val results = mutableListOf<String>()
                var closed = 0
                val controller = VoiceSearchController(activity, results::add, {}, { closed++ }, { true },
                    { Session().also(sessions::add) })
                controller.start()
                controller.close()
                val cancelled = sessions.single()
                assertEquals(1, closed)
                assertEquals(1, cancelled.cancels)
                assertEquals(1, cancelled.destroys)
                controller.start()
                cancelled.results("Не принимать")
                controller.destroy() // Activity stopping while still listening.
                assertEquals(1, closed)
                controller.start()
                sessions.last().results("После возврата")
                assertEquals(listOf("После возврата"), results)
                controller.destroy()
            }
        }
    }
}
