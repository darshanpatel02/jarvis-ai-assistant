package com.jarvis.assistant.ai

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import com.jarvis.assistant.control.PersonalVaultAndOcr
import com.jarvis.assistant.control.PhoneController
import com.jarvis.assistant.control.SiriOrganizationManager
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CustomCommand
import com.jarvis.assistant.service.AssistantNotificationService
import com.jarvis.assistant.service.VoiceHudController
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
import kotlinx.coroutines.delay

class AssistantBrain(
    private val context: Context,
    private val config: AssistantConfig
) {
    val phone = PhoneController(context)
    val vaultOcr = PersonalVaultAndOcr(context, config)
    val org = SiriOrganizationManager(context, config)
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
        var s = OfflineTools.resolveMidSentenceCorrections(raw).trim().lowercase()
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
            "तारीख" to "date", "फोटो खींचो" to "camera", "सेल्फी" to "selfie",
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
            "याद रखो" to "remember", "डाउनलोड" to "download", "मौसम" to "weather",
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
        return applyDictationFormatting(s.replace(Regex("""\s+"""), " ").trim())
    }

    private fun applyDictationFormatting(s: String): String {
        return s.replace(" new paragraph ", "\n\n")
            .replace(" new line ", "\n")
    }

    suspend fun processCommand(
        rawInput: String,
        onStepProgress: (String, ActionProp) -> Unit = { _, _ -> }
    ): BrainResult {
        val text = OfflineTools.resolveMidSentenceCorrections(rawInput).trim()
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

        // Delayed Smart Commands ("turn off flashlight in 5 minutes")
        val delayMatch = Regex("""(.+?)\s+(?:in|after)\s+(\d+\s+(?:second|seconds|sec|minute|minutes|min|hour|hours|hr)s?)$""").find(lower)
        if (delayMatch != null && !lower.contains("timer") && !lower.contains("remind")) {
            val cmdPart = delayMatch.groupValues[1].trim()
            val durSec = org.parseDurationSeconds(delayMatch.groupValues[2])
            if (durSec != null && durSec in 2..86400) {
                val msg = org.scheduleDelayedAction(durSec, cmdPart) {
                    processSingleCommand(cmdPart, cmdPart, onStepProgress)
                }
                return BrainResult("$owner, $msg", prop = ActionProp.CLOCK)
            }
        }

        // Complex multi-step big goals go straight to 24-Step Vision Agent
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
        val acc = phone.accessibility()

        // 1. Custom User Shortcuts & Vocal Shortcuts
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
                "SCROLL_DOWN" -> acc?.scrollScreen(true)
                "HOME" -> acc?.goHome()
                "FLASHLIGHT_ON" -> phone.setFlashlight(true)
                "FLASHLIGHT_OFF" -> phone.setFlashlight(false)
            }
            return BrainResult(reply = customMatch.replyText.ifBlank { config.language.yesPrompt }, prop = ActionProp.DONE)
        }

        // 1b. Natural-Language Shortcut Builder ("create shortcut when I say ... open ...")
        if (lower.startsWith("create shortcut ") || lower.startsWith("create a shortcut ") || lower.contains("when i say ")) {
            val shortcutRx = Regex("""when i say\s+(.+?)\s+(open|search|reply|say)\s+(.+)""", RegexOption.IGNORE_CASE)
            val m = shortcutRx.find(rawText) ?: shortcutRx.find(lower)
            if (m != null) {
                val trig = m.groupValues[1].trim()
                val verb = m.groupValues[2].trim().lowercase()
                val tgt = m.groupValues[3].trim()
                val actType = when (verb) {
                    "open" -> "OPEN_APP"
                    "search" -> "OPEN_SEARCH"
                    else -> "SPEAK"
                }
                val updated = config.getCustomCommands() + CustomCommand(
                    triggerPhrase = trig,
                    actionType = actType,
                    actionTarget = tgt,
                    replyText = if (actType == "SPEAK") tgt else "Running shortcut $trig, $owner."
                )
                config.saveCustomCommands(updated)
                return BrainResult("$owner, shortcut saved! Say \"$trig\" anytime.", prop = ActionProp.DONE)
            }
        }

        // 2. Harry Potter Spells & Siri Easter Eggs
        if (lower == "lumos" || lower.contains("lumos maxima")) {
            val (ok, msg) = phone.setFlashlight(true)
            return BrainResult(if (ok) "Lumos! $msg" else msg, prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower == "nox") {
            val (ok, msg) = phone.setFlashlight(false)
            return BrainResult(if (ok) "Nox! Darkness restored." else msg, prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower.startsWith("accio ")) {
            val app = lower.removePrefix("accio ").trim()
            val (ok, msg) = phone.openAppByName(app)
            return BrainResult("Accio $app! $msg", prop = ActionProp.DONE, isSuccess = ok)
        }
        OfflineTools.tryEasterEggsAndFun(lower, owner)?.let {
            return BrainResult(it, prop = ActionProp.DONE)
        }

        // 3. Siri Voice Control Grid Navigation ("show grid" / "tap 7" / "grid 7")
        if (lower.contains("show grid") || lower.contains("voice grid") || lower.contains("number grid")) {
            VoiceHudController.showVoiceGridOverlay()
            return BrainResult("$owner, grid overlay is active. Say 'tap' followed by any number 1 to 15.", prop = ActionProp.CAMERA)
        }
        val tapGridNum = Regex("""^(?:tap|click|grid)\s+(?:number\s+|cell\s+)?(\d{1,2})$""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (tapGridNum != null && tapGridNum in 1..15) {
            val ok = VoiceHudController.tapVoiceGridCell(tapGridNum, context)
            return BrainResult(if (ok) "Tapped grid cell $tapGridNum." else "Enable Accessibility permission to tap grid cell $tapGridNum.", prop = ActionProp.DONE, isSuccess = ok)
        }

        // 4. Siri Delete Voice History / Whose Phone Is This?
        if (lower.contains("delete") && (lower.contains("voice history") || lower.contains("history") || lower.contains("conversation"))) {
            config.clearConversationHistory()
            return BrainResult("$owner, your voice conversation history has been cleared.", prop = ActionProp.DONE)
        }
        if (lower.contains("whose phone is this") || lower.contains("owner info")) {
            val savedOwner = config.getPersonalFacts()["owner"] ?: config.getPersonalFacts()["name"] ?: owner
            val emerg = config.getPersonalFacts()["emergency"]
            val extra = if (!emerg.isNullOrBlank()) " Emergency contact: $emerg." else ""
            return BrainResult("This phone belongs to $savedOwner.$extra", prop = ActionProp.DONE)
        }

        // 5. Personal Memory Vault & Family/Work Relationships ("Sarah is my sister" / "remember my ...")
        val relMatch = Regex("""^([a-zA-Z ]+)\s+is\s+my\s+([a-zA-Z]+)$""").find(lower)
        if (relMatch != null) {
            val person = relMatch.groupValues[1].trim().replaceFirstChar { it.uppercase() }
            val rel = relMatch.groupValues[2].trim().lowercase()
            config.savePersonalFact(rel, person)
            return BrainResult("$owner, got it! $person is saved as your $rel.", prop = ActionProp.DONE)
        }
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

        // 6. Named Simultaneous Timers ("set a 5 min pasta timer", "check timers", "cancel timers")
        if (lower.contains("cancel all timer") || lower == "cancel timer" || lower == "cancel timers") {
            return BrainResult("$owner, ${org.cancelAllTimers()}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("check timer") || lower.contains("how much time left") || lower == "timers") {
            return BrainResult("$owner, ${org.getTimersStatus()}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("timer")) {
            val sec = org.parseDurationSeconds(lower)
            if (sec != null) {
                val labelMatch = Regex("""\b([a-zA-Z]+)\s+timer\b""").find(lower)?.groupValues?.get(1)
                    ?.takeIf { it !in listOf("a", "the", "my", "set", "minute", "minutes", "second", "seconds") }
                val label = labelMatch?.replaceFirstChar { it.uppercase() } ?: "Timer"
                return BrainResult("$owner, ${org.startNamedTimer(label, sec)}", prop = ActionProp.CLOCK)
            }
        }

        // 7. Smart Reminders (Time, Messaging-based, Location-based)
        if (lower.contains("read reminders") || lower.contains("my reminders") || lower.contains("what are my reminders")) {
            return BrainResult("$owner, ${org.listRemindersSummary()}", prop = ActionProp.DONE)
        }
        if (lower.contains("clear reminders")) {
            return BrainResult("$owner, ${org.clearAllReminders()}", prop = ActionProp.DONE)
        }
        if (lower.startsWith("remind me")) {
            val msgTrig = Regex("""remind me\s+(?:when\s+(?:texting|messaging|calling)\s+)([a-zA-Z ]+?)\s+(?:to\s+)(.+)""").find(lower)
            if (msgTrig != null) {
                return BrainResult(
                    "$owner, ${org.addReminder(msgTrig.groupValues[2], onContact = msgTrig.groupValues[1])}",
                    prop = ActionProp.DONE
                )
            }
            val locTrig = Regex("""remind me\s+(?:when i (?:arrive|get|reach|leave)(?: at| to)?\s+)([a-zA-Z ]+?)\s+(?:to\s+)(.+)""").find(lower)
            if (locTrig != null) {
                return BrainResult(
                    "$owner, ${org.addReminder(locTrig.groupValues[2], onPlace = locTrig.groupValues[1])}",
                    prop = ActionProp.DONE
                )
            }
            val delaySec = org.parseDurationSeconds(lower)
            val body = lower.removePrefix("remind me").replace(Regex("""in \d+ \w+"""), "").removePrefix("to ").trim()
            return BrainResult(
                "$owner, ${org.addReminder(body.ifBlank { rawText }, delaySeconds = delaySec)}",
                prop = ActionProp.CLOCK
            )
        }

        // 8. Lists & Notes / Journal
        val listAdd = Regex("""add\s+(.+?)\s+to\s+(?:my\s+)?([a-zA-Z\- ]+?)\s+list""").find(lower)
        if (listAdd != null) {
            val item = listAdd.groupValues[1].trim()
            val listName = listAdd.groupValues[2].trim()
            config.addListItem(listName, item)
            return BrainResult("$owner, added \"$item\" to your $listName list.", prop = ActionProp.DONE)
        }
        val listRead = Regex("""(?:what is on|read|show)\s+(?:my\s+)?([a-zA-Z\- ]+?)\s+list""").find(lower)
        if (listRead != null) {
            val listName = listRead.groupValues[1].trim().lowercase()
            val items = config.getLists()[listName].orEmpty()
            return if (items.isEmpty()) BrainResult("$owner, your $listName list is empty.", prop = ActionProp.DONE)
            else BrainResult("$owner, your $listName list has: ${items.joinToString(", ")}.", prop = ActionProp.DONE)
        }
        if (lower.startsWith("create a note") || lower.startsWith("create note") || lower.startsWith("take a note") || lower.startsWith("journal ")) {
            val body = lower
                .removePrefix("create a note").removePrefix("create note")
                .removePrefix("take a note").removePrefix("journal")
                .removePrefix("saying").trim()
            if (body.isNotEmpty()) {
                config.saveNote("Voice Note", body, append = false)
                return BrainResult("$owner, saved note: \"$body\".", prop = ActionProp.DONE)
            }
        }
        val appendNote = Regex("""append\s+(.+?)\s+to\s+(?:my\s+)?note""").find(lower)
        if (appendNote != null) {
            val body = appendNote.groupValues[1].trim()
            config.saveNote("Voice Note", body, append = true)
            return BrainResult("$owner, appended \"$body\" to your Voice Note.", prop = ActionProp.DONE)
        }
        if (lower.contains("read my notes") || lower == "my notes") {
            val notes = config.getNotes()
            if (notes.isEmpty()) return BrainResult("$owner, you have no saved notes yet.", prop = ActionProp.DONE)
            return BrainResult(notes.entries.joinToString(". ") { "${it.key}: ${it.value}" }, prop = ActionProp.DONE)
        }

        // 9. Math, Tip, Bill Split & Unit/Currency/Timezone Conversions
        OfflineTools.tryEvaluateMathAndSplit(lower)?.let {
            return BrainResult("$owner, $it", prop = ActionProp.DONE)
        }
        OfflineTools.tryUnitOrTimezoneConversion(lower)?.let {
            return BrainResult("$owner, $it", prop = ActionProp.CLOCK)
        }

        // 10. Live Weather, Dictionary & Ambient Sounds
        if (lower.contains("weather") || lower.contains("temperature") || lower.contains("air quality")) {
            val city = Regex("""(?:in|at|for)\s+([a-zA-Z ]+)$""").find(lower)?.groupValues?.get(1)?.trim() ?: ""
            onStepProgress("Checking live weather...", ActionProp.CAMERA)
            return BrainResult("$owner, ${OfflineTools.fetchLiveWeather(city)}", prop = ActionProp.DONE)
        }
        if (lower.startsWith("define ") || lower.startsWith("meaning of ")) {
            val word = lower.removePrefix("define ").removePrefix("meaning of ").trim()
            return BrainResult(OfflineTools.fetchWordDefinition(word), prop = ActionProp.DONE)
        }
        if (lower.contains("stop ambient") || lower.contains("stop rain") || lower.contains("stop white noise")) {
            return BrainResult("$owner, ${org.stopAmbientSound()}", prop = ActionProp.DONE)
        }
        if ((lower.contains("play") || lower.contains("start")) &&
            (lower.contains("rain sound") || lower.contains("white noise") || lower.contains("ocean sound") || lower.contains("ambient sound"))
        ) {
            return BrainResult("$owner, ${org.startAmbientSound(lower)}", prop = ActionProp.HEADPHONES)
        }

        // 11. Offline Album & Documents OCR Lookup (finds Aadhaar/PAN/notes across Albums & Documents!)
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

        // 12. Parked Car GPS & Share Live Location
        if (lower.contains("i parked here") || lower.contains("save parked") || lower.contains("remember where i parked")) {
            return BrainResult("$owner, ${phone.saveParkedCarPin(config)}", prop = ActionProp.DONE)
        }
        if (lower.contains("where did i park") || lower.contains("find my car") || lower.contains("parked car")) {
            return BrainResult("$owner, ${phone.findParkedCar(config)}", prop = ActionProp.LAPTOP)
        }
        if (lower.contains("share my location") || lower == "where am i") {
            val link = phone.getCurrentLocationShareLink()
                ?: return BrainResult("$owner, enable Location permission in Apps & Setup first.", prop = ActionProp.DONE, isSuccess = false)
            return BrainResult("$owner, your current GPS location link is: $link", prop = ActionProp.DONE)
        }

        // 13. Calendar (Schedule, Availability Check, Event Creation)
        if (lower.contains("am i free") || lower.contains("calendar conflict") || lower.contains("schedule free")) {
            val hm = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""").find(lower)
            var hr = hm?.groupValues?.get(1)?.toIntOrNull() ?: 15
            val min = hm?.groupValues?.get(2)?.toIntOrNull() ?: 0
            if (hm?.groupValues?.get(3) == "pm" && hr < 12) hr += 12
            return BrainResult("$owner, ${phone.checkCalendarAvailability(hr, min, lower.contains("tomorrow"))}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("calendar") || lower.contains("schedule")) {
            if (lower.contains("schedule ") || lower.contains("add event") || lower.contains("meeting")) {
                val hm = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""").find(lower)
                var hr = hm?.groupValues?.get(1)?.toIntOrNull() ?: 15
                val min = hm?.groupValues?.get(2)?.toIntOrNull() ?: 0
                if (hm?.groupValues?.get(3) == "pm" && hr < 12) hr += 12
                return BrainResult("$owner, ${phone.scheduleCalendarEvent(rawText, hr, min, lower.contains("tomorrow"))}", prop = ActionProp.CLOCK)
            }
            return BrainResult("$owner, ${phone.getCalendarEventsSummary(lower.contains("tomorrow"))}", prop = ActionProp.CLOCK)
        }

        // 14. Siri Onscreen Awareness & Webpage Reader ("what is on my screen?" / "read this page aloud")
        if (lower.contains("read this page") || lower.contains("read page") || lower.contains("read aloud") || lower.contains("read article")) {
            onStepProgress("Reading webpage aloud...", ActionProp.CAMERA)
            val pageText = acc?.readFullPageContent() ?: "Enable Accessibility permission first, $owner."
            return BrainResult(pageText, prop = ActionProp.DONE, isSuccess = acc != null)
        }
        if (lower.contains("what is on") && lower.contains("screen") ||
            lower.contains("summarize") && (lower.contains("screen") || lower.contains("page")) ||
            lower.contains("explain this screen") || lower == "read screen"
        ) {
            onStepProgress("Analyzing screen...", ActionProp.CAMERA)
            if (acc != null && config.geminiApiKey.isNotBlank()) {
                val shot = acc.captureScreenJpegBase64()
                val ui = acc.formatUiTreeForLlm(30)
                val resp = GeminiClient.ask(config, "Summarize what is on my phone screen right now. Screen elements:\n$ui", shot)
                if (!resp.text.isNullOrBlank()) return BrainResult(resp.text, prop = ActionProp.DONE)
            }
            return BrainResult(acc?.readScreenSummary() ?: "Enable Accessibility permission first, $owner.", prop = ActionProp.CAMERA, isSuccess = acc != null)
        }

        // 15. Contact Details Lookup (Phone, Email, Birthday, Address)
        val detailMatch = Regex("""what is ([a-zA-Z ]+?)'?s (?:phone )?(number|email|birthday|address)""").find(lower)
        if (detailMatch != null) {
            return BrainResult("$owner, ${phone.lookupContactDetails(detailMatch.groupValues[1], config)}", prop = ActionProp.DONE)
        }

        // 16. Time / Date / Battery / Storage / Device Info
        if (lower.contains("time") && !lower.contains("set alarm")) {
            return BrainResult("$owner, ${phone.getCurrentTimeAndDate()}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("battery")) {
            return BrainResult("$owner, ${phone.getBatteryPercent()}", prop = ActionProp.DONE)
        }
        if (lower.contains("storage") || lower.contains("phone model") || lower.contains("android version") || lower.contains("device info")) {
            return BrainResult("$owner, ${phone.getStorageAndDeviceInfo()}", prop = ActionProp.DONE)
        }

        // 17. Notifications, Unread Emails, Inline Smart Reply & OTP Copy/Paste
        val inlineReplyMatch = Regex("""^reply\s+(.+?)\s+to\s+([a-zA-Z ]+)$""").find(lower)
        if (inlineReplyMatch != null) {
            val replyText = inlineReplyMatch.groupValues[1].trim()
            val sender = inlineReplyMatch.groupValues[2].trim()
            val inlineRes = AssistantNotificationService.replyToSenderInline(context, sender, replyText)
            if (inlineRes != null) return BrainResult("$owner, $inlineRes", prop = ActionProp.WHATSAPP)
        }
        if (lower.contains("notification") || lower.contains("otp") || lower.contains("unread email") || lower.contains("unread message")) {
            if (lower.contains("otp")) {
                val otp = phone.getLatestOtpCode()
                if (otp != null) {
                    val pasted = acc?.pasteTextIntoFocusedOrIndex(otp) == true
                    return BrainResult(
                        reply = if (pasted) "$owner, copied and pasted OTP $otp!"
                        else "$owner, your latest OTP is $otp (copied to clipboard).",
                        prop = ActionProp.LAPTOP
                    )
                }
                return BrainResult("$owner, no recent OTP notification found yet.", prop = ActionProp.CAMERA, isSuccess = false)
            }
            val emailsOnly = lower.contains("email")
            val msgsOnly = lower.contains("message")
            val summary = phone.readLatestNotifications(emailsOnly = emailsOnly, messagesOnly = msgsOnly)
            if (lower.contains("summarize") && config.geminiApiKey.isNotBlank()) {
                val resp = GeminiClient.ask(config, "Summarize these notifications/emails concisely:\n$summary")
                if (!resp.text.isNullOrBlank()) return BrainResult(resp.text, prop = ActionProp.CAMERA)
            }
            return BrainResult(summary, prop = ActionProp.CAMERA)
        }

        // 18. Share downloaded document / PDF / Aadhaar / PAN to WhatsApp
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
                val cleanName = phone.resolveRelationshipOrContactName(contactMatch, config)
                    .replaceFirstChar { it.uppercase() }
                onStepProgress("Sending to $cleanName on WhatsApp...", ActionProp.WHATSAPP)
                val msg = phone.shareDownloadToWhatsApp(cleanName, keyword)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE)
            }
        }

        // 19. Active Call Handling (Answer / Hang Up / Speaker / WhatsApp Audio & Video Call)
        if (lower.contains("answer call") || lower.contains("pick up call") || lower == "answer") {
            return BrainResult("$owner, ${phone.answerIncomingCall()}", prop = ActionProp.DONE)
        }
        if (lower.contains("hang up") || lower.contains("end call") || lower.contains("decline call") || lower.contains("cut call")) {
            return BrainResult("$owner, ${phone.endOrRejectCall()}", prop = ActionProp.DONE)
        }
        if (lower.contains("speaker on") || lower.contains("put call on speaker")) {
            return BrainResult("$owner, ${phone.setCallSpeakerphone(true)}", prop = ActionProp.HEADPHONES)
        }
        if (lower.contains("speaker off") || lower.contains("earpiece")) {
            return BrainResult("$owner, ${phone.setCallSpeakerphone(false)}", prop = ActionProp.HEADPHONES)
        }
        if (lower.contains("video call") || (lower.contains("whatsapp") && lower.contains("call"))) {
            val target = lower.replace("video call", "").replace("voice call", "").replace("on whatsapp", "")
                .replace("whatsapp", "").replace("call", "").trim()
            if (target.isNotEmpty()) {
                val isVideo = lower.contains("video")
                onStepProgress("Starting call with $target...", ActionProp.WHATSAPP)
                return BrainResult("$owner, ${phone.startWhatsAppCall(phone.resolveRelationshipOrContactName(target, config), isVideo)}", prop = ActionProp.DONE)
            }
        }

        // 20. YouTube / Spotify / Music Playback & Song Recognition
        if (lower.contains("what song is this") || lower.contains("identify song") || lower.contains("name this song")) {
            return BrainResult("$owner, ${phone.identifySongNearby()}", prop = ActionProp.HEADPHONES)
        }
        if (lower in listOf("pause music", "pause song", "pause", "resume music", "play music")) {
            return BrainResult("$owner, ${phone.dispatchMediaControl(if (lower.contains("pause")) "pause" else "play")}", prop = ActionProp.HEADPHONES)
        }
        if (lower.contains("next song") || lower.contains("skip track") || lower.contains("next track")) {
            return BrainResult("$owner, ${phone.dispatchMediaControl("next")}", prop = ActionProp.HEADPHONES)
        }
        if (lower.contains("previous song") || lower.contains("previous track")) {
            return BrainResult("$owner, ${phone.dispatchMediaControl("previous")}", prop = ActionProp.HEADPHONES)
        }
        if (lower.contains("on spotify") || lower.startsWith("play song ") || lower.startsWith("play music ")) {
            val q = lower.removePrefix("play song ").removePrefix("play music ").replace("on spotify", "").trim()
            if (q.isNotEmpty()) return BrainResult("$owner, ${phone.playMusicFromSearch(q)}", prop = ActionProp.HEADPHONES)
        }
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

        // 21. SMS & WhatsApp text messages (with Messaging Reminder pop!)
        if (lower.contains("send sms") || lower.contains("text message")) {
            val m = Regex("""(?:send sms|text message)\s+(?:to\s+)?([a-zA-Z ]+?)\s+(?:saying|say|:)?\s*(.+)""").find(lower)
            if (m != null) {
                val target = m.groupValues[1].trim()
                val msgBody = m.groupValues[2].trim()
                return BrainResult(
                    reply = "$owner, should I send SMS \"$msgBody\" to $target? Say Yes to confirm.",
                    prop = ActionProp.DONE,
                    needsConfirmation = true,
                    pendingAsyncAction = { phone.sendSms(target, msgBody, config) }
                )
            }
        }
        if ((lower.contains("whatsapp") || lower.contains("message")) &&
            (lower.contains("send") || lower.contains("msg") || lower.contains("message") || lower.contains("saying"))
        ) {
            val sendMatch = Regex("""(?:send|msg|message)\s+(.+?)\s+(?:to|ko|ge)\s+([a-zA-Z0-9 ]+)""").find(lower)
            val waToMatch = Regex("""whatsapp\s+([a-zA-Z]+)\s+(?:saying|say|that|:)?\s*(.+)""").find(lower)
            val (rawRecipient, message) = when {
                sendMatch != null -> sendMatch.groupValues[2].replace("on whatsapp", "").trim() to sendMatch.groupValues[1].trim()
                waToMatch != null -> waToMatch.groupValues[1].trim() to waToMatch.groupValues[2].trim()
                else -> "" to ""
            }
            if (rawRecipient.isNotEmpty() && message.isNotEmpty()) {
                val recipient = phone.resolveRelationshipOrContactName(rawRecipient, config)
                val pendingReminders = org.popContactReminders(recipient)
                val remNote = if (pendingReminders.isNotEmpty()) {
                    " Note — your reminder for $recipient: ${pendingReminders.joinToString(", ")}."
                } else ""
                return BrainResult(
                    reply = "$owner, should I send \"$message\" to $recipient on WhatsApp?$remNote Say Yes to confirm.",
                    prop = ActionProp.WHATSAPP,
                    needsConfirmation = true,
                    pendingAsyncAction = { phone.automateWhatsAppMessage(recipient, message) }
                )
            }
        }

        // 22. UPI Payments with Confirmation + Safe PIN Hand-off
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
                val cleanName = phone.resolveRelationshipOrContactName(toMatch, config).replaceFirstChar { it.uppercase() }
                return BrainResult(
                    reply = "$owner, should I open $appPref to pay ₹$amount to $cleanName? Say Yes to confirm.",
                    prop = ActionProp.CLOCK,
                    needsConfirmation = true,
                    pendingAsyncAction = { phone.automateUpiPaymentFlow(cleanName, amount, appPref) }
                )
            }
        }

        // 23. Navigation & Transit Directions
        if (lower.startsWith("walking directions to ") || lower.startsWith("walk to ")) {
            val p = lower.removePrefix("walking directions to ").removePrefix("walk to ").trim()
            return BrainResult("$owner, ${phone.navigateTo(p, "w")}", prop = ActionProp.LAPTOP)
        }
        if (lower.startsWith("cycling directions to ")) {
            val p = lower.removePrefix("cycling directions to ").trim()
            return BrainResult("$owner, ${phone.navigateTo(p, "b")}", prop = ActionProp.LAPTOP)
        }
        if (lower.startsWith("transit directions to ") || lower.startsWith("bus directions to ") || lower.startsWith("metro directions to ")) {
            val p = lower.substringAfter("directions to ").trim()
            return BrainResult("$owner, ${phone.navigateTo(p, "transit")}", prop = ActionProp.LAPTOP)
        }
        if (lower.startsWith("navigate to ") || lower.startsWith("directions to ")) {
            val place = lower.removePrefix("navigate to ").removePrefix("directions to ").trim()
            if (place.isNotEmpty()) return BrainResult("$owner, ${phone.navigateTo(place)}", prop = ActionProp.LAPTOP)
        }

        // 24. Gallery Photo Search
        if (lower.startsWith("find photo") || lower.startsWith("show photo") || lower.startsWith("search photo")) {
            val kw = lower.replace(Regex("""^(find|show|search)\s+photos?\s*(?:of|in|named)?\s*"""), "").trim()
            return BrainResult("$owner, ${phone.searchGalleryPhotoAndOpen(kw)}", prop = ActionProp.CAMERA)
        }

        // 25. Third-party deep shortcuts (Uber, Swiggy, Zomato, Instagram, Play Store)
        if (lower.startsWith("book uber to ") || lower.startsWith("uber to ")) {
            val dest = lower.substringAfter(" to ").trim()
            val u = Uri.parse("https://m.uber.com/ul/?action=setPickup&dropoff[formatted_address]=${Uri.encode(dest)}")
            val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            return BrainResult(if (opened) "$owner, opening Uber ride to $dest." else "$owner, ${phone.openAppByName("uber").second}", prop = ActionProp.LAPTOP)
        }

        // 26. Open ANY installed APK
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

        // 27. Web Search
        if (lower.startsWith("search ") || lower.startsWith("google ") || lower.endsWith(" search")) {
            val q = lower.removePrefix("search ").removePrefix("google ").removeSuffix(" search").trim()
            if (q.isNotEmpty()) {
                onStepProgress("Searching Google...", ActionProp.LAPTOP)
                return BrainResult("$owner, ${phone.webSearch(q)}", prop = ActionProp.DONE)
            }
        }

        // 28. Call Contact / Emergency
        if (lower.contains("call emergency") || lower == "sos" || lower == "call 112" || lower == "call 911") {
            return BrainResult(
                reply = "$owner, should I dial emergency services 112? Say Yes to confirm.",
                prop = ActionProp.CLOCK,
                needsConfirmation = true,
                pendingAsyncAction = { phone.callContactOrNumber("112", config).second }
            )
        }
        if (lower.startsWith("call ") || lower.contains(" call")) {
            val target = lower.replace("call", "").trim()
            if (target.isNotEmpty()) {
                val (ok, msg) = phone.callContactOrNumber(target, config)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
            }
        }

        // 29. Hardware, Camera Modes, Flashlight %, Brightness %, Focus/DND, Quick Settings Tiles, Security
        if (lower.contains("selfie")) return BrainResult("$owner, ${phone.openCamera("selfie")}", prop = ActionProp.CAMERA)
        if (lower.contains("record video")) return BrainResult("$owner, ${phone.openCamera("video")}", prop = ActionProp.CAMERA)
        if (lower == "camera" || lower.contains("open camera")) return BrainResult("$owner, ${phone.openCamera("photo")}", prop = ActionProp.CAMERA)

        val flashPct = Regex("""(?:torch|flashlight).*?(\d{1,3})\s*%""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (flashPct != null) {
            val (ok, msg) = phone.setFlashlight(true, flashPct)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower.contains("torch on") || lower.contains("flashlight on") || lower.contains("light on")) {
            val (ok, msg) = phone.setFlashlight(true)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower.contains("torch off") || lower.contains("flashlight off") || lower.contains("light off")) {
            val (ok, msg) = phone.setFlashlight(false)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }

        val brightPct = Regex("""brightness.*?(\d{1,3})""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (brightPct != null) return BrainResult("$owner, ${phone.setBrightnessPercent(brightPct)}", prop = ActionProp.DONE)
        if (lower.contains("brightness max") || lower.contains("full brightness")) return BrainResult("$owner, ${phone.setBrightnessPercent(100)}", prop = ActionProp.DONE)
        if (lower.contains("brightness low") || lower.contains("dim screen")) return BrainResult("$owner, ${phone.setBrightnessPercent(20)}", prop = ActionProp.DONE)

        val volPct = Regex("""volume.*?(\d{1,3})""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (volPct != null) return BrainResult("$owner, ${phone.setVolumePercent(volPct)}", prop = ActionProp.DONE)
        if (lower.contains("volume up") || lower.contains("increase volume")) return BrainResult(phone.adjustVolume(AudioManager.ADJUST_RAISE), prop = ActionProp.DONE)
        if (lower.contains("volume down") || lower.contains("decrease volume")) return BrainResult(phone.adjustVolume(AudioManager.ADJUST_LOWER), prop = ActionProp.DONE)
        if (lower.contains("mute")) return BrainResult(phone.adjustVolume(AudioManager.ADJUST_MUTE), prop = ActionProp.DONE)

        if (lower.contains("do not disturb") || lower.contains("dnd") || lower.contains("focus mode") || lower.contains("sleep mode")) {
            val turnOff = lower.contains("off") || lower.contains("disable")
            return BrainResult("$owner, ${phone.setDoNotDisturb(!turnOff)}", prop = ActionProp.DONE)
        }

        if (lower.contains("dark mode") || lower.contains("night shift") || lower.contains("night light") ||
            lower.contains("hotspot") || lower.contains("mobile data") || lower.contains("airplane mode") ||
            lower.contains("battery saver") || lower.contains("screen record")
        ) {
            val tiles = when {
                lower.contains("dark mode") -> arrayOf("Dark theme", "Dark mode")
                lower.contains("night") -> arrayOf("Night Light", "Eye comfort")
                lower.contains("hotspot") -> arrayOf("Hotspot", "Mobile Hotspot")
                lower.contains("mobile data") -> arrayOf("Mobile data", "Internet")
                lower.contains("airplane") -> arrayOf("Airplane mode", "Flight mode")
                lower.contains("battery saver") -> arrayOf("Battery Saver", "Power saving")
                else -> arrayOf("Screen record", "Screen recorder")
            }
            val toggled = acc?.toggleQuickSettingTile(*tiles) ?: false
            if (toggled) return BrainResult("$owner, toggled ${tiles.first()}.", prop = ActionProp.DONE)
            return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_SETTINGS, tiles.first())}", prop = ActionProp.DONE)
        }

        if (lower.contains("wifi")) {
            if (acc != null && acc.toggleQuickSettingTile("Wi-Fi", "Internet")) {
                return BrainResult("$owner, toggled Wi-Fi.", prop = ActionProp.DONE)
            }
            return BrainResult("$owner, ${phone.openWifiSettings()}", prop = ActionProp.DONE)
        }
        if (lower.contains("bluetooth")) {
            if (acc != null && acc.toggleQuickSettingTile("Bluetooth")) {
                return BrainResult("$owner, toggled Bluetooth.", prop = ActionProp.DONE)
            }
            return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")}", prop = ActionProp.DONE)
        }
        if (lower.contains("settings")) return BrainResult("$owner, ${phone.openSettingScreen(Settings.ACTION_SETTINGS, "System")}", prop = ActionProp.DONE)

        if (lower.contains("lock screen") || lower.contains("lock my screen") || lower.contains("lock phone")) {
            val ok = acc?.lockScreen() ?: false
            return BrainResult(if (ok) "Locking screen, $owner." else "Enable Accessibility permission first to lock screen by voice.", prop = ActionProp.DONE, isSuccess = ok)
        }
        if (lower.contains("restart phone") || lower.contains("power off phone") || lower.contains("power menu")) {
            val ok = acc?.openPowerDialog() ?: false
            return BrainResult(if (ok) "Opened power/restart menu, $owner." else "Enable Accessibility permission first to open the power menu.", prop = ActionProp.DONE, isSuccess = ok)
        }

        // 30. Accessibility Screen Controls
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

        // 31. Alarms
        if (lower.contains("dismiss alarm") || lower.contains("turn off all alarm") || lower.contains("cancel alarm")) {
            return BrainResult("$owner, ${phone.dismissOrShowAlarms(dismiss = true)}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("show alarm")) {
            return BrainResult("$owner, ${phone.dismissOrShowAlarms(dismiss = false)}", prop = ActionProp.CLOCK)
        }
        if (lower.contains("alarm")) {
            val timeMatch = Regex("""(\d{1,2})[:\s](\d{2})""").find(lower)
            if (timeMatch != null) {
                val h = timeMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val m = timeMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                val (ok, msg) = phone.setAlarm(h, m)
                return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
            }
        }

        // 32. Match installed app name directly
        val appMatch = phone.listLaunchableApps().firstOrNull {
            lower == it.label.lowercase() || lower.contains(it.label.lowercase())
        }
        if (appMatch != null && !lower.contains("chrome") && !lower.contains("download")) {
            val (ok, msg) = phone.openAppByName(appMatch.label)
            return BrainResult("$owner, $msg", prop = ActionProp.DONE, isSuccess = ok)
        }

        // 33. Autonomous Multimodal Agent vs Siri Writing/Translation/Chat
        if (config.geminiApiKey.isNotBlank()) {
            val isWritingOrTranslation = lower.startsWith("write ") || lower.startsWith("draft ") ||
                lower.startsWith("rewrite ") || lower.startsWith("proofread ") ||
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
