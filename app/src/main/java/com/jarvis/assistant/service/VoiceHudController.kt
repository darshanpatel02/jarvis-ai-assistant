package com.jarvis.assistant.service

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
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
 * Shared Main-Thread Floating Character Pop-Up + Full-Screen Rainbow Edge Glow + Voice Control Grid.
 * Can host its overlays from AssistantOverlayService, WakeWordService (guaranteed background FGS),
 * or AssistantAccessibilityService (TYPE_ACCESSIBILITY_OVERLAY fallback) so "Hey Chikki" ALWAYS pops up!
 */
object VoiceHudController {

    @Volatile
    var isOverlayVisible = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var wm: WindowManager? = null
    private var activeHostStopCallback: (() -> Unit)? = null

    private var config: AssistantConfig? = null
    private var brain: AssistantBrain? = null
    private var tts: VoiceTtsManager? = null

    private var edgeGlowView: EdgeGlowView? = null
    private var gridOverlayView: FrameLayout? = null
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
    private var lastShowMs = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun show(
        hostContext: Context,
        initialCommand: String? = null,
        onHostFinished: (() -> Unit)? = null
    ) {
        mainHandler.post {
            val now = System.currentTimeMillis()
            if (isOverlayVisible && initialCommand.isNullOrBlank() && now - lastShowMs < 900L) {
                return@post
            }
            lastShowMs = now

            val acc = AssistantAccessibilityService.instance
            val canDraw = Settings.canDrawOverlays(hostContext)
            val resolvedCtx = when {
                canDraw -> hostContext
                acc != null -> acc
                else -> hostContext
            }
            val useAccWindow = !canDraw && acc != null
            appCtx = resolvedCtx.applicationContext
            wm = resolvedCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            activeHostStopCallback = onHostFinished

            if (config == null) config = AssistantConfig(resolvedCtx.applicationContext)
            val cfg = config!!
            if (brain == null) brain = AssistantBrain(resolvedCtx.applicationContext, cfg)
            ensureTts(resolvedCtx.applicationContext, cfg)

            SoundEffects.playWakeChime()
            showVoiceHudInternal(resolvedCtx, cfg, useAccWindow)

            if (!initialCommand.isNullOrBlank()) {
                handleUserVoiceText(initialCommand)
            } else {
                val greeting = cfg.language.wakeGreeting
                pillCard?.visibility = View.VISIBLE
                pillTitle?.text = greeting
                pillSub?.visibility = View.VISIBLE
                pillSub?.text = cfg.language.listeningLabel
                pillControlRow?.visibility = View.VISIBLE
                characterView?.state = AssistantCharacterView.State.SPEAKING
                characterView?.actionProp = ActionProp.HEADPHONES
                if (tts?.isReady == true) {
                    pendingListenAfterSpeak = true
                    tts?.speak(greeting)
                } else {
                    startListening()
                }
            }
        }
    }

    fun refreshStyle(ctx: Context) {
        mainHandler.post {
            val cfg = config ?: AssistantConfig(ctx.applicationContext).also { config = it }
            edgeGlowView?.theme = cfg.hudTheme
            characterView?.apply {
                style = cfg.characterStyle
                hudTheme = cfg.hudTheme
                customAvatarUri = cfg.customAvatarUri
            }
        }
    }

    fun hideOverlayOnly() {
        mainHandler.post {
            isOverlayVisible = false
            pendingListenAfterSpeak = false
            runningJob?.cancel()
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
            hideVoiceGridOverlayInternal()
            ensureEdgeGlow(null, null, visible = false, useAccessibilityOverlay = false)
            hudContainer?.let {
                if (it.isAttachedToWindow) runCatching { wm?.removeViewImmediate(it) }
                hudContainer = null
            }
            activeHostStopCallback?.invoke()
            activeHostStopCallback = null
        }
    }

    fun closeEntireAppAndServices(ctx: Context) {
        mainHandler.post {
            runCatching { ctx.stopService(Intent(ctx, WakeWordService::class.java)) }
            runCatching {
                ctx.sendBroadcast(Intent(AssistantOverlayService.BROADCAST_CLOSE_APP).setPackage(ctx.packageName))
            }
            hideOverlayOnly()
            runCatching { ctx.stopService(Intent(ctx, AssistantOverlayService::class.java)) }
        }
    }

