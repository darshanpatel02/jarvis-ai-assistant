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
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.WakeScreenActivity
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.voice.WakeWordMatcher
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Dual-mode Always-On Wake Word Service:
 * 1) If the user downloads the free Offline Vosk Voice Model in Voice & AI,
 *    runs 100% locally on-device directly from AudioRecord PCM (ZERO internet & works when screen is off!).
 * 2) Otherwise uses Adaptive-Noise-Floor AudioRecord VAD + SpeechRecognizer + WakeWordMatcher.
 * Holds PARTIAL_WAKE_LOCK when screenOffWakeEnabled is true and wakes the screen via WakeScreenActivity.
 */
class WakeWordService : Service() {

    companion object {
        @Volatile
        var isRunning = false
            private set

        @Volatile
        var isOfflineModelDownloading = false
            private set

        const val VOSK_MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip"

        fun getOfflineModelDir(context: android.content.Context): File =
            File(context.filesDir, "vosk-model-en-in")

        fun isOfflineModelInstalled(context: android.content.Context): Boolean {
            val dir = getOfflineModelDir(context)
            return dir.exists() && dir.listFiles()?.isNotEmpty() == true
        }

        fun downloadOfflineModelAsync(
            context: android.content.Context,
            onProgress: (String) -> Unit,
            onComplete: (Boolean) -> Unit
        ) {
            if (isOfflineModelDownloading) return
            isOfflineModelDownloading = true
            thread(isDaemon = true) {
                val ok = runCatching {
                    onProgress("Downloading offline voice model (~36 MB)...")
                    val zipFile = File(context.cacheDir, "vosk_en_in.zip")
                    URL(VOSK_MODEL_URL).openStream().use { input ->
                        FileOutputStream(zipFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    onProgress("Extracting offline voice model...")
                    val dest = getOfflineModelDir(context)
                    if (dest.exists()) dest.deleteRecursively()
                    dest.mkdirs()

                    ZipInputStream(zipFile.inputStream()).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            // Strip top-level folder inside zip so model files sit directly in dest/
                            val cleanName = entry.name.substringAfter("/")
                            if (cleanName.isNotEmpty()) {
                                val outFile = File(dest, cleanName)
                                if (entry.isDirectory) {
                                    outFile.mkdirs()
                                } else {
                                    outFile.parentFile?.mkdirs()
                                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                    zipFile.delete()
                }.isSuccess
                isOfflineModelDownloading = false
                Handler(Looper.getMainLooper()).post { onComplete(ok) }
            }
        }
    }

    private lateinit var config: AssistantConfig
    private var recognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var isServiceActive = false
    @Volatile private var isRecognizingSpeech = false

    override fun onCreate() {
        super.onCreate()
        config = AssistantConfig(this)
        isRunning = true
        acquireWakeLockIfEnabled()
        startForeground(101, buildNotification())
    }

    private fun acquireWakeLockIfEnabled() {
        runCatching {
            if (config.screenOffWakeEnabled) {
                val pm = getSystemService(PowerManager::class.java)
                if (wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JarvisAssistant:BgWakeLock")
                }
                if (wakeLock?.isHeld == false) wakeLock?.acquire()
            } else {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        acquireWakeLockIfEnabled()
        if (!isServiceActive) {
            isServiceActive = true
            isRunning = true
            startListenEngine()
        }
        return START_STICKY
    }

    private fun startListenEngine() {
        thread(isDaemon = true, name = "JarvisWakeThread") {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            while (isServiceActive) {
                if (!config.wakeWordEnabled || AssistantOverlayService.isOverlayVisible || isRecognizingSpeech) {
                    Thread.sleep(320)
                    continue
                }
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    Thread.sleep(1200)
                    continue
                }

                // Prefer 100% offline Vosk streaming wake detector if model is installed!
                if (isOfflineModelInstalled(this)) {
                    runVoskOfflinePass(sampleRate, minBuf)
                } else {
                    runAdaptiveVadPass(sampleRate, minBuf)
                }
            }
        }
    }

    private fun runVoskOfflinePass(sampleRate: Int, minBuf: Int) {
        var voskModel: Model? = null
        var voskRec: Recognizer? = null
        var recorder: AudioRecord? = null
        try {
            voskModel = Model(getOfflineModelDir(this).absolutePath)
            voskRec = Recognizer(voskModel, sampleRate.toFloat())
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                Thread.sleep(900)
                return
            }
            recorder.startRecording()
            val buf = ShortArray(minBuf / 2)

            while (isServiceActive && config.wakeWordEnabled &&
                !AssistantOverlayService.isOverlayVisible && !isRecognizingSpeech
            ) {
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0) {
                    val isFinal = voskRec.acceptWaveForm(buf, read)
                    val jsonStr = if (isFinal) voskRec.result else voskRec.partialResult
                    val text = extractVoskText(jsonStr)
                    if (text.isNotBlank()) {
                        val remainder = WakeWordMatcher.extractWakeRemainder(listOf(text), config.assistantName)
                        if (remainder != null) {
                            voskRec.reset()
                            mainHandler.post { triggerWakeOverlay(remainder) }
                            Thread.sleep(1800)
                            break
                        }
                    }
                }
            }
        } catch (_: Exception) {
            Thread.sleep(800)
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            runCatching { voskRec?.close() }
            runCatching { voskModel?.close() }
        }
    }

    private fun extractVoskText(json: String): String {
        return runCatching {
            val obj = org.json.JSONObject(json)
            obj.optString("text").ifBlank { obj.optString("partial") }
        }.getOrDefault("")
    }

    private fun runAdaptiveVadPass(sampleRate: Int, minBuf: Int) {
        val buffer = ShortArray(minBuf / 2)
        var noiseFloor = 160.0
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
                Thread.sleep(900)
                return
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
                    val threshold = max(320.0, noiseFloor * 2.0).coerceAtMost(config.vadSensitivity.toDouble())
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
            while (isRecognizingSpeech && waitMs < 5500 && isServiceActive) {
                Thread.sleep(120)
                waitMs += 120
            }
            isRecognizingSpeech = false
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
                    override fun onError(error: Int) { isRecognizingSpeech = false }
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
        triggerWakeOverlay(remainder)
        return true
    }

    private fun triggerWakeOverlay(remainder: String) {
        val pm = getSystemService(PowerManager::class.java)
        val isScreenOn = pm?.isInteractive == true
        if (!isScreenOn) {
            val wakeAct = Intent(this, WakeScreenActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (remainder.isNotBlank()) {
                    putExtra(AssistantOverlayService.EXTRA_INITIAL_COMMAND, remainder)
                }
            }
            startActivity(wakeAct)
            return
        }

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
        val mode = if (isOfflineModelInstalled(this)) "Offline Vosk Active" else "Always Listening"
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_WAKE_WORD)
            .setContentTitle("${config.assistantName} ($mode)")
            .setContentText("Say \"Hey ${config.assistantName}\" anytime (even screen off)")
            .setSmallIcon(R.drawable.ic_jarvis_logo)
            .setContentIntent(openApp)
            .addAction(0, "Ask ${config.assistantName}", summonIntent)
            .build()
    }

    override fun onDestroy() {
        isServiceActive = false
        isRunning = false
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        mainHandler.post { recognizer?.destroy() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
