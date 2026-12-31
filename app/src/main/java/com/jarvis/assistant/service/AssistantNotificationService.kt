package com.jarvis.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import com.jarvis.assistant.data.AssistantConfig
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

class AssistantNotificationService : NotificationListenerService() {

    data class CapturedNotification(
        val key: String,
        val packageName: String,
        val title: String,
        val text: String,
        val otpCode: String?,
        val category: String,
        val replyAction: Notification.Action?,
        val timestampMs: Long
    )

    companion object {
        @Volatile
        var isConnected = false
            private set

        private val recentNotifications = CopyOnWriteArrayList<CapturedNotification>()

        fun getRecent(limit: Int = 10): List<CapturedNotification> =
            recentNotifications.sortedByDescending { it.timestampMs }.take(limit)

        fun getRecentEmails(limit: Int = 6): List<CapturedNotification> =
            recentNotifications
                .filter { it.category == "email" }
                .sortedByDescending { it.timestampMs }
                .take(limit)

        fun getRecentMessages(limit: Int = 8): List<CapturedNotification> =
            recentNotifications
                .filter { it.category == "message" }
                .sortedByDescending { it.timestampMs }
                .take(limit)

        fun getLatestOtp(): String? =
            recentNotifications
                .sortedByDescending { it.timestampMs }
                .firstOrNull { !it.otpCode.isNullOrBlank() && System.currentTimeMillis() - it.timestampMs < 300_000 }
                ?.otpCode

        fun replyToSenderInline(context: android.content.Context, senderQuery: String, replyMessage: String): String? {
            val match = recentNotifications
                .sortedByDescending { it.timestampMs }
                .firstOrNull {
                    it.replyAction != null &&
                        (it.title.contains(senderQuery, ignoreCase = true) ||
                            it.text.contains(senderQuery, ignoreCase = true))
                } ?: return null

            val action = match.replyAction ?: return null
            val remoteInputs = action.remoteInputs ?: return null
            if (remoteInputs.isEmpty()) return null

            return runCatching {
                val results = Bundle()
                for (ri in remoteInputs) {
                    results.putCharSequence(ri.resultKey, replyMessage)
                }
                val intent = Intent()
                RemoteInput.addResultsToIntent(remoteInputs, intent, results)
                action.actionIntent.send(context, 0, intent)
                "Replied \"$replyMessage\" to ${match.title} directly!"
            }.getOrNull()
        }
    }

    private var announceTts: TextToSpeech? = null
    private var announceTtsReady = false

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        announceTts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                announceTtsReady = true
                announceTts?.language = Locale("en", "IN")
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        runCatching { announceTts?.stop(); announceTts?.shutdown() }
        announceTts = null
        announceTtsReady = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg == packageName) return
        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val otpMatch = Regex("""\b(\d{4,8})\b""").find(text)
        val otp = if (text.contains("otp", true) || text.contains("code", true) ||
            text.contains("verification", true) || text.contains("aadhaar", true)
        ) {
            otpMatch?.groupValues?.get(1)
        } else null

        val category = when {
            pkg.contains("gm") || pkg.contains("mail") || pkg.contains("outlook") -> "email"
            pkg.contains("whatsapp") || pkg.contains("messaging") || pkg.contains("mms") ||
                pkg.contains("telegram") || pkg.contains("instagram") || pkg.contains("slack") -> "message"
            notif.category == Notification.CATEGORY_CALL -> "call"
            else -> "general"
        }

        val replyAction = notif.actions?.firstOrNull { act ->
            act.remoteInputs?.isNotEmpty() == true
        }

        recentNotifications.add(
            CapturedNotification(
                key = sbn.key ?: "$pkg:${System.currentTimeMillis()}",
                packageName = pkg,
                title = title,
                text = text,
                otpCode = otp,
                category = category,
                replyAction = replyAction,
                timestampMs = System.currentTimeMillis()
            )
        )
        while (recentNotifications.size > 35) {
            recentNotifications.removeAt(0)
        }

        val cfg = AssistantConfig(applicationContext)
        if (cfg.announceNotificationsEnabled && announceTtsReady && !VoiceHudController.isOverlayVisible) {
            if (category == "call" || category == "message") {
                val msg = if (category == "call") "Incoming call from $title" else "Message from $title: ${text.take(90)}"
                announceTts?.speak(msg, TextToSpeech.QUEUE_ADD, null, "ann_${System.currentTimeMillis()}")
            }
        }
    }
}
