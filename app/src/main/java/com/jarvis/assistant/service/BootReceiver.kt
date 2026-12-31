package com.jarvis.assistant.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.data.AssistantConfig

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val config = AssistantConfig(context)
        if (!config.wakeWordEnabled) return

        // On Android 14+, starting a microphone FGS from BOOT_COMPLETED may be blocked by OS policy.
        // Try cleanly and fall back to a 1-tap wake resume notification.
        val started = runCatching {
            val wake = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(wake)
            } else {
                context.startService(wake)
            }
        }.isSuccess

        if (!started) {
            val openApp = PendingIntent.getActivity(
                context, 10, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.notify(
                109,
                NotificationCompat.Builder(context, JarvisApp.CHANNEL_WAKE_WORD)
                    .setContentTitle("Tap to activate ${config.assistantName}")
                    .setContentText("Phone restarted — tap once to resume \"Hey ${config.assistantName}\"")
                    .setSmallIcon(R.drawable.ic_jarvis_logo)
                    .setAutoCancel(true)
                    .setContentIntent(openApp)
                    .build()
            )
        }
    }
}
