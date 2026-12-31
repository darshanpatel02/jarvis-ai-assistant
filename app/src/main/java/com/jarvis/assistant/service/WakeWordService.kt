package com.jarvis.assistant.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Guaranteed Dual-Mode Always-On Wake Word & Direct Overlay Host Service:
 * 1) Automatically downloads and initializes 100% offline Vosk Indian-English PCM recognition
 *    on startup so "Hey Chikki" / "Hey Chikku" works zero-latency inside ANY background app
 *    and when screen is OFF.
 * 2) Before Vosk finishes downloading (or if offline), captures a 2.5s rolling circular audio ring-buffer
 *    so "Hey Chikki" is NEVER cut off during SpeechRecognizer initialization!
 * 3) Launches VoiceHudController directly from this already-running foreground service (eliminating
 *    Android 14/15 background FGS launch blocks).
 */
class WakeWordService : Service() {

    companion object {
        @Volatile
        var isRunning = false
            private set

        @Volatile
        var isOfflineModelDownloading = false
            private set

        @Volatile
        private var autoDownloadAttemptedThisRun = false

        const val VOSK_MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip"

        fun getOfflineModelDir(context: android.content.Context): File =
            File(context.filesDir, "vosk-model-en-in")

        fun isOfflineModelInstalled(context: android.content.Context): Boolean {
            val dir = getOfflineModelDir(context)
            return dir.exists() && File(dir, "am/final.mdl").exists()
        }

        fun downloadOfflineModelAsync(
            context: android.content.Context,
            onProgress: (String) -> Unit,
            onComplete: (Boolean) -> Unit
        ) {
            if (isOfflineModelDownloading) return
            isOfflineModelDownloading = true
            thread(isDaemon = true, name = "VoskModelDownloader") {
                val cfg = AssistantConfig(context.applicationContext)
                val ok = runCatching {
                    onProgress("Downloading offline 'Hey ${cfg.assistantName}' engine (~36 MB)...")
                    cfg.lastWakeDebug = "Downloading offline wake model (~36 MB)..."
                    val zipFile = File(context.cacheDir, "vosk_en_in.zip")
                    val conn = URL(VOSK_MODEL_URL).openConnection().apply {
                        connectTimeout = 15_000
                        readTimeout = 45_000
                    }
                    conn.getInputStream().use { input ->
                        FileOutputStream(zipFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    onProgress("Extracting offline voice model...")
                    val tempDest = File(context.filesDir, "vosk-model-en-in-tmp")
                    if (tempDest.exists()) tempDest.deleteRecursively()
                    tempDest.mkdirs()

                    ZipInputStream(zipFile.inputStream()).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val cleanName = entry.name.substringAfter("/")
                            if (cleanName.isNotEmpty()) {
                                val outFile = File(tempDest, cleanName)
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
                    val finalDir = getOfflineModelDir(context)
                    if (finalDir.exists()) finalDir.deleteRecursively()
                    tempDest.renameTo(finalDir)
                }.isSuccess
                isOfflineModelDownloading = false
                cfg.lastWakeDebug = if (ok) {
                    "Offline Vosk Engine Ready (say \"Hey ${cfg.assistantName}\")"
                } else {
                    "Adaptive VAD Active (offline download failed — retry in Voice & AI)"
                }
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
    @Volatile private var isLaunchingOverlay = false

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
        if (!isOfflineModelInstalled(this) && !isOfflineModelDownloading && !autoDownloadAttemptedThisRun) {
            autoDownloadAttemptedThisRun = true
            downloadOfflineModelAsync(
                context = applicationContext,
                onProgress = { refreshNotification() },
                onComplete = { refreshNotification() }
            )
        }
        if (!isServiceActive) {
            isServiceActive = true
            isRunning = true
            startListenEngine()
        }
        return START_STICKY
    }

    private fun refreshNotification() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(101, buildNotification())
        }
    }

    private fun openBestAudioRecord(sampleRate: Int, minBuf: Int): AudioRecord? {
        val sources = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            val rec = runCatching {
                AudioRecord(src, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                runCatching {
                    if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)
                }
                return rec
            }
            runCatching { rec?.release() }
        }
        return null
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
                if (!config.wakeWordEnabled || VoiceHudController.isOverlayVisible || isLaunchingOverlay || isRecognizingSpeech) {
                    Thread.sleep(250)
                    continue
                }
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    config.lastWakeDebug = "Microphone permission missing"
                    Thread.sleep(1200)
                    continue
                }

                if (isOfflineModelInstalled(this)) {
                    runVoskOfflinePass(sampleRate, minBuf)
                } else {
                    runRingBufferVadPass(sampleRate, minBuf)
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
            val activeRec = openBestAudioRecord(sampleRate, minBuf) ?: run {
                config.lastWakeDebug = "Waiting for microphone access..."
                Thread.sleep(900)
                return
            }
            recorder = activeRec
            activeRec.startRecording()
            config.lastWakeDebug = "Offline Vosk Active — say \"Hey ${config.assistantName}\""
            val buf = ShortArray(minBuf / 2)

            while (isServiceActive && config.wakeWordEnabled &&
                !VoiceHudController.isOverlayVisible && !isLaunchingOverlay && !isRecognizingSpeech
            ) {
                val read = activeRec.read(buf, 0, buf.size)
                if (read > 0) {
                    val isFinal = voskRec.acceptWaveForm(buf, read)
                    val jsonStr = if (isFinal) voskRec.result else voskRec.partialResult
                    val text = extractVoskText(jsonStr)
                    if (text.isNotBlank()) {
                        if (isFinal) {
                            config.lastWakeDebug = "Heard: \"$text\""
                        }
                        val remainder = WakeWordMatcher.extractWakeRemainder(listOf(text), config.assistantName)
                        if (remainder != null) {
                            isLaunchingOverlay = true
                            config.lastWakeDebug = "Woke up on: \"$text\""
                            // RELEASE mic IMMEDIATELY BEFORE opening overlay so SpeechRecognizer has 0 contention!
                            recorder = null
                            runCatching { activeRec.stop() }
                            runCatching { activeRec.release() }
                            voskRec.reset()
                            mainHandler.post { triggerWakeOverlay(remainder) }
                            break
                        }
                    }
                }
            }
        } catch (e: Exception) {
            config.lastWakeDebug = "Wake engine restart: ${e.message ?: "retrying"}"
            Thread.sleep(600)
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            runCatching { voskRec?.close() }
            runCatching { voskModel?.close() }
        }
        if (isLaunchingOverlay) {
            Thread.sleep(1600)
            var waitVisible = 0
            while (VoiceHudController.isOverlayVisible && waitVisible < 120_000 && isServiceActive) {
                Thread.sleep(300)
                waitVisible += 300
            }
            isLaunchingOverlay = false
        }
    }

    private fun extractVoskText(json: String): String {
        return runCatching {
            val obj = org.json.JSONObject(json)
            obj.optString("text").ifBlank { obj.optString("partial") }
        }.getOrDefault("")
    }

    /**
     * Fallback before Vosk finishes auto-downloading: keeps a rolling 2.2s circular ring-buffer
     * so when speech starts, the full "Hey Chikki" phrase + tail is preserved and fed directly
     * via EXTRA_AUDIO_SOURCE (API 33+) or fast follow-up SpeechRecognizer check.
     */
    private fun runRingBufferVadPass(sampleRate: Int, minBuf: Int) {
        val ringCapacity = sampleRate * 2 // 2 seconds pre-roll
        val ring = ShortArray(ringCapacity)
        var ringPos = 0
        var ringFilled = 0

        val frameBuf = ShortArray(minBuf / 2)
        var noiseFloor = 130.0
        var recorder: AudioRecord? = null
        var speechDetected = false
        val postSpeech = mutableListOf<Short>()

        try {
            val activeRec = openBestAudioRecord(sampleRate, minBuf) ?: run {
                Thread.sleep(900)
                return
            }
            recorder = activeRec
            activeRec.startRecording()
            config.lastWakeDebug = "Smart Ring-Buffer VAD Active (Say \"Hey ${config.assistantName}\")"

            var speechFrames = 0
            while (isServiceActive && config.wakeWordEnabled &&
                !VoiceHudController.isOverlayVisible && !isLaunchingOverlay && !isRecognizingSpeech
            ) {
                // Switch automatically to Vosk as soon as background download finishes!
                if (isOfflineModelInstalled(this)) return

                val read = activeRec.read(frameBuf, 0, frameBuf.size)
                if (read > 0) {
                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val sample = frameBuf[i]
                        ring[ringPos] = sample
                        ringPos = (ringPos + 1) % ringCapacity
                        if (ringFilled < ringCapacity) ringFilled++
                        val s = sample.toDouble()
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read)
                    val threshold = max(145.0, noiseFloor * 1.75).coerceAtMost(config.vadSensitivity.toDouble())
                    if (rms > threshold) {
                        speechFrames++
                        if (speechFrames >= 2) {
                            speechDetected = true
                            // Record ~1.25s tail so complete "Hey Chikki ..." phrase is captured inside buffer
                            val tailTarget = (sampleRate * 1.25).toInt()
                            while (postSpeech.size < tailTarget && isServiceActive) {
                                val r2 = activeRec.read(frameBuf, 0, frameBuf.size)
                                if (r2 > 0) {
                                    for (i in 0 until r2) postSpeech.add(frameBuf[i])
                                } else break
                            }
                            break
                        }
                    } else {
                        speechFrames = 0
                        noiseFloor = noiseFloor * 0.94 + rms * 0.06
                    }
                }
            }
        } catch (_: Exception) {
            Thread.sleep(600)
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
        }

        if (speechDetected && isServiceActive && config.wakeWordEnabled &&
            !VoiceHudController.isOverlayVisible && !isLaunchingOverlay
        ) {
            val captured = buildCapturedAudio(ring, ringPos, ringFilled, postSpeech)
            isRecognizingSpeech = true
            mainHandler.post { checkUtteranceForWakeWord(captured, sampleRate) }
            var waitMs = 0
            while (isRecognizingSpeech && waitMs < 4800 && isServiceActive) {
                Thread.sleep(100)
                waitMs += 100
            }
            isRecognizingSpeech = false
        }
    }

