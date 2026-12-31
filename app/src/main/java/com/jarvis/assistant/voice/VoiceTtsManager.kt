package com.jarvis.assistant.voice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.jarvis.assistant.data.AssistantConfig
import java.util.Locale
import java.util.UUID

class VoiceTtsManager(
    context: Context,
    private val config: AssistantConfig,
    private val onSpeakingStateChanged: (Boolean) -> Unit = {}
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    var isReady: Boolean = false
        private set

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isReady = true
            applySettings()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = onSpeakingStateChanged(true)
                override fun onDone(utteranceId: String?) = onSpeakingStateChanged(false)
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = onSpeakingStateChanged(false)
            })
        }
    }

    fun getAvailableVoicesForCurrentLanguage(): List<Voice> {
        val engine = tts ?: return emptyList()
        if (!isReady) return emptyList()
        val langPrefix = config.language.code.substringBefore("-").lowercase()
        return runCatching {
            engine.voices
                ?.filter { !it.isNetworkConnectionRequired && it.locale.language.lowercase() == langPrefix }
                ?.sortedBy { it.name }
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun applySettings() {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(config.language.code)
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale("en", "IN"))
        }

        // Apply explicitly chosen system voice, or auto-pick best female/male voice for preset
        val voices = getAvailableVoicesForCurrentLanguage()
        val explicitName = config.selectedSystemVoiceName
        val chosenVoice = if (explicitName.isNotBlank()) {
            voices.firstOrNull { it.name == explicitName }
        } else {
            val wantFemale = config.voicePreset.preferFemale
            when (wantFemale) {
                true -> voices.firstOrNull {
                    it.name.contains("female", true) || it.name.contains("-f-", true) ||
                        it.name.contains("hia", true) || it.name.contains("ena", true) ||
                        it.name.contains("kna", true) || it.name.contains("gua", true)
                } ?: voices.firstOrNull()
                false -> voices.firstOrNull {
                    it.name.contains("male", true) || it.name.contains("-m-", true) ||
                        it.name.contains("hib", true) || it.name.contains("enb", true) ||
                        it.name.contains("knb", true) || it.name.contains("gub", true)
                } ?: voices.lastOrNull()
                null -> null
            }
        }
        chosenVoice?.let { runCatching { engine.voice = it } }

        engine.setPitch(config.customPitch)
        engine.setSpeechRate(config.customSpeed)
    }

    fun speak(text: String) {
        if (!isReady || text.isBlank()) return
        applySettings()
        val id = UUID.randomUUID().toString()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
    }

    fun stop() {
        tts?.stop()
        onSpeakingStateChanged(false)
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
