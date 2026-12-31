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
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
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

class AssistantOverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.jarvis.assistant.ACTION_SHOW_OVERLAY"
        const val ACTION_SHOW_BUBBLE = "com.jarvis.assistant.ACTION_SHOW_BUBBLE"
        const val ACTION_HIDE = "com.jarvis.assistant.ACTION_HIDE_OVERLAY"
        const val ACTION_REFRESH_STYLE = "com.jarvis.assistant.ACTION_REFRESH_STYLE"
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
    private var pillActionRow: LinearLayout? = null
    private var pillConfirmRow: LinearLayout? = null
    private var chatExpandBox: LinearLayout? = null
    private var commandInput: EditText? = null
    private var stopAgentBtn: Button? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var pendingConfirmAction: (suspend () -> String)? = null
    private var runningJob: Job? = null
    private var pendingFollowUpListen = false
    private var shouldDismissAfterSpeak = false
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
                if (shouldDismissAfterSpeak) {
                    shouldDismissAfterSpeak = false
                    serviceScope.launch {
                        delay(250)
                        collapseToIdleOrClose()
                    }
                } else if (pendingFollowUpListen && isOverlayVisible && config.continuousFollowUp) {
                    pendingFollowUpListen = false
                    serviceScope.launch {
                        delay(300)
                        if (isOverlayVisible) startListening()
                    }
                }
            }
        }
        startForeground(102, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                removeAllWindows()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_STYLE -> {
                applyThemeToViews()
                return START_STICKY
            }
            ACTION_SHOW_BUBBLE -> {
                showHud(activeListening = false)
                return START_STICKY
            }
            else -> {
                SoundEffects.playWakeChime()
                showHud(activeListening = true)
                val initial = intent?.getStringExtra(EXTRA_INITIAL_COMMAND)
                if (!initial.isNullOrBlank()) {
                    handleUserText(initial)
                } else {
                    showListeningPill()
                    startListening()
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
                runCatching { windowManager.removeView(it) }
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

    private fun showHud(activeListening: Boolean) {
        isOverlayVisible = activeListening
        ensureEdgeGlow(activeListening)

        if (hudContainer != null) {
            applyThemeToViews()
            if (!activeListening) {
                pillCard?.visibility = View.GONE
                characterView?.actionProp = ActionProp.NONE
                characterView?.state = AssistantCharacterView.State.IDLE
                setHudFocusable(false)
            } else {
                pillCard?.visibility = View.VISIBLE
            }
            return
        }

        val density = resources.displayMetrics.density
        val charPx = (config.bubbleSizeDp * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(8, 8, 8, 8)
        }

        // Left side: Frosted Floating Speech / Action / Done Pill (just like reference video!)
        pillCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
            visibility = if (activeListening) View.VISIBLE else View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5FFFFFF"))
                cornerRadius = 22f * density
                setStroke((1.5f * density).toInt(), Color.parseColor(config.hudTheme.primaryHex))
            }
        }

        pillTitle = TextView(this).apply {
            text = config.language.listeningLabel
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            maxLines = 4
        }
        pillCard?.addView(pillTitle)

        pillSub = TextView(this).apply {
            text = config.language.followUpHint
            setTextColor(Color.parseColor("#64748B"))
            textSize = 11.5f
            visibility = View.GONE
        }
        pillCard?.addView(pillSub)

        // Yes / Cancel row for payments or WhatsApp confirmations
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

        // Done / Action row ("Open chat" + "Close ✕")
        pillActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, (6 * density).toInt(), 0, 0)
            val openChatBtn = Button(this@AssistantOverlayService).apply {
                text = "Open chat"
                textSize = 11f
                setOnClickListener {
                    chatExpandBox?.visibility =
                        if (chatExpandBox?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    setHudFocusable(chatExpandBox?.visibility == View.VISIBLE)
                }
            }
            val closeBtn = Button(this@AssistantOverlayService).apply {
                text = "✕"
                textSize = 11f
                setOnClickListener { collapseToIdleOrClose() }
            }
            addView(openChatBtn)
            addView(closeBtn)
        }
        pillCard?.addView(pillActionRow)

        stopAgentBtn = Button(this).apply {
            text = "Stop"
            textSize = 11f
            visibility = View.GONE
            setOnClickListener {
                brain.agentLoop.isCancelled = true
                runningJob?.cancel()
                pendingFollowUpListen = false
                visibility = View.GONE
                pillTitle?.text = "Stopped"
            }
        }
        pillCard?.addView(stopAgentBtn)

        // Expandable type-a-command bar inside the floating card
        chatExpandBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        commandInput = EditText(this).apply {
            hint = "Type command..."
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            textSize = 12.5f
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    val txt = text.toString().trim()
                    if (txt.isNotEmpty()) {
                        setText("")
                        chatExpandBox?.visibility = View.GONE
                        setHudFocusable(false)
                        handleUserText(txt)
                    }
                    true
                } else false
            }
        }
        val sendBtn = Button(this).apply {
            text = "Go"
            textSize = 11f
            setOnClickListener {
                val txt = commandInput?.text?.toString()?.trim().orEmpty()
                if (txt.isNotEmpty()) {
                    commandInput?.setText("")
                    chatExpandBox?.visibility = View.GONE
                    setHudFocusable(false)
                    handleUserText(txt)
                }
            }
        }
        chatExpandBox?.addView(commandInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        chatExpandBox?.addView(sendBtn)
        pillCard?.addView(chatExpandBox)

        val pillLp = LinearLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.56).toInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = (6 * density).toInt()
        }
        root.addView(pillCard, pillLp)

        // Right side: Animated Character Mascot with Live Props (Headphones/Laptop/Camera/WhatsApp)
        characterView = AssistantCharacterView(this).apply {
            bubbleMode = true
            style = config.characterStyle
            hudTheme = config.hudTheme
            customAvatarUri = config.customAvatarUri
            state = if (activeListening) AssistantCharacterView.State.LISTENING else AssistantCharacterView.State.IDLE
            actionProp = if (activeListening) ActionProp.HEADPHONES else ActionProp.NONE
        }
        root.addView(characterView, LinearLayout.LayoutParams(charPx, charPx))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (6 * density).toInt()
            y = (resources.displayMetrics.heightPixels * 0.28f).toInt()
        }

        // Allow dragging the floating character vertically/horizontally; tap wakes up!
        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        var dragged = false
        characterView?.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    tx = ev.rawX
                    ty = ev.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (tx - ev.rawX).toInt()
                    val dy = (ev.rawY - ty).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) dragged = true
                    params.x = (initX + dx).coerceAtLeast(0)
                    params.y = (initY + dy).coerceAtLeast(40)
                    runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        if (!isOverlayVisible) {
                            SoundEffects.playWakeChime()
                            showHud(activeListening = true)
                            showListeningPill()
                            startListening()
                        } else {
                            startListening()
                        }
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

    private fun setHudFocusable(focusable: Boolean) {
        val params = hudParams ?: return
        val root = hudContainer ?: return
        params.flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun showListeningPill() {
        pillCard?.visibility = View.VISIBLE
        pillTitle?.text = "🎙 ${config.language.listeningLabel}"
        pillSub?.visibility = View.GONE
        pillConfirmRow?.visibility = View.GONE
        pillActionRow?.visibility = View.VISIBLE
        stopAgentBtn?.visibility = View.GONE
        characterView?.state = AssistantCharacterView.State.LISTENING
        characterView?.actionProp = ActionProp.HEADPHONES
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
        pendingFollowUpListen = false
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    showListeningPill()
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
                    pillTitle?.text = "Tap ${config.assistantName} to speak"
                    pillSub?.visibility = View.VISIBLE
                    pillSub?.text = config.language.followUpHint
                    pillActionRow?.visibility = View.VISIBLE
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) handleUserText(text)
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
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        runCatching { speechRecognizer?.startListening(intent) }
    }

    private fun handleUserText(text: String) {
        pillCard?.visibility = View.VISIBLE
        pillTitle?.text = "\"$text\""
        pillSub?.visibility = View.GONE
        pillActionRow?.visibility = View.GONE

        if (pendingConfirmAction != null) {
            val lower = text.lowercase()
            if (lower.contains("yes") || lower.contains("ha") || lower.contains("ok") ||
                lower.contains("confirm") || lower.contains("houdu") || lower.contains("kar do")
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

            val ack = config.language.yesPrompt
            pillTitle?.text = ack

            val result = brain.processCommand(text) { stepMsg, prop ->
                pillTitle?.text = stepMsg
                characterView?.actionProp = prop
            }

            stopAgentBtn?.visibility = View.GONE
            characterView?.actionProp = result.prop

            if (result.shouldStopSession) {
                shouldDismissAfterSpeak = true
                pendingFollowUpListen = false
                pillTitle?.text = result.reply
                tts.speak(result.reply)
                return@launch
            }

            if (result.needsConfirmation && result.pendingAsyncAction != null) {
                pendingConfirmAction = result.pendingAsyncAction
                pillTitle?.text = result.reply
                pillConfirmRow?.visibility = View.VISIBLE
                pillActionRow?.visibility = View.VISIBLE
                characterView?.state = AssistantCharacterView.State.CONFIRMING
                pendingFollowUpListen = true
                tts.speak(result.reply)
            } else {
                SoundEffects.playDoneChime()
                pillConfirmRow?.visibility = View.GONE
                pillTitle?.text = "✓ ${result.reply}"
                pillSub?.text = config.language.followUpHint
                pillSub?.visibility = View.VISIBLE
                pillActionRow?.visibility = View.VISIBLE
                pendingFollowUpListen = config.continuousFollowUp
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
            pendingFollowUpListen = config.continuousFollowUp
            tts.speak(cancelMsg)
            return
        }
        runningJob = serviceScope.launch {
            stopAgentBtn?.visibility = View.VISIBLE
            characterView?.actionProp = ActionProp.LAPTOP
            pillTitle?.text = "Working on it..."
            val message = action.invoke()
            stopAgentBtn?.visibility = View.GONE
            SoundEffects.playDoneChime()
            characterView?.actionProp = ActionProp.DONE
            pillTitle?.text = "✓ $message"
            pillSub?.text = config.language.followUpHint
            pillSub?.visibility = View.VISIBLE
            pillActionRow?.visibility = View.VISIBLE
            pendingFollowUpListen = config.continuousFollowUp
            tts.speak(message)
        }
    }

    private fun collapseToIdleOrClose() {
        pendingFollowUpListen = false
        speechRecognizer?.destroy()
        speechRecognizer = null
        runningJob?.cancel()
        if (config.showFloatingBubble) {
            showHud(activeListening = false)
        } else {
            removeAllWindows()
            stopSelf()
        }
    }

    private fun removeAllWindows() {
        isOverlayVisible = false
        ensureEdgeGlow(false)
        speechRecognizer?.destroy()
        speechRecognizer = null
        hudContainer?.let {
            runCatching { windowManager.removeView(it) }
            hudContainer = null
        }
    }

    private fun buildNotification(): Notification {
        val openStudio = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_OVERLAY)
            .setContentTitle("${config.assistantName} Companion Active")
            .setContentText("Edge Glow & Floating Assistant Ready")
            .setSmallIcon(R.drawable.ic_jarvis_logo)
            .setContentIntent(openStudio)
            .build()
    }

    override fun onDestroy() {
        runningJob?.cancel()
        removeAllWindows()
        tts.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
