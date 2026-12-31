package com.jarvis.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.data.AssistantConfig

/**
 * Overlay foreground service wrapper delegating to VoiceHudController.
 */
class AssistantOverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.jarvis.assistant.ACTION_SHOW_OVERLAY"
        const val ACTION_SHOW_BUBBLE = "com.jarvis.assistant.ACTION_SHOW_BUBBLE"
        const val ACTION_HIDE = "com.jarvis.assistant.ACTION_HIDE_OVERLAY"
        const val ACTION_STOP_ALL = "com.jarvis.assistant.ACTION_STOP_ALL"
        const val ACTION_REFRESH_STYLE = "com.jarvis.assistant.ACTION_REFRESH_STYLE"
        const val BROADCAST_CLOSE_APP = "com.jarvis.assistant.BROADCAST_CLOSE_APP"
        const val EXTRA_INITIAL_COMMAND = "initial_command"

        val isOverlayVisible: Boolean
            get() = VoiceHudController.isOverlayVisible
    }

    private lateinit var config: AssistantConfig

    override fun onCreate() {
        super.onCreate()
        config = AssistantConfig(this)
        runCatching { startForeground(102, buildNotification()) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALL -> {
                VoiceHudController.closeEntireAppAndServices(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_HIDE -> {
                VoiceHudController.hideOverlayOnly()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_STYLE -> {
                VoiceHudController.refreshStyle(this)
                return START_STICKY
            }
            else -> {
                val initial = intent?.getStringExtra(EXTRA_INITIAL_COMMAND)
                VoiceHudController.show(this, initial) {
                    stopSelf()
                }
                return START_STICKY
            }
        }
    }

    private fun buildNotification(): Notification {
        val openStudio = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_OVERLAY)
            .setContentTitle("${config.assistantName} Active")
            .setContentText("Voice overlay running")
            .setSmallIcon(R.drawable.ic_jarvis_logo)
            .setContentIntent(openStudio)
            .build()
    }

    override fun onDestroy() {
        if (VoiceHudController.isOverlayVisible) {
            VoiceHudController.hideOverlayOnly()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