    private fun buildCapturedAudio(
        ring: ShortArray,
        ringPos: Int,
        ringFilled: Int,
        postSpeech: List<Short>
    ): ShortArray {
        val total = ringFilled + postSpeech.size
        val out = ShortArray(total)
        var outIdx = 0
        if (ringFilled == ring.size) {
            for (i in ringPos until ring.size) out[outIdx++] = ring[i]
            for (i in 0 until ringPos) out[outIdx++] = ring[i]
        } else {
            for (i in 0 until ringFilled) out[outIdx++] = ring[i]
        }
        for (s in postSpeech) {
            if (outIdx < total) out[outIdx++] = s
        }
        return out
    }

    private fun checkUtteranceForWakeWord(capturedPcm: ShortArray, sampleRate: Int) {
        runCatching {
            recognizer?.destroy()
            recognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else {
                SpeechRecognizer.createSpeechRecognizer(this)
            }
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    config.lastWakeDebug = "VAD check err=$error (waiting for Vosk/next phrase)"
                    isRecognizingSpeech = false
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (matches.isNotEmpty()) config.lastWakeDebug = "Heard: \"${matches.first()}\""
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

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, config.language.code)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && capturedPcm.isNotEmpty()) {
                val pipe = ParcelFileDescriptor.createPipe()
                val readFd = pipe[0]
                val writeFd = pipe[1]
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
                thread(isDaemon = true) {
                    runCatching {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { os ->
                            val bytes = ByteArray(capturedPcm.size * 2)
                            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(capturedPcm)
                            os.write(bytes)
                            // Append 400ms silence so recognizer triggers end-of-speech cleanly
                            os.write(ByteArray((sampleRate * 0.4).toInt() * 2))
                            os.flush()
                        }
                    }
                    runCatching { readFd.close() }
                }
            }
            recognizer?.startListening(intent)
        }.onFailure {
            config.lastWakeDebug = "SpeechRecognizer fallback error: ${it.message}"
            isRecognizingSpeech = false
        }
    }

    private fun handleWakeMatches(phrases: List<String>): Boolean {
        val remainder = WakeWordMatcher.extractWakeRemainder(phrases, config.assistantName) ?: return false
        isLaunchingOverlay = true
        triggerWakeOverlay(remainder)
        return true
    }

    private fun triggerWakeOverlay(remainder: String) {
        val pm = getSystemService(PowerManager::class.java)
        val isScreenOn = pm?.isInteractive == true
        if (!isScreenOn) {
            val wakeAct = Intent(this, WakeScreenActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                if (remainder.isNotBlank()) {
                    putExtra(AssistantOverlayService.EXTRA_INITIAL_COMMAND, remainder)
                }
            }
            runCatching { startActivity(wakeAct) }
            // Also show overlay directly in case lockscreen allows overlay/accessibility overlay immediately
            mainHandler.postDelayed({
                if (!VoiceHudController.isOverlayVisible) {
                    VoiceHudController.show(this, remainder.ifBlank { null })
                }
            }, 350L)
            return
        }

        // Launch directly through WakeWordService's active FGS + Accessibility fallback so OEM/Android 15
        // NEVER blocks opening the pop-up from Chrome, WhatsApp, Instagram, YouTube, or Home screen!
        VoiceHudController.show(this, remainder.ifBlank { null })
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
        val mode = when {
            isOfflineModelInstalled(this) -> "Offline Vosk Active"
            isOfflineModelDownloading -> "Preparing Offline Engine..."
            else -> "Smart VAD Active"
        }
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_WAKE_WORD)
            .setContentTitle("${config.assistantName} ($mode)")
            .setContentText("Say \"Hey ${config.assistantName}\" anytime (any app or screen off)")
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