    fun showVoiceGridOverlay() {
        mainHandler.post {
            val ctx = appCtx ?: return@post
            val windowMgr = wm ?: return@post
            hideVoiceGridOverlayInternal()

            val dm = ctx.resources.displayMetrics
            val cols = 3
            val rows = 5
            val grid = FrameLayout(ctx).apply {
                val colW = dm.widthPixels / cols
                val rowH = dm.heightPixels / rows
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        val num = r * cols + c + 1
                        val cell = TextView(ctx).apply {
                            text = num.toString()
                            setTextColor(Color.WHITE)
                            textSize = 16f
                            setTypeface(null, Typeface.BOLD)
                            gravity = Gravity.CENTER
                            background = GradientDrawable().apply {
                                setColor(Color.parseColor("#330F172A"))
                                setStroke(2, Color.parseColor("#9900E5FF"))
                            }
                        }
                        val lp = FrameLayout.LayoutParams(colW, rowH).apply {
                            leftMargin = c * colW
                            topMargin = r * rowH
                        }
                        addView(cell, lp)
                    }
                }
            }

            val useAcc = !Settings.canDrawOverlays(ctx) && AssistantAccessibilityService.instance != null
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(useAcc),
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            gridOverlayView = grid
            runCatching { windowMgr.addView(grid, params) }
        }
    }

    fun tapVoiceGridCell(cellNumber: Int, ctx: Context): Boolean {
        val acc = AssistantAccessibilityService.instance ?: return false
        if (cellNumber !in 1..15) return false
        val dm = ctx.resources.displayMetrics
        val cols = 3
        val rows = 5
        val idx = cellNumber - 1
        val r = idx / cols
        val c = idx % cols
        val cx = ((c + 0.5f) / cols) * dm.widthPixels
        val cy = ((r + 0.5f) / rows) * dm.heightPixels
        mainHandler.post { hideVoiceGridOverlayInternal() }
        return acc.tapAt(cx, cy)
    }

    private fun hideVoiceGridOverlayInternal() {
        gridOverlayView?.let {
            if (it.isAttachedToWindow) runCatching { wm?.removeViewImmediate(it) }
            gridOverlayView = null
        }
    }

    private fun ensureTts(context: Context, cfg: AssistantConfig) {
        if (tts != null) return
        tts = VoiceTtsManager(context, cfg) { speaking ->
            val st = if (speaking) AssistantCharacterView.State.SPEAKING else AssistantCharacterView.State.IDLE
            characterView?.state = st
            if (!speaking) {
                if (shouldStopAllAfterSpeak) {
                    shouldStopAllAfterSpeak = false
                    scope.launch {
                        delay(180)
                        closeEntireAppAndServices(context)
                    }
                } else if (shouldDismissPopupAfterSpeak) {
                    shouldDismissPopupAfterSpeak = false
                    scope.launch {
                        delay(180)
                        hideOverlayOnly()
                    }
                } else if (pendingListenAfterSpeak && isOverlayVisible) {
                    pendingListenAfterSpeak = false
                    scope.launch {
                        delay(260)
                        if (isOverlayVisible) startListening()
                    }
                }
            }
        }
    }

    private fun overlayWindowType(useAccessibilityOverlay: Boolean): Int = when {
        useAccessibilityOverlay -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun ensureEdgeGlow(
        ctx: Context?,
        cfg: AssistantConfig?,
        visible: Boolean,
        useAccessibilityOverlay: Boolean
    ) {
        val windowMgr = wm
        if (!visible || ctx == null || cfg == null || !cfg.edgeGlowEnabled || windowMgr == null) {
            edgeGlowView?.let {
                if (it.isAttachedToWindow) runCatching { windowMgr?.removeViewImmediate(it) }
                edgeGlowView = null
            }
            return
        }
        if (edgeGlowView != null) {
            edgeGlowView?.theme = cfg.hudTheme
            return
        }
        val glow = EdgeGlowView(ctx).apply { theme = cfg.hudTheme }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(useAccessibilityOverlay),
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        edgeGlowView = glow
        runCatching { windowMgr.addView(glow, params) }
    }

    private fun showVoiceHudInternal(ctx: Context, cfg: AssistantConfig, useAccessibilityOverlay: Boolean) {
        val windowMgr = wm ?: return
        isOverlayVisible = true
        ensureEdgeGlow(ctx, cfg, visible = true, useAccessibilityOverlay = useAccessibilityOverlay)

        if (hudContainer != null && hudContainer?.isAttachedToWindow == true) {
            refreshStyle(ctx)
            pillCard?.visibility = View.VISIBLE
            return
        }

        val dm = ctx.resources.displayMetrics
        val density = dm.density
        val charPx = (cfg.bubbleSizeDp * density).toInt()
        val pillWidthPx = (dm.widthPixels * 0.56).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 4, 4, 4)
        }

        pillCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5FFFFFF"))
                cornerRadius = 22f * density
                setStroke((1.5f * density).toInt(), Color.parseColor(cfg.hudTheme.primaryHex))
            }
        }

        pillTitle = TextView(ctx).apply {
            text = "🎙 ${cfg.language.listeningLabel}"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            maxLines = 4
        }
        pillCard?.addView(pillTitle)

        pillSub = TextView(ctx).apply {
            text = "Drag character • Tap character to hide"
            setTextColor(Color.parseColor("#64748B"))
            textSize = 11f
            visibility = View.VISIBLE
        }
        pillCard?.addView(pillSub)

        pillConfirmRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, (6 * density).toInt(), 0, 0)
            val yesBtn = Button(ctx).apply {
                text = "Yes"
                setOnClickListener { executePendingConfirmation(true) }
            }
            val noBtn = Button(ctx).apply {
                text = "No"
                setOnClickListener { executePendingConfirmation(false) }
            }
            addView(yesBtn)
            addView(noBtn)
        }
        pillCard?.addView(pillConfirmRow)

        pillControlRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * density).toInt(), 0, 0)
            val startSpeakBtn = Button(ctx).apply {
                text = "🎙 Start"
                textSize = 11f
                setOnClickListener { startListening() }
            }
            val closePopBtn = Button(ctx).apply {
                text = "✕ Hide"
                textSize = 11f
                setOnClickListener { hideOverlayOnly() }
            }
            addView(startSpeakBtn)
            addView(closePopBtn)
        }
        pillCard?.addView(pillControlRow)

        stopAgentBtn = Button(ctx).apply {
            text = "⏹ Stop Task"
            textSize = 11f
            visibility = View.GONE
            setOnClickListener {
                brain?.agentLoop?.isCancelled = true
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

        characterView = AssistantCharacterView(ctx).apply {
            bubbleMode = true
            style = cfg.characterStyle
            hudTheme = cfg.hudTheme
            customAvatarUri = cfg.customAvatarUri
            state = AssistantCharacterView.State.LISTENING
            actionProp = ActionProp.HEADPHONES
        }
        root.addView(characterView, LinearLayout.LayoutParams(charPx, charPx))

        val totalEstWidth = pillWidthPx + charPx + (24 * density).toInt()
        val defaultX = (dm.widthPixels - totalEstWidth).coerceAtLeast(10)
        val defaultY = (dm.heightPixels * 0.25f).toInt()
        val startX = if (cfg.overlayX >= 0) cfg.overlayX.coerceIn(0, (dm.widthPixels - charPx).coerceAtLeast(0)) else defaultX
        val startY = if (cfg.overlayY >= 0) cfg.overlayY.coerceIn(60, (dm.heightPixels - charPx - 120).coerceAtLeast(60)) else defaultY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(useAccessibilityOverlay),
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
                        runCatching { windowMgr.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        cfg.overlayX = params.x
                        cfg.overlayY = params.y
                    } else {
                        hideOverlayOnly()
                    }
                    true
                }
                else -> false
            }
        }

        hudContainer = root
        hudParams = params
        runCatching { windowMgr.addView(root, params) }
    }

    private fun startListening() {
        val ctx = appCtx ?: return
        val cfg = config ?: return
        pendingListenAfterSpeak = false
        tts?.stop()
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(ctx).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    characterView?.state = AssistantCharacterView.State.LISTENING
                    characterView?.actionProp = ActionProp.HEADPHONES
                    pillTitle?.text = "🎙 ${cfg.language.listeningLabel}"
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
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, cfg.language.code)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        runCatching { speechRecognizer?.startListening(intent) }
    }

    private fun handleUserVoiceText(text: String) {
        val ctx = appCtx ?: return
        val cfg = config ?: return
        val activeBrain = brain ?: return

        cfg.appendConversation("user", text)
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
        runningJob = scope.launch {
            stopAgentBtn?.visibility = View.VISIBLE
            characterView?.state = AssistantCharacterView.State.THINKING
            characterView?.actionProp = ActionProp.LAPTOP

            val result = activeBrain.processCommand(text) { stepMsg, prop ->
                pillTitle?.text = stepMsg
                characterView?.actionProp = prop
            }

            cfg.appendConversation("assistant", result.reply)
            stopAgentBtn?.visibility = View.GONE
            characterView?.actionProp = result.prop

            if (result.shouldCloseEntireApp) {
                shouldStopAllAfterSpeak = true
                pendingListenAfterSpeak = false
                pillTitle?.text = result.reply
                if (tts?.isReady == true) tts?.speak(result.reply) else closeEntireAppAndServices(ctx)
                return@launch
            }

            if (result.shouldDismissPopup) {
                shouldDismissPopupAfterSpeak = true
                pendingListenAfterSpeak = false
                pillTitle?.text = result.reply
                if (tts?.isReady == true) tts?.speak(result.reply) else hideOverlayOnly()
                return@launch
            }

            if (result.needsConfirmation && result.pendingAsyncAction != null) {
                pendingConfirmAction = result.pendingAsyncAction
                pillTitle?.text = result.reply
                pillConfirmRow?.visibility = View.VISIBLE
                pillControlRow?.visibility = View.VISIBLE
                characterView?.state = AssistantCharacterView.State.CONFIRMING
                pendingListenAfterSpeak = true
                tts?.speak(result.reply)
            } else {
                SoundEffects.playDoneChime()
                pillConfirmRow?.visibility = View.GONE
                val prefix = if (result.isSuccess) "✓ " else "⚠ "
                pillTitle?.text = "$prefix${result.reply}"
                pillSub?.text = cfg.language.followUpHint
                pillSub?.visibility = View.VISIBLE
                pillControlRow?.visibility = View.VISIBLE
                pendingListenAfterSpeak = cfg.continuousFollowUp
                tts?.speak(result.reply)
            }
        }
    }

    private fun executePendingConfirmation(confirmed: Boolean) {
        val cfg = config ?: return
        val action = pendingConfirmAction
        pendingConfirmAction = null
        pillConfirmRow?.visibility = View.GONE
        if (!confirmed || action == null) {
            val cancelMsg = "Cancelled, ${cfg.ownerTitle}."
            pillTitle?.text = cancelMsg
            pillControlRow?.visibility = View.VISIBLE
            pendingListenAfterSpeak = cfg.continuousFollowUp
            tts?.speak(cancelMsg)
            return
        }
        runningJob = scope.launch {
            stopAgentBtn?.visibility = View.VISIBLE
            characterView?.actionProp = ActionProp.LAPTOP
            pillTitle?.text = "Working on it..."
            val message = action.invoke()
            cfg.appendConversation("assistant", message)
            stopAgentBtn?.visibility = View.GONE
            SoundEffects.playDoneChime()
            characterView?.actionProp = ActionProp.DONE
            pillTitle?.text = "✓ $message"
            pillSub?.text = cfg.language.followUpHint
            pillSub?.visibility = View.VISIBLE
            pillControlRow?.visibility = View.VISIBLE
            pendingListenAfterSpeak = cfg.continuousFollowUp
            tts?.speak(message)
        }
    }
}
