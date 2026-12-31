package com.jarvis.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class JarvisApp : Application() {
    companion object {
        const val CHANNEL_WAKE_WORD = "jarvis_wake_word"
        const val CHANNEL_OVERLAY = "jarvis_overlay"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_WAKE_WORD,
                    "Wake Word Listener",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Keeps your personal AI assistant ready for 'Hey <Name>'"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_OVERLAY,
                    "Assistant Overlay",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Displays your animated AI assistant popup"
                }
            )
        }
    }
}
