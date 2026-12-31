package com.jarvis.assistant.ai

import com.jarvis.assistant.control.PhoneController
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.service.AssistantNotificationService
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
import kotlinx.coroutines.delay

class AgentLoop(
    private val phone: PhoneController,
    private val config: AssistantConfig
) {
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

        for (step in 1..16) {
            if (isCancelled) return "Stopped, ${config.ownerTitle}."
            if (acc.isSecureUpiPinScreen()) {
                onStepProgress("${config.ownerTitle}, UPI PIN required", ActionProp.CLOCK)
                return "${config.ownerTitle}, please enter your UPI PIN securely on the screen."
            }
            if (acc.isCaptchaScreen()) {
                onStepProgress("${config.ownerTitle}, CAPTCHA on screen", ActionProp.CAMERA)
                return "${config.ownerTitle}, there is a CAPTCHA on screen. Please complete it and tell me to continue."
            }

            onStepProgress("Reading screen...", ActionProp.CAMERA)
            val uiTree = acc.formatUiTreeForLlm(42)
            val notifSummary = AssistantNotificationService.getRecent(4)
                .joinToString(" | ") { "${it.title}: ${it.text.take(60)}" }
                .ifBlank { "none" }

            val (plan, err) = GeminiClient.planNextPhoneStep(
                config = config,
                goal = goal,
                uiTreeText = uiTree,
                installedAppsSample = appsSample,
                notificationsSummary = notifSummary,
                historyText = history.joinToString(" -> ").ifBlank { "start" }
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
                    phone.openAppByName(app)
                    history.add("opened $app")
                    delay(1500)
                }
                "web_search" -> {
                    val q = plan.optString("query")
                    phone.webSearch(q)
                    history.add("searched '$q'")
                    delay(1600)
                }
                "tap_index" -> {
                    val idx = plan.optInt("index", -1)
                    acc.tapByIndex(idx)
                    history.add("tapped [$idx]")
                    delay(1100)
                }
                "tap_text" -> {
                    val txt = plan.optString("text")
                    acc.clickByText(txt)
                    history.add("tapped '$txt'")
                    delay(1100)
                }
                "tap_xy" -> {
                    val x = plan.optDouble("x", 0.0).toFloat()
                    val y = plan.optDouble("y", 0.0).toFloat()
                    acc.tapAt(x, y)
                    history.add("tapped ($x,$y)")
                    delay(1000)
                }
                "type_text" -> {
                    val idx = if (plan.has("index")) plan.optInt("index") else null
                    val txt = plan.optString("text")
                    val enter = plan.optBoolean("enter", false)
                    acc.typeTextInFocusedOrIndex(txt, idx, enter)
                    history.add("typed '$txt'")
                    delay(1000)
                }
                "scroll" -> {
                    val dir = plan.optString("direction", "down")
                    acc.scrollScreen(dir.equals("down", true))
                    history.add("scrolled $dir")
                    delay(900)
                }
                "read_notifications" -> {
                    history.add("checked notifications")
                    delay(500)
                }
                "share_download_whatsapp" -> {
                    val contact = plan.optString("contact")
                    val keyword = plan.optString("keyword")
                    val msg = phone.shareDownloadToWhatsApp(contact, keyword)
                    history.add("shared download to $contact")
                    onStepProgress(msg, ActionProp.WHATSAPP)
                    delay(1000)
                }
                "wait" -> {
                    val ms = plan.optLong("ms", 1800L).coerceIn(500L, 4000L)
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
