package com.jarvis.assistant.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.data.AssistantConfig
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Silent AudioRecord VAD (Voice Activity Detection) background listener.
 * Never triggers Google SpeechRecognizer in an infinite noisy loop; only invokes
 * SpeechRecognizer for 1 utterance when human speech energy is detected.
 */
class WakeWordService : Service() {

    private lateinit var config: AssistantConfig
    private var recognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var isServiceActive = false
    @Volatile private var isRecognizingSpeech = false

    override fun onCreate() {
        super.onCreate()
        config = AssistantConfig(this)
        startForeground(101, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isServiceActive) {
            isServiceActive = true
            startSilentVadLoop()
        }
        return START_STICKY
    }

    private fun startSilentVadLoop() {
        thread(isDaemon = true, name = "JarvisVadThread") {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            val buffer = ShortArray(minBuf / 2)

            while (isServiceActive) {
                if (!config.wakeWordEnabled || AssistantOverlayService.isOverlayVisible || isRecognizingSpeech) {
                    Thread.sleep(450)
                    continue
                }
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    Thread.sleep(1500)
                    continue
                }

                var recorder: AudioRecord? = null
                try {
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf
                    )
                    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                        Thread.sleep(1000)
                        continue
                    }
                    recorder.startRecording()

                    var speechFrames = 0
                    while (isServiceActive && config.wakeWordEnabled &&
                        !AssistantOverlayService.isOverlayVisible && !isRecognizingSpeech
                    ) {
                        val read = recorder.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            var sumSq = 0.0
                            for (i in 0 until read) {
                                val s = buffer[i].toDouble()
                                sumSq += s * s
                            }
                            val rms = sqrt(sumSq / read)
                            if (rms > config.vadSensitivity) {
                                speechFrames++
                                if (speechFrames >= 2) {
                                    // Speech detected! Release AudioRecord & verify wake word once.
                                    break
                                }
                            } else {
                                speechFrames = 0
                            }
                        }
                    }
                } catch (_: Exception) {
                    Thread.sleep(800)
                } finally {
                    runCatching { recorder?.stop() }
                    runCatching { recorder?.release() }
                }

                if (isServiceActive && config.wakeWordEnabled &&
                    !AssistantOverlayService.isOverlayVisible && !isRecognizingSpeech
                ) {
                    isRecognizingSpeech = true
                    mainHandler.post { checkUtteranceForWakeWord() }
                    // Wait until recognizer finishes before reopening VAD
                    var waitMs = 0
                    while (isRecognizingSpeech && waitMs < 6500 && isServiceActive) {
                        Thread.sleep(150)
                        waitMs += 150
                    }
                }
            }
        }
    }

    private fun checkUtteranceForWakeWord() {
        runCatching {
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        isRecognizingSpeech = false
                    }
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        handleWakeMatches(matches)
                        isRecognizingSpeech = false
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        if (handleWakeMatches(partial)) {
                            runCatching { recognizer?.cancel() }
                            isRecognizingSpeech = false
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, config.language.code)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            recognizer?.startListening(intent)
        }.onFailure {
            isRecognizingSpeech = false
        }
    }

    private fun handleWakeMatches(phrases: List<String>): Boolean {
        val name = config.assistantName.lowercase()
        val triggers = listOf("hey $name", "ok $name", "hi $name", "hello $name", name)
        for (phrase in phrases) {
            val lower = phrase.lowercase()
            val matched = triggers.firstOrNull { lower.contains(it) }
            if (matched != null) {
                val remainder = lower.substringAfter(matched).trim()
                val overlayIntent = Intent(this, AssistantOverlayService::class.java).apply {
                    action = AssistantOverlayService.ACTION_SHOW
                    if (remainder.isNotBlank()) {
                        putExtra(AssistantOverlayService.EXTRA_INITIAL_COMMAND, remainder)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(overlayIntent)
                } else {
                    startService(overlayIntent)
                }
                return true
            }
        }
        return false
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val summonIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AssistantOverlayService::class.java).apply {
                action = AssistantOverlayService.ACTION_SHOW
            },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_WAKE_WORD)
            .setContentTitle("${config.assistantName} Wake Listener")
            .setContentText("Say \"Hey ${config.assistantName}\" or tap Summon")
            .setSmallIcon(R.drawable.ic_jarvis_logo)
            .setContentIntent(openApp)
            .addAction(0, "Summon", summonIntent)
            .build()
    }

    override fun onDestroy() {
        isServiceActive = false
        mainHandler.post { recognizer?.destroy() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
