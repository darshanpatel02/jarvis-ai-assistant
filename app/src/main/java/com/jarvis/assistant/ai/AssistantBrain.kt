package com.jarvis.assistant.ai

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import com.jarvis.assistant.control.PhoneController
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
import kotlinx.coroutines.delay

class AssistantBrain(
    private val context: Context,
    private val config: AssistantConfig
) {
    val phone = PhoneController(context)
    val agentLoop = AgentLoop(phone, config)

    data class BrainResult(
        val reply: String,
        val prop: ActionProp = ActionProp.DONE,
        val needsConfirmation: Boolean = false,
        val shouldStopSession: Boolean = false,
        val pendingAsyncAction: (suspend () -> String)? = null
    )

    private val unsafeKeywords = listOf(
        "hack", "steal", "phish", "malware", "ransomware", "ddos",
        "bypass pin", "crack password", "illegal", "fraud", "scam",
        "bomb", "weapon", "explosive", "suicide", "self harm"
    )

    suspend fun processCommand(
        rawInput: String,
        onStepProgress: (String, ActionProp) -> Unit = { _, _ -> }
    ): BrainResult {
        val text = rawInput.trim()
        val lower = text.lowercase()
        val owner = config.ownerTitle

        // Follow-up stop words (like "bas" / "stop" / "bye" in the video)
        if (lower in listOf("bas", "stop", "bye", "cancel", "band karo", "saaku", "theek hai", "nothing", "nahi")) {
            val bye = if (config.language == AssistantLanguage.HINDI) {
                "ठीक है $owner, जब ज़रूरत हो बुला लेना!"
            } else {
                "Okay $owner, call me whenever you need me!"
            }
            return BrainResult(reply = bye, prop = ActionProp.DONE, shouldStopSession = true)
        }

        // Safety gate
        if (unsafeKeywords.any { lower.contains(it) }) {
            return BrainResult(
                reply = "$owner, I can only carry out safe and legal tasks on your phone.",
                prop = ActionProp.DONE
            )
        }

        // Multi-step chained commands ("and" / "then") when no API key is configured
        if (config.geminiApiKey.isBlank() &&
            !lower.contains("pay ") &&
            !lower.contains("whatsapp") &&
            (lower.contains(" and ") || lower.contains(" then "))
        ) {
            val parts = text.split(Regex("""\s+(?:and|then)\s+""", RegexOption.IGNORE_CASE))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (parts.size > 1) {
                val results = mutableListOf<String>()
                for (step in parts) {
                    onStepProgress(step, ActionProp.LAPTOP)
                    val res = processSingleCommand(step, onStepProgress)
                    if (res.needsConfirmation) return res
                    results.add(res.reply)
                    delay(900)
                }
                return BrainResult(results.lastOrNull() ?: config.language.yesPrompt, prop = ActionProp.DONE)
            }
        }

        return processSingleCommand(text, onStepProgress)
    }

    private suspend fun processSingleCommand(
        text: String,
        onStepProgress: (String, ActionProp) -> Unit
    ): BrainResult {
        val lower = text.lowercase()
        val owner = config.ownerTitle

        // 1. Custom User Commands
        val customMatch = config.getCustomCommands().firstOrNull {
            lower.contains(it.triggerPhrase.lowercase())
        }
        if (customMatch != null) {
            when (customMatch.actionType) {
                "OPEN_APP" -> {
                    onStepProgress("${customMatch.actionTarget} खोल रहा हूं", ActionProp.LAPTOP)
                    phone.openAppByName(customMatch.actionTarget)
                }
                "OPEN_SEARCH" -> {
                    onStepProgress("Searching...", ActionProp.LAPTOP)
                    phone.webSearch(customMatch.actionTarget)
                }
                "SCROLL_DOWN" -> phone.accessibility()?.scrollScreen(true)
                "HOME" -> phone.accessibility()?.goHome()
                "FLASHLIGHT_ON" -> phone.setFlashlight(true)
                "FLASHLIGHT_OFF" -> phone.setFlashlight(false)
            }
            return BrainResult(reply = customMatch.replyText.ifBlank { config.language.yesPrompt }, prop = ActionProp.DONE)
        }

        // 2. Read notifications / SMS OTP alerts
        if (lower.contains("notification") || lower.contains("otp")) {
            if (lower.contains("otp")) {
                val otp = phone.getLatestOtpCode()
                return BrainResult(
                    reply = if (otp != null) "$owner, your latest OTP notification code is $otp."
                    else "$owner, I didn't see a recent OTP notification yet.",
                    prop = ActionProp.CAMERA
                )
            }
            return BrainResult(phone.readLatestNotifications(), prop = ActionProp.CAMERA)
        }

        // 3. Share downloaded document / PDF / Aadhaar / PAN to WhatsApp (like 01:20 in reference video!)
        if ((lower.contains("document") || lower.contains("file") || lower.contains("pdf") ||
                lower.contains("aadhaar") || lower.contains("aadhar") || lower.contains("pan")) &&
            (lower.contains("bhej") || lower.contains("send") || lower.contains("share") || lower.contains("whatsapp"))
        ) {
            val contactMatch = Regex("""\b([a-zA-Z]+)\s+(?:ko|ge|ne)\b""").find(lower)?.groupValues?.get(1)
                ?: Regex("""\bto\s+([a-zA-Z]+)\b""").find(lower)?.groupValues?.get(1)
            val keyword = when {
                lower.contains("aadhar") || lower.contains("aadhaar") -> "aadhaar"
                lower.contains("pan") -> "pan"
                else -> ""
            }
            if (contactMatch != null) {
                val cleanName = contactMatch.replaceFirstChar { it.uppercase() }
                onStepProgress("$cleanName को WhatsApp पर भेज रहा हूं...", ActionProp.WHATSAPP)
                val msg = phone.shareDownloadToWhatsApp(cleanName, keyword)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 4. YouTube search & play
        if ((lower.contains("youtube") || lower.startsWith("play ")) &&
            (lower.contains("play ") || lower.contains("search ") || lower.contains("chalao") || lower.contains("haaku"))
        ) {
            val query = lower
                .replace("on youtube", "")
                .replace("in youtube", "")
                .replace("youtube me", "")
                .replace("youtube pe", "")
                .replace("play ", "")
                .replace("search ", "")
                .replace("chalao", "")
                .replace("haaku", "")
                .trim()
            if (query.isNotEmpty()) {
                onStepProgress("YouTube खोल रहा हूं...", ActionProp.LAPTOP)
                val msg = phone.automateYouTubeSearchAndPlay(query)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 5. WhatsApp text message
        if (lower.contains("whatsapp") || lower.contains("message ")) {
            val sendMatch = Regex("""(?:send|msg|message)\s+(.+?)\s+(?:to|ko|ge)\s+([a-zA-Z0-9 ]+)""").find(lower)
            val waToMatch = Regex("""whatsapp\s+([a-zA-Z]+)\s+(?:saying|say|that|:)?\s*(.+)""").find(lower)
            if (sendMatch != null) {
                val message = sendMatch.groupValues[1].trim()
                val recipient = sendMatch.groupValues[2].replace("on whatsapp", "").trim()
                return BrainResult(
                    reply = "$owner, should I send \"$message\" to $recipient on WhatsApp? Say Yes to confirm.",
                    prop = ActionProp.WHATSAPP,
                    needsConfirmation = true,
                    pendingAsyncAction = { phone.automateWhatsAppMessage(recipient, message) }
                )
            } else if (waToMatch != null) {
                val recipient = waToMatch.groupValues[1].trim()
                val message = waToMatch.groupValues[2].trim()
                return BrainResult(
                    reply = "$owner, should I send \"$message\" to $recipient on WhatsApp? Say Yes to confirm.",
                    prop = ActionProp.WHATSAPP,
                    needsConfirmation = true,
                    pendingAsyncAction = { phone.automateWhatsAppMessage(recipient, message) }
                )
            }
        }

        // 6. UPI Payments with Confirmation + Safe PIN Hand-off
        if (lower.contains("pay ") || lower.contains("send ") || lower.contains("bhejo") ||
            lower.contains("transfer") || lower.contains("haaku") || lower.contains("moklo") ||
            lower.contains("google pay") || lower.contains("gpay")
        ) {
            val amount = Regex("""\b(\d{1,6})\b""").find(lower)?.groupValues?.get(1)
            val toMatch = Regex("""\bto\s+([a-zA-Z]+)\b""").find(lower)?.groupValues?.get(1)
                ?: Regex("""\b([a-zA-Z]+)\s+(?:ko|ge|ne)\b""").find(lower)?.groupValues?.get(1)
            if (amount != null && toMatch != null) {
                val appPref = when {
                    lower.contains("phonepe") -> "phonepe"
                    lower.contains("paytm") -> "paytm"
                    else -> "google pay"
                }
                val cleanName = toMatch.replaceFirstChar { it.uppercase() }
                return BrainResult(
                    reply = "$owner, should I open $appPref to pay ₹$amount to $cleanName? Say Yes to confirm.",
                    prop = ActionProp.CLOCK,
                    needsConfirmation = true,
                    pendingAsyncAction = { phone.automateUpiPaymentFlow(cleanName, amount, appPref) }
                )
            }
        }

        // 7. Open ANY installed APK directly by spoken name
        val openPrefixes = listOf("open ", "launch ", "start ", "kholo ", "khol ", "tere ", "chalu karo ", "open maadu ")
        for (prefix in openPrefixes) {
            if (lower.startsWith(prefix)) {
                val appName = lower.removePrefix(prefix).trim()
                if (appName.isNotEmpty()) {
                    onStepProgress("$appName खोल रहा हूं", ActionProp.LAPTOP)
                    val (_, msg) = phone.openAppByName(appName)
                    return BrainResult("$owner, $msg", prop = ActionProp.DONE)
                }
            }
        }
        val openSuffixes = listOf(" kholo", " open maadu", " open karo", " tere", " chalu kar")
        for (suffix in openSuffixes) {
            if (lower.endsWith(suffix)) {
                val appName = lower.removeSuffix(suffix).trim()
                onStepProgress("$appName खोल रहा हूं", ActionProp.LAPTOP)
                val (_, msg) = phone.openAppByName(appName)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 8. Web Search
        if (lower.startsWith("search ") || lower.startsWith("google ")) {
            val q = text.substringAfter(" ").trim()
            if (q.isNotEmpty()) {
                onStepProgress("Chrome खोल रहा हूं", ActionProp.LAPTOP)
                return BrainResult("$owner, ${phone.webSearch(q)}", prop = ActionProp.DONE)
            }
        }

        // 9. Call Contact
        if (lower.startsWith("call ") || lower.contains("call maadu") || lower.contains("phone lagao") || lower.contains("call karo")) {
            val target = lower
                .removePrefix("call ")
                .replace("call maadu", "")
                .replace("phone lagao", "")
                .replace("call karo", "")
                .trim()
            if (target.isNotEmpty()) {
                val (_, msg) = phone.callContactOrNumber(target)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 10. Hardware & System Settings
        if (lower.contains("torch on") || lower.contains("flashlight on") || lower.contains("light on") || lower.contains("torch chalu")) {
            val (_, msg) = phone.setFlashlight(true)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE)
        }
        if (lower.contains("torch off") || lower.contains("flashlight off") || lower.contains("light off") || lower.contains("torch band")) {
            val (_, msg) = phone.setFlashlight(false)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE)
        }
        if (lower.contains("wifi")) return BrainResult("$owner, ${phone.openWifiSettings()}", prop = ActionProp.DONE)
        if (lower.contains("bluetooth")) return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")}", prop = ActionProp.DONE)
        if (lower.contains("settings")) return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_SETTINGS, "System")}", prop = ActionProp.DONE)

        if (lower.contains("volume up") || lower.contains("increase volume") || lower.contains("awaaz badhao") || lower.contains("sound jasti")) {
            return BrainResult(phone.adjustVolume(AudioManager.ADJUST_RAISE), prop = ActionProp.DONE)
        }
        if (lower.contains("volume down") || lower.contains("decrease volume") || lower.contains("awaaz kam") || lower.contains("sound kammi")) {
            return BrainResult(phone.adjustVolume(AudioManager.ADJUST_LOWER), prop = ActionProp.DONE)
        }
        if (lower.contains("mute")) return BrainResult(phone.adjustVolume(AudioManager.ADJUST_MUTE), prop = ActionProp.DONE)

        // 11. Accessibility Screen Controls
        val acc = phone.accessibility()
        when {
            lower == "home" || lower.contains("go home") -> {
                val ok = acc?.goHome() ?: false
                return BrainResult(if (ok) "Going home, $owner." else "Please enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower == "back" || lower.contains("go back") -> {
                val ok = acc?.goBack() ?: false
                return BrainResult(if (ok) "Going back." else "Please enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower.contains("next reel") || lower.contains("scroll down") || lower.contains("niche") || lower.contains("swipe up") -> {
                val ok = acc?.scrollScreen(true) ?: false
                return BrainResult(if (ok) "Scrolling down, $owner." else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower.contains("previous reel") || lower.contains("scroll up") || lower.contains("upar") || lower.contains("swipe down") -> {
                val ok = acc?.scrollScreen(false) ?: false
                return BrainResult(if (ok) "Scrolling up, $owner." else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower.contains("like this") || lower.contains("like reel") || lower.contains("double tap") -> {
                val ok = acc?.doubleTapCenter() ?: false
                return BrainResult(if (ok) "Liked it, $owner!" else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower.contains("screenshot") -> {
                onStepProgress("स्क्रीनशॉट ले रहा हूं...", ActionProp.CAMERA)
                val ok = acc?.takeScreenshot() ?: false
                return BrainResult(if (ok) "Screenshot captured, $owner." else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower.contains("read screen") || lower.contains("what is on screen") -> {
                onStepProgress("स्क्रीन पढ़ रहा हूं...", ActionProp.CAMERA)
                return BrainResult(acc?.readScreenSummary() ?: "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE)
            }
            lower.startsWith("tap ") || lower.startsWith("click ") -> {
                val target = text.substringAfter(" ").trim()
                val ok = acc?.clickByText(target) ?: false
                return BrainResult(if (ok) "Tapped $target." else "Couldn't find $target on screen, $owner.", prop = ActionProp.DONE)
            }
            lower.startsWith("type ") -> {
                val toType = text.substringAfter(" ").trim()
                val ok = acc?.typeTextInFocusedOrIndex(toType, submitIme = false) ?: false
                return BrainResult(if (ok) "Typed $toType." else "No text input box is open right now, $owner.", prop = ActionProp.DONE)
            }
        }

        // 12. Alarm
        if (lower.contains("alarm")) {
            val timeMatch = Regex("""(\d{1,2})[:\s](\d{2})""").find(lower)
            if (timeMatch != null) {
                val h = timeMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val m = timeMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                val (_, msg) = phone.setAlarm(h, m)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 13. Any complex / browser / multi-step goal -> Full Autonomous AI Agent!
        if (config.geminiApiKey.isNotBlank()) {
            if (acc != null) {
                val resultMsg = agentLoop.runAutonomousGoal(text, onStepProgress)
                return BrainResult(resultMsg, prop = ActionProp.DONE)
            }
            val aiReply = GeminiClient.ask(config, text)
            if (!aiReply.isNullOrBlank()) return BrainResult(aiReply, prop = ActionProp.DONE)
        }

        val appMatch = phone.listLaunchableApps().firstOrNull {
            lower == it.label.lowercase() || lower.contains(it.label.lowercase())
        }
        if (appMatch != null) {
            val (_, msg) = phone.openAppByName(appMatch.label)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE)
        }

        return BrainResult(
            reply = "$owner, I heard \"$text\". Add a Gemini or Groq API key in Voice & AI so I can automate any custom web/app task like downloading documents and sending them!",
            prop = ActionProp.DONE
        )
    }
}
