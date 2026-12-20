package com.skyfall.agent.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Speaks `say "…"` lines aloud when the user turns on Speak replies. */
object Speaker {

    private var tts: TextToSpeech? = null
    private var ready = false

    fun say(context: Context, text: String) {
        ensure(context.applicationContext)
        if (!ready) return
        try {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "skyfall-say")
        } catch (_: Exception) {
        }
    }

    private fun ensure(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                val deviceLocale = Locale.getDefault()
                val result = tts?.setLanguage(deviceLocale)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.ENGLISH
                }
            }
        }
    }
}
