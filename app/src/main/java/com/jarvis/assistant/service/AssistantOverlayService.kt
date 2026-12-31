package com.jarvis.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.ai.AssistantBrain
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.ui.overlay.AssistantCharacterView
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
import com.jarvis.assistant.ui.overlay.EdgeGlowView
import com.jarvis.assistant.voice.SoundEffects
import com.jarvis.assistant.voice.VoiceTtsManager
import kotlinx.coroutines.*
import kotlin.math.abs

/**
 * 100% Voice-Only Floating Character Pop-Up + Full-Screen Rainbow Edge Glow.
 * - Safe bounded screen dragging (Gravity.TOP | Gravity.START) with zero off-screen clipping errors.
 * - Tapping Character or saying "bas" closes the pop-up cleanly while keeping WakeWordService running.
 * - Saying "close app" or tapping "Stop" shuts down the overlay & stops assistant completely.
 */
class AssistantOverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.jarvis.assistant.ACTION_SHOW_OVERLAY"
        const val ACTION_SHOW_BUBBLE = "com.jarvis.assistant.ACTION_SHOW_BUBBLE"
        const val ACTION_HIDE = "com.jarvis.assistant.ACTION_HIDE_OVERLAY"
        const val ACTION_STOP_ALL = "com.jarvis.assistant.ACTION_STOP_ALL"
        const val ACTION_REFRESH_STYLE = "com.jarvis.assistant.ACTION_REFRESH_STYLE"
        const val BROADCAST_CLOSE_APP = "com.jarvis.assistant.BROADCAST_CLOSE_APP"
        const val EXTRA_INITIAL_COMMAND = "initial_command"

        @Volatile
        var isOverlayVisible = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var config: AssistantConfig
    private lateinit var brain: AssistantBrain
    private lateinit var tts: VoiceTtsManager

    private var edgeGlowView: EdgeGlowView? = null
    private var hudContainer: LinearLayout? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var characterView: AssistantCharacterView? = null

    private var pillCard: LinearLayout? = null
    private var pillTitle: TextView? = null
    private var pillSub: TextView? = null
    private var pillControlRow: LinearLayout? = null
    private var pillConfirmRow: LinearLayout? = null
    private var stopAgentBtn: Button? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var pendingConfirmAction: (suspend () -> String)? = null
    private var runningJob: Job? = null
    private var pendingListenAfterSpeak = false
    private var shouldDismissPopupAfterSpeak = false
    private var shouldStopAllAfterSpeak = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        config = AssistantConfig(this)
        brain = AssistantBrain(this, config)
        tts = VoiceTtsManager(this, config) { speaking ->
            val st = if (speaking) AssistantCharacterView.State.SPEAKING else AssistantCharacterView.State.IDLE
            characterView?.state = st
            if (!speaking) {
                if (shouldStopAllAfterSpeak) {
                    shouldStopAllAfterSpeak = false
                    serviceScope.launch {
                        delay(200)
                        closeEntireAppAndServices()
                    }
                } else if (shouldDismissPopupAfterSpeak) {
                    shouldDismissPopupAfterSpeak = false
                    serviceScope.launch {
                        delay(200)
                        closeOverlayOnly()
                    }
                } else if (pendingListenAfterSpeak && isOverlayVisible) {
                    pendingListenAfterSpeak = false
                    serviceScope.launch {
                        delay(260)
                        if (isOverlayVisible) startListening()
                    }
                }
            }
        }
        runCatching { startForeground(102, buildNotification()) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALL -> {
                closeEntireAppAndServices()
                return START_NOT_STICKY
            }
            ACTION_HIDE -> {
                closeOverlayOnly()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_STYLE -> {
                applyThemeToViews()
                return START_STICKY
            }
            else -> {
                SoundEffects.playWakeChime()
                showVoiceHud()
                val initial = intent?.getStringExtra(EXTRA_INITIAL_COMMAND)
                if (!initial.isNullOrBlank()) {
                    handleUserVoiceText(initial)
                } else {
                    val greeting = config.language.wakeGreeting
                    pillCard?.visibility = View.VISIBLE
                    pillTitle?.text = greeting
                    pillSub?.visibility = View.VISIBLE
                    pillSub?.text = config.language.listeningLabel
                    pillControlRow?.visibility = View.VISIBLE
                    characterView?.state = AssistantCharacterView.State.SPEAKING
                    characterView?.actionProp = ActionProp.HEADPHONES
                    if (tts.isReady) {
                        pendingListenAfterSpeak = true
                        tts.speak(greeting)
                    } else {
                        startListening()
                    }
                }
                return START_STICKY
            }
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun ensureEdgeGlow(visible: Boolean) {
        if (!visible || !config.edgeGlowEnabled) {
            edgeGlowView?.let {
                if (it.isAttachedToWindow) runCatching { windowManager.removeViewImmediate(it) }
                edgeGlowView = null
            }
            return
        }
        if (edgeGlowView != null) {
            edgeGlowView?.theme = config.hudTheme
            return
        }
        val glow = EdgeGlowView(this).apply { theme = config.hudTheme }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        edgeGlowView = glow
        runCatching { windowManager.addView(glow, params) }
    }

    private fun showVoiceHud() {
        isOverlayVisible = true
        ensureEdgeGlow(true)

        if (hudContainer != null && hudContainer?.isAttachedToWindow == true) {
            applyThemeToViews()
            pillCard?.visibility = View.VISIBLE
            return
        }

        val dm = resources.displayMetrics
        val density = dm.density
        val charPx = (config.bubbleSizeDp * density).toInt()
        val pillWidthPx = (dm.widthPixels * 0.56).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 4, 4, 4)
        }

        pillCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5FFFFFF"))
                cornerRadius = 22f * density
                setStroke((1.5f * density).toInt(), Color.parseColor(config.hudTheme.primaryHex))
            }
        }

        pillTitle = TextView(this).apply {
            text = "🎙 ${config.language.listeningLabel}"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            maxLines = 4
        }
        pillCard?.addView(pillTitle)

        pillSub = TextView(this).apply {
            text = "Drag character • Tap character to hide"
            setTextColor(Color.parseColor("#64748B"))
            textSize = 11f
            visibility = View.VISIBLE
        }
        pillCard?.addView(pillSub)

        pillConfirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, (6 * density).toInt(), 0, 0)
            val yesBtn = Button(this@AssistantOverlayService).apply {
                text = "Yes"
                setOnClickListener { executePendingConfirmation(true) }
            }
            val noBtn = Button(this@AssistantOverlayService).apply {
                text = "No"
                setOnClickListener { executePendingConfirmation(false) }
            }
            addView(yesBtn)
            addView(noBtn)
        }
        pillCard?.addView(pillConfirmRow)

        pillControlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * density).toInt(), 0, 0)
            val startSpeakBtn = Button(this@AssistantOverlayService).apply {
                text = "🎙 Start"
                textSize = 11f
                setOnClickListener { startListening() }
            }
            val closePopBtn = Button(this@AssistantOverlayService).apply {
                text = "✕ Hide"
                textSize = 11f
                setOnClickListener { closeOverlayOnly() }
            }
            addView(startSpeakBtn)
            addView(closePopBtn)
        }
        pillCard?.addView(pillControlRow)

        stopAgentBtn = Button(this).apply {
            text = "⏹ Stop Task"
            textSize = 11f
            visibility = View.GONE
            setOnClickListener {
                brain.agentLoop.isCancelled = true
                runningJob?.cancel()
                pendingListenAfterSpeak = false
                visibility = View.GONE
                pillTitle?.text = "Stopped."
                pillControlRow?.visibility = View.VISIBLE
            }
        }
        pillCard?.addView(stopAgentBtn)

        val pillLp = LinearLayout.LayoutParams(pillWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = (6 * density).toInt()
        }
        root.addView(pillCard, pillLp)

        characterView = AssistantCharacterView(this).apply {
            bubbleMode = true
            style = config.characterStyle
            hudTheme = config.hudTheme
            customAvatarUri = config.customAvatarUri
            state = AssistantCharacterView.State.LISTENING
            actionProp = ActionProp.HEADPHONES
        }
        root.addView(characterView, LinearLayout.LayoutParams(charPx, charPx))

        val totalEstWidth = pillWidthPx + charPx + (24 * density).toInt()
        val defaultX = (dm.widthPixels - totalEstWidth).coerceAtLeast(10)
        val defaultY = (dm.heightPixels * 0.25f).toInt()
        val startX = if (config.overlayX >= 0) config.overlayX.coerceIn(0, (dm.widthPixels - charPx).coerceAtLeast(0)) else defaultX
        val startY = if (config.overlayY >= 0) config.overlayY.coerceIn(60, (dm.heightPixels - charPx - 120).coerceAtLeast(60)) else defaultY

        // Use TOP | START without FLAG_LAYOUT_NO_LIMITS so dragging stays strictly inside visible screen!
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        var dragged = false

        characterView?.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    tx = ev.rawX
                    ty = ev.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - tx).toInt()
                    val dy = (ev.rawY - ty).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) dragged = true
                    val w = root.width.coerceAtLeast(charPx)
                    val h = root.height.coerceAtLeast(charPx)
                    val maxX = (dm.widthPixels - w).coerceAtLeast(0)
                    val maxY = (dm.heightPixels - h - (40 * density).toInt()).coerceAtLeast(60)
                    params.x = (initX + dx).coerceIn(0, maxX)
                    params.y = (initY + dy).coerceIn((28 * density).toInt(), maxY)
                    if (root.isAttachedToWindow) {
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        config.overlayX = params.x
                        config.overlayY = params.y
                    } else {
                        // Clicking the character closes the pop-up cleanly while keeping WakeWordService running!
                        closeOverlayOnly()
                    }
                    true
                }
                else -> false
            }
        }

        hudContainer = root
        hudParams = params
        runCatching { windowManager.addView(root, params) }
    }

    private fun applyThemeToViews() {
        edgeGlowView?.theme = config.hudTheme
        characterView?.apply {
            style = config.characterStyle
            hudTheme = config.hudTheme
            customAvatarUri = config.customAvatarUri
        }
    }

    private fun startListening() {
        pendingListenAfterSpeak = false
        tts.stop()
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    characterView?.state = AssistantCharacterView.State.LISTENING
                    characterView?.actionProp = ActionProp.HEADPHONES
                    pillTitle?.text = "🎙 ${config.language.listeningLabel}"
                    pillSub?.text = "Speak your command..."
                    pillControlRow?.visibility = View.VISIBLE
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    characterView?.setAudioLevel((rmsdB + 2f) / 10f)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    characterView?.state = AssistantCharacterView.State.THINKING
                    characterView?.actionProp = ActionProp.CLOCK
                }
                override fun onError(error: Int) {
                    characterView?.state = AssistantCharacterView.State.IDLE
                    characterView?.actionProp = ActionProp.NONE
                    pillTitle?.text = "Tap 🎙 Start to speak"
                    pillSub?.text = "Tap character to close pop-up"
                    pillControlRow?.visibility = View.VISIBLE
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) handleUserVoiceText(text)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrBlank()) {
                        pillTitle?.text = "🎙 $partial"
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
        }
        runCatching { speechRecognizer?.startListening(intent) }
    }

    private fun handleUserVoiceText(text: String) {
        config.appendConversation("user", text)
        pillCard?.visibility = View.VISIBLE
        pillTitle?.text = "\"$text\""
        pillSub?.visibility = View.GONE
        pillControlRow?.visibility = View.GONE

        if (pendingConfirmAction != null) {
            val lower = text.lowercase()
            if (lower.contains("yes") || lower.contains("ha") || lower.contains("ok") ||
                lower.contains("confirm") || lower.contains("houdu") || lower.contains("kar do") ||
                lower.contains("continue") || lower.contains("हाँ") || lower.contains("हां")
            ) {
                executePendingConfirmation(true)
            } else {
                executePendingConfirmation(false)
            }
            return
        }

        runningJob?.cancel()
        runningJob = serviceScope.launch {
            stopAgentBtn?.visibility = View.VISIBLE
            characterView?.state = AssistantCharacterView.State.THINKING
            characterView?.actionProp = ActionProp.LAPTOP

            val result = brain.processCommand(text) { stepMsg, prop ->
                pillTitle?.text = stepMsg
                characterView?.actionProp = prop
            }

            config.appendConversation("assistant", result.reply)
            stopAgentBtn?.visibility = View.GONE
            characterView?.actionProp = result.prop

            if (result.shouldCloseEntireApp) {
                shouldStopAllAfterSpeak = true
                pendingListenAfterSpeak = false
                pillTitle?.text = result.reply
                if (tts.isReady) tts.speak(result.reply) else closeEntireAppAndServices()
                return@launch
            }

            if (result.shouldDismissPopup) {
                shouldDismissPopupAfterSpeak = true
                pendingListenAfterSpeak = false
                pillTitle?.text = result.reply
                if (tts.isReady) tts.speak(result.reply) else closeOverlayOnly()
                return@launch
            }

            if (result.needsConfirmation && result.pendingAsyncAction != null) {
                pendingConfirmAction = result.pendingAsyncAction
                pillTitle?.text = result.reply
                pillConfirmRow?.visibility = View.VISIBLE
                pillControlRow?.visibility = View.VISIBLE
                characterView?.state = AssistantCharacterView.State.CONFIRMING
                pendingListenAfterSpeak = true
                tts.speak(result.reply)
            } else {
                SoundEffects.playDoneChime()
                pillConfirmRow?.visibility = View.GONE
                val prefix = if (result.isSuccess) "✓ " else "⚠ "
                pillTitle?.text = "$prefix${result.reply}"
                pillSub?.text = config.language.followUpHint
                pillSub?.visibility = View.VISIBLE
                pillControlRow?.visibility = View.VISIBLE
                pendingListenAfterSpeak = config.continuousFollowUp
                tts.speak(result.reply)
            }
        }
    }

    private fun executePendingConfirmation(confirmed: Boolean) {
        val action = pendingConfirmAction
        pendingConfirmAction = null
        pillConfirmRow?.visibility = View.GONE
        if (!confirmed || action == null) {
            val cancelMsg = "Cancelled, ${config.ownerTitle}."
            pillTitle?.text = cancelMsg
            pillControlRow?.visibility = View.VISIBLE
            pendingListenAfterSpeak = config.continuousFollowUp
            tts.speak(cancelMsg)
            return
        }
        runningJob = serviceScope.launch {
            stopAgentBtn?.visibility = View.VISIBLE
            characterView?.actionProp = ActionProp.LAPTOP
            pillTitle?.text = "Working on it..."
            val message = action.invoke()
            config.appendConversation("assistant", message)
            stopAgentBtn?.visibility = View.GONE
            SoundEffects.playDoneChime()
            characterView?.actionProp = ActionProp.DONE
            pillTitle?.text = "✓ $message"
            pillSub?.text = config.language.followUpHint
            pillSub?.visibility = View.VISIBLE
            pillControlRow?.visibility = View.VISIBLE
            pendingListenAfterSpeak = config.continuousFollowUp
            tts.speak(message)
        }
    }

    /**
     * Dismisses the visual pop-up & Rainbow Edge Glow while keeping WakeWordService running
     * in the background so "Hey Chikku" works anytime!
     */
    private fun closeOverlayOnly() {
        isOverlayVisible = false
        pendingListenAfterSpeak = false
        runningJob?.cancel()
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        ensureEdgeGlow(false)
        hudContainer?.let {
            if (it.isAttachedToWindow) runCatching { windowManager.removeViewImmediate(it) }
            hudContainer = null
        }
        stopSelf()
    }

    private fun closeEntireAppAndServices() {
        stopService(Intent(this, WakeWordService::class.java))
        sendBroadcast(Intent(BROADCAST_CLOSE_APP).setPackage(packageName))
        closeOverlayOnly()
    }

    private fun buildNotification(): Notification {
        val openStudio = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_OVERLAY)
            .setContentTitle("${config.assistantName} Active")
            .setContentText("Voice overlay running")
            .setSmallIcon(R.drawable.ic_jarvis_logo)
            .setContentIntent(openStudio)
            .build()
    }

    override fun onDestroy() {
        isOverlayVisible = false
        runningJob?.cancel()
        ensureEdgeGlow(false)
        hudContainer?.let {
            if (it.isAttachedToWindow) runCatching { windowManager.removeViewImmediate(it) }
            hudContainer = null
        }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        tts.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
