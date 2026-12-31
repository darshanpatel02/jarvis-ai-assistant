package com.jarvis.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import com.jarvis.assistant.service.AssistantOverlayService

/**
 * Launched when the wake word ("Hey Chikku") is heard while the screen is OFF or locked.
 * Lights up the screen, shows over lockscreen, and opens the voice overlay immediately.
 */
class WakeScreenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        val pm = getSystemService(PowerManager::class.java)
        @Suppress("DEPRECATION")
        val wl = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "JarvisAssistant:WakeScreenLock"
        )
        runCatching { wl.acquire(5000L) }

        val km = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && km?.isKeyguardLocked == true) {
            runCatching { km.requestDismissKeyguard(this, null) }
        }

        val remainder = intent?.getStringExtra(com.jarvis.assistant.service.AssistantOverlayService.EXTRA_INITIAL_COMMAND)
        if (Settings.canDrawOverlays(this) || com.jarvis.assistant.service.AssistantAccessibilityService.isRunning()) {
            com.jarvis.assistant.service.VoiceHudController.show(applicationContext, remainder)
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
