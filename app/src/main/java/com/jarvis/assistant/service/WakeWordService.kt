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
import com.jarvis.assistant.voice.WakeWordMatcher
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Reliable adaptive-VAD background Wake Word listener.
 * Uses adaptive noise-floor Voice Activity Detection via AudioRecord and checks speech
 * with Google SpeechRecognizer (without forcing broken offline-only flags) + phonetic
 * multilingual WakeWordMatcher so "Hey Chikku" / "Hey Chikki" / "Hey Jarvis" wakes like Hey Google.
 */
class WakeWordService : Service() {

    companion object {
        @Volatile
        var isRunning = false
            private set
    }

    private lateinit var config: AssistantConfig
    private var recognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var isServiceActive = false
    @Volatile private var isRecognizingSpeech = false

    override fun onCreate() {
        super.onCreate()
        config = AssistantConfig(this)
        isRunning = true
        startForeground(101, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isServiceActive) {
            isServiceActive = true
            isRunning = true
            startAdaptiveVadLoop()
        }
        return START_STICKY
    }

    private fun startAdaptiveVadLoop() {
        thread(isDaemon = true, name = "JarvisVadThread") {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            val buffer = ShortArray(minBuf / 2)
            var noiseFloor = 180.0

            while (isServiceActive) {
                if (!config.wakeWordEnabled || AssistantOverlayService.isOverlayVisible || isRecognizingSpeech) {
                    Thread.sleep(350)
                    continue
                }
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    Thread.sleep(1200)
                    continue
                }

                var recorder: AudioRecord? = null
                var speechDetected = false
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
                            val threshold = max(340.0, noiseFloor * 2.1).coerceAtMost(config.vadSensitivity.toDouble())
                            if (rms > threshold) {
                                speechFrames++
                                if (speechFrames >= 2) {
                                    speechDetected = true
                                    break
                                }
                            } else {
                                speechFrames = 0
                                noiseFloor = noiseFloor * 0.94 + rms * 0.06
                            }
                        }
                    }
                } catch (_: Exception) {
                    Thread.sleep(700)
                } finally {
                    runCatching { recorder?.stop() }
                    runCatching { recorder?.release() }
                }

                if (speechDetected && isServiceActive && config.wakeWordEnabled &&
                    !AssistantOverlayService.isOverlayVisible && !isRecognizingSpeech
                ) {
                    isRecognizingSpeech = true
                    mainHandler.post { checkUtteranceForWakeWord() }
                    var waitMs = 0
                    while (isRecognizingSpeech && waitMs < 6000 && isServiceActive) {
                        Thread.sleep(120)
                        waitMs += 120
                    }
                    isRecognizingSpeech = false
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

            // Use selected language (or en-IN when English) WITHOUT forcing broken offline-only flag
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, config.language.code)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            recognizer?.startListening(intent)
        }.onFailure {
            isRecognizingSpeech = false
        }
    }

    private fun handleWakeMatches(phrases: List<String>): Boolean {
        val remainder = WakeWordMatcher.extractWakeRemainder(phrases, config.assistantName) ?: return false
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
            .setContentTitle("${config.assistantName} is listening")
            .setContentText("Say \"Hey ${config.assistantName}\" anytime")
            .setSmallIcon(R.drawable.ic_jarvis_logo)
            .setContentIntent(openApp)
            .addAction(0, "Ask ${config.assistantName}", summonIntent)
            .build()
    }

    override fun onDestroy() {
        isServiceActive = false
        isRunning = false
        mainHandler.post { recognizer?.destroy() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
