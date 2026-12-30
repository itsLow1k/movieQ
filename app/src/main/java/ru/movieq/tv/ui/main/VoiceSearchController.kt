package ru.movieq.tv.ui.main

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import ru.movieq.tv.core.logging.AppErrorLogger

/** Own listening UI; speech recognition is provided by the device's configured service. */
class VoiceSearchController internal constructor(
    private val activity: Activity,
    private val onResult: (String) -> Unit,
    private val onStateChanged: (State) -> Unit,
    private val onClosed: () -> Unit,
    private val recognitionAvailable: () -> Boolean,
    private val createRecognizer: () -> SpeechRecognitionSession
) {
    constructor(activity: Activity, onResult: (String) -> Unit, onStateChanged: (State) -> Unit, onClosed: () -> Unit) :
        this(activity, onResult, onStateChanged, onClosed,
            { SpeechRecognizer.isRecognitionAvailable(activity) },
            { AndroidSpeechRecognitionSession(SpeechRecognizer.createSpeechRecognizer(activity)) })

    private var recognizer: SpeechRecognitionSession? = null
    enum class State { IDLE, STARTING, LISTENING, PROCESSING }

    var state: State = State.IDLE
        private set

    private fun updateState(value: State) {
        state = value
        onStateChanged(value)
    }
    private var generation = 0L

    fun start() {
        if (state != State.IDLE) return
        if (!recognitionAvailable()) {
            Toast.makeText(activity, "На устройстве нет службы распознавания речи", Toast.LENGTH_LONG).show()
            onClosed()
            return
        }
        val current = ++generation
        updateState(State.STARTING)
        try {
            val service = recognizer ?: createRecognizer().also { recognizer = it }
            service.setRecognitionListener(object : RecognitionListener {
                private fun active() = generation == current && state != State.IDLE
                override fun onReadyForSpeech(params: Bundle?) { if (active()) updateState(State.LISTENING) }
                override fun onBeginningOfSpeech() { if (active()) updateState(State.LISTENING) }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { if (active()) updateState(State.PROCESSING) }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onResults(results: Bundle?) {
                    if (!active()) return
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    // onResults is terminal. Cancelling a completed session can interfere
                    // with the service's audio cleanup before the next voice request.
                    completeSession()
                    if (!text.isNullOrEmpty()) onResult(text) else {
                        Toast.makeText(activity, "Речь не распознана. Попробуйте ещё раз.", Toast.LENGTH_SHORT).show()
                        onClosed()
                    }
                }
                override fun onError(error: Int) {
                    if (!active()) return
                    val point = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
                        SpeechRecognizer.ERROR_AUDIO -> "audio"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
                        else -> "service"
                    }
                    if (point != null) Metrics.failure(FailureAt.VOICE, point = point)
                    AppErrorLogger.log("VoiceSearchController", "Recognition error=$error state=$state generation=$current")
                    completeSession()
                    releaseRecognizer(cancel = false)
                    val message = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Речь не распознана. Попробуйте ещё раз."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет доступа к микрофону"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Ошибка сети при распознавании речи"
                        SpeechRecognizer.ERROR_AUDIO -> "Не удалось использовать микрофон"
                        else -> "Не удалось распознать речь. Попробуйте ещё раз."
                    }
                    onClosed()
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                }
            })
            service.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            })
        } catch (error: Exception) {
            Metrics.failure(FailureAt.VOICE, error, point = "create")
            AppErrorLogger.log("VoiceSearchController", "Failed to start recognition", error)
            close()
            Toast.makeText(activity, "Не удалось запустить распознавание речи", Toast.LENGTH_LONG).show()
        }
    }

    private fun completeSession() {
        generation++
        updateState(State.IDLE)
    }

    private fun releaseRecognizer(cancel: Boolean) {
        val service = recognizer
        recognizer = null
        if (cancel) runCatching { service?.cancel() }
        runCatching { service?.destroy() }
    }

    fun close(restoreFocus: Boolean = true) {
        if (state == State.IDLE) return
        // Invalidate callbacks before cancel/destroy, which can deliver late errors.
        completeSession()
        releaseRecognizer(cancel = true)
        if (restoreFocus) onClosed()
    }

    fun destroy() {
        close(restoreFocus = false)
        releaseRecognizer(cancel = false)
    }
}

internal interface SpeechRecognitionSession {
    fun setRecognitionListener(listener: RecognitionListener)
    fun startListening(intent: Intent)
    fun cancel()
    fun destroy()
}

private class AndroidSpeechRecognitionSession(private val recognizer: SpeechRecognizer) : SpeechRecognitionSession {
    override fun setRecognitionListener(listener: RecognitionListener) = recognizer.setRecognitionListener(listener)
    override fun startListening(intent: Intent) = recognizer.startListening(intent)
    override fun cancel() = recognizer.cancel()
    override fun destroy() = recognizer.destroy()
}
