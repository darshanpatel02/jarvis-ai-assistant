package com.jarvis.assistant.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.CopyOnWriteArrayList

class AssistantNotificationService : NotificationListenerService() {

    data class CapturedNotification(
        val packageName: String,
        val title: String,
        val text: String,
        val otpCode: String?,
        val timestampMs: Long
    )

    companion object {
        @Volatile
        var isConnected = false
            private set

        private val recentNotifications = CopyOnWriteArrayList<CapturedNotification>()

        fun getRecent(limit: Int = 8): List<CapturedNotification> =
            recentNotifications.sortedByDescending { it.timestampMs }.take(limit)

        fun getLatestOtp(): String? =
            recentNotifications
                .sortedByDescending { it.timestampMs }
                .firstOrNull { !it.otpCode.isNullOrBlank() && System.currentTimeMillis() - it.timestampMs < 300_000 }
                ?.otpCode
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg == packageName) return
        val extras = sbn.notification?.extras ?: return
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

        recentNotifications.add(
            CapturedNotification(
                packageName = pkg,
                title = title,
                text = text,
                otpCode = otp,
                timestampMs = System.currentTimeMillis()
            )
        )
        while (recentNotifications.size > 25) {
            recentNotifications.removeAt(0)
        }
    }
}
