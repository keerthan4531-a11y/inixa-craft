package com.skyfall.agent.voice

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Push-to-talk speech to text (Android's own recognizer — no Skyfall server).
 * Created and driven on the main thread, as SpeechRecognizer requires.
 */
class VoiceInput(
    private val activity: Activity,
    private val localeTag: String,
) {
    private var recognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(activity)

    fun start(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        cancel()
        val r = SpeechRecognizer.createSpeechRecognizer(activity)
        recognizer = r

        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (text.isNotBlank()) onFinal(text)
                else onError("didn't catch that")
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!text.isNullOrBlank()) onPartial(text)
            }

            override fun onError(error: Int) {
                onError(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "no match — try again"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "didn't hear anything"
                        SpeechRecognizer.ERROR_AUDIO -> "mic error"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "mic permission needed"
                        SpeechRecognizer.ERROR_NETWORK -> "network error (recognizer)"
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
                        else -> "speech error $error"
                    }
                )
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        r.startListening(intent)
    }

    fun cancel() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }
}
