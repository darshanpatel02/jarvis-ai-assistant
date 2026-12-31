package com.jarvis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.jarvis.assistant.data.AssistantConfig

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val config = AssistantConfig(context)
        if (config.wakeWordEnabled) {
            val wake = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(wake)
            } else context.startService(wake)
        }
        if (config.showFloatingBubble && Settings.canDrawOverlays(context)) {
            val bubble = Intent(context, AssistantOverlayService::class.java).apply {
                action = AssistantOverlayService.ACTION_SHOW_BUBBLE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(bubble)
            } else context.startService(bubble)
        }
    }
}
