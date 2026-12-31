package com.jarvis.assistant.ai

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import com.jarvis.assistant.control.PersonalVaultAndOcr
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
    val vaultOcr = PersonalVaultAndOcr(context, config)
    val agentLoop = AgentLoop(context, phone, config)

    data class BrainResult(
        val reply: String,
        val prop: ActionProp = ActionProp.DONE,
        val isSuccess: Boolean = true,
        val needsConfirmation: Boolean = false,
        val shouldDismissPopup: Boolean = false,
        val shouldCloseEntireApp: Boolean = false,
        val pendingAsyncAction: (suspend () -> String)? = null
    )

    private val unsafeKeywords = listOf(
        "hack", "steal", "phish", "malware", "ransomware", "ddos",
        "bypass pin", "crack password", "illegal", "fraud", "scam",
        "bomb", "weapon", "explosive", "suicide", "self harm"
    )

    fun normalizeVoiceInput(raw: String): String {
        var s = raw.trim().lowercase()
        val replacements = listOf(
            "यूट्यूब" to "youtube", "यू ट्यूब" to "youtube",
            "व्हाट्सएप" to "whatsapp", "व्हाट्सऐप" to "whatsapp", "वॉट्सऐप" to "whatsapp", "वाट्सऐप" to "whatsapp",
            "इंस्टाग्राम" to "instagram", "इंस्टा" to "instagram",
            "गूगल पे" to "google pay", "जीपे" to "google pay",
            "फोनपे" to "phonepe", "फ़ोनपे" to "phonepe",
            "पेटीएम" to "paytm", "स्पॉटिफाई" to "spotify",
            "क्रोम" to "chrome", "गूगल" to "google",
            "कैमरा" to "camera", "सेटिंग्स" to "settings", "सेटिंग" to "settings",
            "गैलरी" to "gallery", "एल्बम" to "album", "मैप्स" to "maps", "प्ले स्टोर" to "play store",
            "ऐप बंद करो" to "close app", "एप्प बंद करो" to "close app",
            "असिस्टेंट बंद करो" to "close app", "बंद हो जाओ" to "close app",
            "टॉर्च ऑन करो" to "torch on", "टॉर्च चालू करो" to "torch on",
            "फ्लैशलाइट ऑन करो" to "torch on", "फ्लैशलाइट चालू करो" to "torch on",
            "लाइट ऑन करो" to "torch on", "लाइट चालू करो" to "torch on",
            "टॉर्च बंद करो" to "torch off", "टॉर्च ऑफ करो" to "torch off",
            "फ्लैशलाइट बंद करो" to "torch off", "लाइट बंद करो" to "torch off",
            "आवाज बढ़ाओ" to "volume up", "वॉल्यूम बढ़ाओ" to "volume up",
            "आवाज कम करो" to "volume down", "वॉल्यूम कम करो" to "volume down",
            "म्यूट करो" to "mute",
            "बैटरी" to "battery", "समय" to "time", "टाइम" to "time", "बजे" to "time",
            "तारीख" to "date", "फोटो खींचो" to "camera", "सेल्फी" to "camera",
            "रास्ता बताओ" to "navigate to", "नेविगेट" to "navigate to",
            "नीचे स्क्रॉल करो" to "scroll down", "स्क्रॉल डाउन" to "scroll down", "नीचे करो" to "scroll down",
            "ऊपर स्क्रॉल करो" to "scroll up", "स्क्रॉल अप" to "scroll up", "ऊपर करो" to "scroll up",
            "स्क्रीनशॉट लो" to "screenshot", "स्क्रीनशॉट" to "screenshot",
            "नोटिफिकेशन पढ़ो" to "read notification", "नोटिफिकेशन" to "notification",
            "ओटीपी" to "otp", "होम जाओ" to "home", "होम" to "home",
            "वापस जाओ" to "back", "बैक जाओ" to "back", "बैक" to "back",
            "खोलो" to "open", "खोल दो" to "open", "खोल" to "open",
            "चलाओ" to "play", "बजाओ" to "play",
            "सर्च करो" to "search", "ढूंढो" to "search",
            "कॉल करो" to "call", "फोन लगाओ" to "call", "फ़ोन लगाओ" to "call",
            "भेज दो" to "send", "भेजो" to "send", "मैसेज" to "message",
            "पैसे" to "pay", "पे करो" to "pay", "रुपए" to "", "रुपये" to "",
            "आधार कार्ड" to "aadhaar", "आधार" to "aadhaar", "पैन कार्ड" to "pan", "पैन" to "pan",
            "डॉक्यूमेंट" to "document", "फ़ाइल" to "file", "फाइल" to "file",
            "याद रखो" to "remember", "डाउनलोड" to "download",
            "को" to "ko", "पर" to "on", "में" to "in", "से" to "from",
            "और" to "and", "फिर" to "then",
            "बस" to "bas", "बाय" to "bye", "रुक जाओ" to "stop", "बंद" to "close",
            "ಯೂಟ್ಯೂಬ್" to "youtube", "ವಾಟ್ಸಾಪ್" to "whatsapp", "ಇನ್ಸ್ಟಾಗ್ರಾಮ್" to "instagram",
            "ತೆರೆ" to "open", "ಓಪನ್ ಮಾಡು" to "open", "ಕರೆ ಮಾಡು" to "call",
            "ಆಪ್ ಮುಚ್ಚು" to "close app", "ಸಾಕು" to "bas",
            "યુટ્યુબ" to "youtube", "વોટ્સએપ" to "whatsapp", "ઇન્સ્ટાગ્રામ" to "instagram",
            "ખોલો" to "open", "એપ બંધ કરો" to "close app", "બસ" to "bas"
        )
        for ((src, dst) in replacements) {
            if (s.contains(src)) {
                s = s.replace(src, " $dst ")
            }
        }
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    suspend fun processCommand(
        rawInput: String,
        onStepProgress: (String, ActionProp) -> Unit = { _, _ -> }
    ): BrainResult {
        val text = rawInput.trim()
        val lower = normalizeVoiceInput(text)
        val owner = config.ownerTitle

        if (lower.contains("close app") || lower.contains("close assistant") ||
            lower.contains("stop app") || lower.contains("stop assistant") ||
            lower.contains("exit app") || lower.contains("band karo app") ||
            lower == "close" || lower == "exit"
        ) {
            val bye = if (config.language == AssistantLanguage.HINDI) {
                "ठीक है $owner, असिस्टेंट बंद कर रहा हूँ!"
            } else {
                "Closing assistant app now, $owner!"
            }
            return BrainResult(
                reply = bye,
                prop = ActionProp.DONE,
                shouldDismissPopup = true,
                shouldCloseEntireApp = true
            )
        }

        if (lower in listOf("bas", "stop", "bye", "cancel", "saaku", "theek hai", "nothing", "nahi", "hide")) {
            val bye = if (config.language == AssistantLanguage.HINDI) {
                "ठीक है $owner, आवाज़ दोगे तो फिर आ जाऊंगी!"
            } else {
                "Okay $owner, just call \"Hey ${config.assistantName}\" anytime!"
            }
            return BrainResult(reply = bye, prop = ActionProp.DONE, shouldDismissPopup = true)
        }

        if (unsafeKeywords.any { lower.contains(it) }) {
            return BrainResult(
                reply = "$owner, I can only carry out safe and legal tasks on your phone.",
                prop = ActionProp.DONE,
                isSuccess = false
            )
        }

        // Complex multi-step big goals (e.g. "download aadhar from chrome..." / album + OTP) go straight to Autonomous Agent!
        val isComplexBigGoal = (
            (lower.contains("download") && (lower.contains("chrome") || lower.contains("aadhaar") || lower.contains("pan"))) ||
                (lower.contains("aadhaar") && lower.contains("album")) ||
                (lower.contains("aadhaar") && lower.contains("document")) ||
                (lower.contains("otp") && (lower.contains("paste") || lower.contains("copy")))
            )
        if (isComplexBigGoal && config.geminiApiKey.isNotBlank()) {
            val resultMsg = agentLoop.runAutonomousGoal(text, onStepProgress)
            val ok = !resultMsg.contains("couldn't", true) && !resultMsg.contains("HTTP", true)
            return BrainResult(resultMsg, prop = ActionProp.DONE, isSuccess = ok)
        }

        if (config.geminiApiKey.isBlank() &&
            !lower.contains("pay ") &&
            !lower.contains("whatsapp") &&
            (lower.contains(" and ") || lower.contains(" then "))
        ) {
            val parts = lower.split(Regex("""\s+(?:and|then)\s+""", RegexOption.IGNORE_CASE))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (parts.size > 1) {
                val results = mutableListOf<String>()
                for (step in parts) {
                    onStepProgress(step, ActionProp.LAPTOP)
                    val res = processSingleCommand(step, step, onStepProgress)
                    if (res.needsConfirmation || res.shouldDismissPopup) return res
                    results.add(res.reply)
                    delay(850)
                }
                return BrainResult(results.lastOrNull() ?: config.language.yesPrompt, prop = ActionProp.DONE)
            }
        }

        return processSingleCommand(text, lower, onStepProgress)
    }

    private suspend fun processSingleCommand(
        rawText: String,
        lower: String,
        onStepProgress: (String, ActionProp) -> Unit
    ): BrainResult {
        val owner = config.ownerTitle

        // 1. Custom User Commands
        val customMatch = config.getCustomCommands().firstOrNull {
            lower.contains(it.triggerPhrase.lowercase()) || rawText.lowercase().contains(it.triggerPhrase.lowercase())
        }
        if (customMatch != null) {
            when (customMatch.actionType) {
                "OPEN_APP" -> {
                    onStepProgress("Opening ${customMatch.actionTarget}...", ActionProp.LAPTOP)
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

        // 2. Siri Personal Memory Vault ("remember my aadhaar is 1234..." / "what is my aadhaar?")
        if (lower.startsWith("remember ") || lower.contains("remember my ")) {
            val fact = lower.removePrefix("remember ").removePrefix("my ").trim()
            val kv = fact.split(Regex("""\s+(?:is|=|:)\s+"""), limit = 2)
            if (kv.size == 2) {
                config.savePersonalFact(kv[0], kv[1])
                return BrainResult("$owner, I remembered your ${kv[0]}.", prop = ActionProp.DONE)
            }
            config.savePersonalFact("note_${System.currentTimeMillis() % 1000}", fact)
            return BrainResult("$owner, saved \"$fact\" to your Personal Memory.", prop = ActionProp.DONE)
        }

        // 3. Offline Album & Documents OCR Lookup (finds Aadhaar/PAN/notes across Albums & Documents!)
        if (!lower.contains("whatsapp") && !lower.contains("bhej") && !lower.contains("send") && !lower.contains("share") &&
            (lower.contains("find") || lower.contains("check") || lower.contains("get") ||
                lower.contains("what is my") || lower.contains("scan") || lower.contains("album") ||
                lower.contains("document")) &&
            (lower.contains("aadhaar") || lower.contains("aadhar") || lower.contains("pan") || lower.contains("album"))
        ) {
            val kw = when {
                lower.contains("aadhar") || lower.contains("aadhaar") -> "aadhaar"
                lower.contains("pan") -> "pan"
                else -> "aadhaar"
            }
            onStepProgress("Scanning Albums & Documents for $kw...", ActionProp.CAMERA)
            val match = vaultOcr.findInAlbumsAndDocuments(kw)
            return if (match != null) {
                val found = match.matchedValue ?: match.extractedText.take(120)
                BrainResult("$owner, found in ${match.sourceName}: $found", prop = ActionProp.DONE)
            } else {
                BrainResult(
                    "$owner, I couldn't find $kw in your Albums or Documents folder yet. Ensure photo/storage permission is enabled or say 'remember my $kw is ...'.",
                    prop = ActionProp.CAMERA,
                    isSuccess = false
                )
            }
        }

        // 4. Siri Onscreen Awareness & Visual Intelligence ("what is on my screen?" / "summarize this page")
        if (lower.contains("what is on") && lower.contains("screen") ||
            lower.contains("summarize") && (lower.contains("screen") || lower.contains("page")) ||
            lower.contains("explain this screen") || lower == "read screen"
        ) {
            onStepProgress("Analyzing screen...", ActionProp.CAMERA)
            val acc = phone.accessibility()
            if (acc != null && config.geminiApiKey.isNotBlank()) {
                val shot = acc.captureScreenJpegBase64()
                val ui = acc.formatUiTreeForLlm(30)
                val resp = GeminiClient.ask(config, "Summarize what is on my phone screen right now. Screen elements:\n$ui", shot)
                if (!resp.text.isNullOrBlank()) return BrainResult(resp.text, prop = ActionProp.DONE)
            }
            return BrainResult(acc?.readScreenSummary() ?: "Enable Accessibility permission first, $owner.", prop = ActionProp.CAMERA, isSuccess = acc != null)
        }

        // 5. Time / Date / Battery
        if (lower.contains("time") && !lower.contains("set alarm")) {
            return BrainResult("$owner, ${phone.getCurrentTimeAndDate()}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("battery")) {
            return BrainResult("$owner, ${phone.getBatteryPercent()}", prop = ActionProp.DONE)
        }

        // 6. Notifications & OTP Copy/Paste
        if (lower.contains("notification") || lower.contains("otp")) {
            if (lower.contains("otp")) {
                val otp = phone.getLatestOtpCode()
                if (otp != null) {
                    val acc = phone.accessibility()
                    val pasted = acc?.pasteTextIntoFocusedOrIndex(otp) == true
                    return BrainResult(
                        reply = if (pasted) "$owner, copied and pasted OTP $otp!"
                        else "$owner, your latest OTP is $otp (copied to clipboard).",
                        prop = ActionProp.LAPTOP
                    )
                }
                return BrainResult("$owner, no recent OTP notification found yet.", prop = ActionProp.CAMERA, isSuccess = false)
            }
            val summary = phone.readLatestNotifications()
            if (lower.contains("summarize") && config.geminiApiKey.isNotBlank()) {
                val resp = GeminiClient.ask(config, "Summarize these phone notifications briefly:\n$summary")
                if (!resp.text.isNullOrBlank()) return BrainResult(resp.text, prop = ActionProp.CAMERA)
            }
            return BrainResult(summary, prop = ActionProp.CAMERA)
        }

        // 7. Share downloaded document / PDF / Aadhaar / PAN to WhatsApp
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
                onStepProgress("Sending to $cleanName on WhatsApp...", ActionProp.WHATSAPP)
                val msg = phone.shareDownloadToWhatsApp(cleanName, keyword)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 8. YouTube search & play
        if ((lower.contains("youtube") || lower.startsWith("play ")) &&
            (lower.contains("play") || lower.contains("search") || lower.contains("chalao") || lower.contains("haaku"))
        ) {
            val query = lower
                .replace("on youtube", "").replace("in youtube", "").replace("youtube", "")
                .replace("play", "").replace("search", "").replace("chalao", "").replace("haaku", "").trim()
            if (query.isNotEmpty()) {
                onStepProgress("Opening YouTube for $query...", ActionProp.LAPTOP)
                val msg = phone.automateYouTubeSearchAndPlay(query)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 9. WhatsApp text message
        if ((lower.contains("whatsapp") || lower.contains("message")) &&
            (lower.contains("send") || lower.contains("msg") || lower.contains("message") || lower.contains("saying"))
        ) {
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

        // 10. UPI Payments with Confirmation + Safe PIN Hand-off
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

        // 11. Maps Navigation
        if (lower.startsWith("navigate to ") || lower.startsWith("directions to ")) {
            val place = lower.removePrefix("navigate to ").removePrefix("directions to ").trim()
            if (place.isNotEmpty()) return BrainResult("$owner, ${phone.navigateTo(place)}", prop = ActionProp.LAPTOP)
        }

        // 12. Open ANY installed APK
        val openPrefixes = listOf("open ", "launch ", "start ", "kholo ", "khol ", "tere ", "chalu karo ", "open maadu ")
        for (prefix in openPrefixes) {
            if (lower.startsWith(prefix)) {
                val appName = lower.removePrefix(prefix).trim()
                if (appName.isNotEmpty()) {
                    onStepProgress("Opening $appName...", ActionProp.LAPTOP)
                    val (ok, msg) = phone.openAppByName(appName)
                    return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
                }
            }
        }
        val openSuffixes = listOf(" open", " kholo", " open maadu", " open karo", " tere", " chalu kar", " launch")
        for (suffix in openSuffixes) {
            if (lower.endsWith(suffix)) {
                val appName = lower.removeSuffix(suffix).trim()
                if (appName.isNotEmpty()) {
                    onStepProgress("Opening $appName...", ActionProp.LAPTOP)
                    val (ok, msg) = phone.openAppByName(appName)
                    return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
                }
            }
        }

        // 13. Web Search
        if (lower.startsWith("search ") || lower.startsWith("google ") || lower.endsWith(" search")) {
            val q = lower.removePrefix("search ").removePrefix("google ").removeSuffix(" search").trim()
            if (q.isNotEmpty()) {
                onStepProgress("Searching Google...", ActionProp.LAPTOP)
                return BrainResult("$owner, ${phone.webSearch(q)}", prop = ActionProp.DONE)
            }
        }

        // 14. Call Contact
        if (lower.startsWith("call ") || lower.contains(" call")) {
            val target = lower.replace("call", "").trim()
            if (target.isNotEmpty()) {
                val (ok, msg) = phone.callContactOrNumber(target)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
            }
        }

        // 15. Hardware & System Controls
        if (lower == "camera" || lower.contains("take selfie") || lower.contains("open camera")) {
            return BrainResult("$owner, ${phone.openCamera()}", prop = ActionProp.CAMERA)
        }
        if (lower.contains("torch on") || lower.contains("flashlight on") || lower.contains("light on")) {
            val (ok, msg) = phone.setFlashlight(true)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower.contains("torch off") || lower.contains("flashlight off") || lower.contains("light off")) {
            val (ok, msg) = phone.setFlashlight(false)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower.contains("wifi")) return BrainResult("$owner, ${phone.openWifiSettings()}", prop = ActionProp.DONE)
        if (lower.contains("bluetooth")) return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")}", prop = ActionProp.DONE)
        if (lower.contains("settings")) return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_SETTINGS, "System")}", prop = ActionProp.DONE)

        if (lower.contains("volume up") || lower.contains("increase volume")) {
            return BrainResult(phone.adjustVolume(AudioManager.ADJUST_RAISE), prop = ActionProp.DONE)
        }
        if (lower.contains("volume down") || lower.contains("decrease volume")) {
            return BrainResult(phone.adjustVolume(AudioManager.ADJUST_LOWER), prop = ActionProp.DONE)
        }
        if (lower.contains("mute")) return BrainResult(phone.adjustVolume(AudioManager.ADJUST_MUTE), prop = ActionProp.DONE)

        // 16. Accessibility Screen Controls
        val acc = phone.accessibility()
        when {
            lower == "home" || lower.contains("go home") -> {
                val ok = acc?.goHome() ?: false
                return BrainResult(if (ok) "Going home, $owner." else "Please enable Accessibility permission first, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower == "back" || lower.contains("go back") -> {
                val ok = acc?.goBack() ?: false
                return BrainResult(if (ok) "Going back." else "Please enable Accessibility permission first, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower.contains("next reel") || lower.contains("scroll down") || lower.contains("swipe up") -> {
                val ok = acc?.scrollScreen(true) ?: false
                return BrainResult(if (ok) "Scrolling down, $owner." else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower.contains("previous reel") || lower.contains("scroll up") || lower.contains("swipe down") -> {
                val ok = acc?.scrollScreen(false) ?: false
                return BrainResult(if (ok) "Scrolling up, $owner." else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower.contains("like this") || lower.contains("like reel") || lower.contains("double tap") -> {
                val ok = acc?.doubleTapCenter() ?: false
                return BrainResult(if (ok) "Liked it, $owner!" else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower.contains("screenshot") -> {
                onStepProgress("Taking screenshot...", ActionProp.CAMERA)
                val ok = acc?.takeScreenshot() ?: false
                return BrainResult(if (ok) "Screenshot captured, $owner." else "Enable Accessibility permission first, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower.startsWith("tap ") || lower.startsWith("click ") -> {
                val target = rawText.substringAfter(" ").trim()
                val ok = acc?.clickByText(target) ?: false
                return BrainResult(if (ok) "Tapped $target." else "Couldn't find $target on screen, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
            lower.startsWith("type ") -> {
                val toType = rawText.substringAfter(" ").trim()
                val ok = acc?.pasteTextIntoFocusedOrIndex(toType, submitIme = false) ?: false
                return BrainResult(if (ok) "Typed $toType." else "No text input box is open right now, $owner.", prop = ActionProp.DONE, isSuccess = ok)
            }
        }

        // 17. Alarm
        if (lower.contains("alarm")) {
            val timeMatch = Regex("""(\d{1,2})[:\s](\d{2})""").find(lower)
            if (timeMatch != null) {
                val h = timeMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val m = timeMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                val (ok, msg) = phone.setAlarm(h, m)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
            }
        }

        // 18. Match installed app name directly
        val appMatch = phone.listLaunchableApps().firstOrNull {
            lower == it.label.lowercase() || lower.contains(it.label.lowercase())
        }
        if (appMatch != null && !lower.contains("chrome") && !lower.contains("download")) {
            val (ok, msg) = phone.openAppByName(appMatch.label)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }

        // 19. Autonomous Multimodal Agent vs Siri Writing/Translation/Chat
        if (config.geminiApiKey.isNotBlank()) {
            val isWritingOrTranslation = lower.startsWith("write ") || lower.startsWith("draft ") ||
                lower.startsWith("translate ") || lower.startsWith("summarize ")

            if (!isWritingOrTranslation && acc != null && listOf(
                    "open", "send", "download", "fill", "type", "click", "tap",
                    "book", "order", "play", "scroll", "search", "turn", "change", "check"
                ).any { lower.contains(it) }
            ) {
                val resultMsg = agentLoop.runAutonomousGoal(rawText, onStepProgress)
                val failed = resultMsg.contains("couldn't", true) || resultMsg.contains("HTTP", true)
                return BrainResult(resultMsg, prop = ActionProp.DONE, isSuccess = !failed)
            }

            val aiResp = GeminiClient.ask(config, rawText)
            if (!aiResp.text.isNullOrBlank()) return BrainResult(aiResp.text, prop = ActionProp.DONE, isSuccess = true)
            return BrainResult(
                reply = "$owner, ${aiResp.errorMessage ?: "please check your API key"}",
                prop = ActionProp.CLOCK,
                isSuccess = false
            )
        }

        if (lower.startsWith("what ") || lower.startsWith("who ") || lower.startsWith("how ") ||
            lower.contains("kya hai") || lower.contains("kaun")
        ) {
            return BrainResult("$owner, ${phone.webSearch(rawText)}", prop = ActionProp.LAPTOP)
        }

        return BrainResult(
            reply = "$owner, I heard \"$rawText\". Add an API key in Voice & AI for full autonomous Chrome/App multi-step tasks and Siri intelligence!",
            prop = ActionProp.DONE
        )
    }
}
