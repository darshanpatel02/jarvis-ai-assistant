package com.jarvis.assistant.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.jarvis.assistant.control.PersonalVaultAndOcr
import com.jarvis.assistant.control.PhoneController
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.service.AssistantNotificationService
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
import kotlinx.coroutines.delay

/**
 * 24-Step Self-Healing Multimodal Agent Loop.
 * Combines live Accessibility Screenshot Vision + UI Tree + Album/Document OCR + Clipboard OTP Paste.
 */
class AgentLoop(
    private val context: Context,
    private val phone: PhoneController,
    private val config: AssistantConfig
) {
    private val vaultOcr = PersonalVaultAndOcr(context, config)

    @Volatile
    var isCancelled = false

    suspend fun runAutonomousGoal(
        goal: String,
        onStepProgress: (String, ActionProp) -> Unit
    ): String {
        isCancelled = false
        val acc = phone.accessibility()
            ?: return "${config.ownerTitle}, please turn on Accessibility access first so I can control all apps."

        val appsSample = phone.listLaunchableApps()
            .take(35)
            .joinToString(", ") { it.label }
        val history = mutableListOf<String>()

        for (step in 1..24) {
            if (isCancelled) return "Stopped, ${config.ownerTitle}."
            if (acc.isSecureUpiPinScreen()) {
                onStepProgress("${config.ownerTitle}, UPI PIN required", ActionProp.CLOCK)
                return "${config.ownerTitle}, please enter your UPI PIN securely on the screen."
            }
            if (acc.isCaptchaScreen()) {
                onStepProgress("${config.ownerTitle}, CAPTCHA on screen", ActionProp.CAMERA)
                return "${config.ownerTitle}, a CAPTCHA is on screen. Please complete it yourself and say 'continue'."
            }

            onStepProgress("Reading screen...", ActionProp.CAMERA)
            val uiTree = acc.formatUiTreeForLlm(45)
            val screenshotB64 = acc.captureScreenJpegBase64()
            val notifSummary = AssistantNotificationService.getRecent(5)
                .joinToString(" | ") { "${it.title}: ${it.text.take(80)}${if (!it.otpCode.isNullOrBlank()) " [OTP=${it.otpCode}]" else ""}" }
                .ifBlank { "none" }

            val (plan, err) = GeminiClient.planNextPhoneStep(
                config = config,
                goal = goal,
                uiTreeText = uiTree,
                installedAppsSample = appsSample,
                notificationsSummary = notifSummary,
                personalVaultSummary = config.formatPersonalVaultSummary(),
                historyText = history.takeLast(8).joinToString(" -> ").ifBlank { "start" },
                screenshotJpegBase64 = screenshotB64
            )

            if (plan == null) {
                return if (history.isEmpty()) {
                    "${config.ownerTitle}, couldn't run AI step (${err ?: "check API key/internet"})."
                } else {
                    "${config.ownerTitle}, stopped after ${history.size} steps (${err ?: "done"})."
                }
            }

            val action = plan.optString("action")
            val speak = plan.optString("speak")
            val prop = parseProp(plan.optString("prop", "LAPTOP"))
            if (speak.isNotBlank()) onStepProgress(speak, prop)

            when (action) {
                "open_app" -> {
                    val app = plan.optString("app")
                    val (ok, msg) = phone.openAppByName(app)
                    history.add(if (ok) "opened $app" else "open_app $app FAILED: $msg")
                    delay(1500)
                }
                "open_url" -> {
                    val url = plan.optString("url")
                    val ok = runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.isSuccess
                    history.add(if (ok) "opened URL $url" else "open_url FAILED")
                    delay(2000)
                }
                "web_search" -> {
                    val q = plan.optString("query")
                    phone.webSearch(q)
                    history.add("searched '$q'")
                    delay(1800)
                }
                "scan_album_and_docs" -> {
                    val kw = plan.optString("keyword", "aadhaar")
                    onStepProgress("Scanning Albums & Documents for $kw...", ActionProp.CAMERA)
                    val match = vaultOcr.findInAlbumsAndDocuments(kw)
                    if (match != null) {
                        val valText = match.matchedValue ?: match.extractedText.take(120)
                        history.add("found $kw='$valText' in ${match.sourceName}")
                    } else {
                        history.add("scan_album_and_docs '$kw': nothing found")
                    }
                    delay(400)
                }
                "save_memory" -> {
                    val k = plan.optString("key")
                    val v = plan.optString("value")
                    if (k.isNotBlank() && v.isNotBlank()) {
                        config.savePersonalFact(k, v)
                        history.add("saved $k")
                    }
                }
                "copy_and_paste_otp" -> {
                    val otp = phone.getLatestOtpCode()
                    if (!otp.isNullOrBlank()) {
                        val idx = if (plan.has("index")) plan.optInt("index") else null
                        val pasted = acc.pasteTextIntoFocusedOrIndex(otp, idx, submitIme = false)
                        history.add(if (pasted) "pasted OTP $otp" else "copied OTP $otp to clipboard (paste FAILED — tap OTP box first)")
                    } else {
                        history.add("copy_and_paste_otp FAILED: no recent OTP notification")
                    }
                    delay(800)
                }
                "tap_index" -> {
                    val idx = plan.optInt("index", -1)
                    val ok = acc.tapByIndex(idx)
                    history.add(if (ok) "tapped [$idx]" else "tap_index [$idx] FAILED")
                    delay(1100)
                }
                "tap_text" -> {
                    val txt = plan.optString("text")
                    val ok = acc.clickByText(txt)
                    history.add(if (ok) "tapped '$txt'" else "tap_text '$txt' FAILED — try scroll or tap_xy")
                    delay(1100)
                }
                "tap_xy" -> {
                    val nx = plan.optDouble("x", 500.0).toFloat()
                    val ny = plan.optDouble("y", 500.0).toFloat()
                    val dm = context.resources.displayMetrics
                    // Support both normalized 0..1000 coordinates and raw pixels
                    val px = if (nx <= 1000f && dm.widthPixels > 1000) (nx / 1000f) * dm.widthPixels else nx
                    val py = if (ny <= 1000f && dm.heightPixels > 1000) (ny / 1000f) * dm.heightPixels else ny
                    val ok = acc.tapAt(px, py)
                    history.add(if (ok) "tapped ($nx,$ny)" else "tap_xy FAILED")
                    delay(1000)
                }
                "type_text" -> {
                    val idx = if (plan.has("index")) plan.optInt("index") else null
                    val txt = plan.optString("text")
                    val enter = plan.optBoolean("enter", false)
                    val ok = acc.pasteTextIntoFocusedOrIndex(txt, idx, enter)
                    history.add(if (ok) "typed '$txt'" else "type_text '$txt' FAILED — tap field first")
                    delay(1000)
                }
                "scroll" -> {
                    val dir = plan.optString("direction", "down")
                    acc.scrollScreen(dir.equals("down", true))
                    history.add("scrolled $dir")
                    delay(900)
                }
                "read_notifications" -> {
                    history.add("notifications: $notifSummary")
                    delay(400)
                }
                "share_download_whatsapp" -> {
                    val contact = plan.optString("contact")
                    val keyword = plan.optString("keyword")
                    val msg = phone.shareDownloadToWhatsApp(contact, keyword)
                    history.add("whatsapp share: $msg")
                    onStepProgress(msg, ActionProp.WHATSAPP)
                    delay(1000)
                }
                "wait" -> {
                    val ms = plan.optLong("ms", 2000L).coerceIn(500L, 4500L)
                    delay(ms)
                }
                "back" -> {
                    acc.goBack()
                    history.add("back")
                    delay(800)
                }
                "home" -> {
                    acc.goHome()
                    history.add("home")
                    delay(800)
                }
                "ask_owner", "done" -> {
                    return speak.ifBlank { "Done, ${config.ownerTitle}." }
                }
                else -> break
            }
        }
        return if (history.isEmpty()) {
            "${config.ownerTitle}, I couldn't perform any step on screen."
        } else {
            "${config.ownerTitle}, completed: ${history.takeLast(3).joinToString(", ")}."
        }
    }

    private fun parseProp(name: String): ActionProp = when (name.uppercase()) {
        "HEADPHONES" -> ActionProp.HEADPHONES
        "CAMERA" -> ActionProp.CAMERA
        "CLOCK" -> ActionProp.CLOCK
        "WHATSAPP" -> ActionProp.WHATSAPP
        "DONE" -> ActionProp.DONE
        else -> ActionProp.LAPTOP
    }
}
