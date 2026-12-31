package com.jarvis.assistant.voice

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object SoundEffects {
    private val scope = CoroutineScope(Dispatchers.Default)

    fun playWakeChime() {
        scope.launch {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
                tg.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
                delay(95)
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 110)
                delay(180)
                tg.release()
            }
        }
    }

    fun playDoneChime() {
        scope.launch {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
                delay(160)
                tg.release()
            }
        }
    }
}
