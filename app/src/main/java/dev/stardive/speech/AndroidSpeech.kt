package dev.stardive.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.stardive.protocol.SpeechEvent

/**
 * Continuous speech recognition with partial results, on the phone. Stands in for Soniox:
 * partials let the agent loop start a turn two words into a sentence, as on iOS.
 *
 * Android's recognizer handles one utterance per session, so this restarts it after every
 * result, silence or recoverable error. Uses the on-device recognizer when the phone has one
 * (Android 12+, most Pixels and recent Samsungs); otherwise the default one, which may use
 * the network. Create and call on the main thread.
 *
 * Note: some phones play a short tone each time listening restarts. Muting it means muting
 * the system stream, which is left to you.
 */
class AndroidSpeech(
    private val context: Context,
    private val language: String? = null,
    private val deliver: (SpeechEvent) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var lastPartial = ""

    val isOnDevice: Boolean = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun start() {
        if (running) return
        running = true
        recognizer = if (isOnDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer!!.setRecognitionListener(listener)
        listen()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.run { cancel(); destroy() }
        recognizer = null
    }

    private fun listen() {
        if (!running) return
        lastPartial = ""
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Hints; recognizers may ignore them. Shorter silence ends a command sooner.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        }
        recognizer?.startListening(intent)
    }

    private fun restart(afterMs: Long = 0) {
        if (!running) return
        main.postDelayed({ listen() }, afterMs)
    }

    private val listener = object : RecognitionListener {
        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank() && text != lastPartial) {
                lastPartial = text
                deliver(SpeechEvent.Partial(text))
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            val final = text.ifBlank { lastPartial }
            if (final.isNotBlank()) deliver(SpeechEvent.Utterance(final))
            restart()
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // A sentence that was heard in part but never finalised still counts.
                    if (lastPartial.isNotBlank()) deliver(SpeechEvent.Utterance(lastPartial))
                    restart()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> restart(300)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    deliver(SpeechEvent.Failed("Stardive needs the microphone permission"))
                    stop()
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    deliver(SpeechEvent.Failed("Download the speech language pack under Settings > System > Languages"))
                    stop()
                }
                else -> restart(500)
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
