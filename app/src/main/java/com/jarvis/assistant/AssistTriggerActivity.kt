package com.jarvis.assistant

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.jarvis.assistant.service.AssistantOverlayService

class AssistTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Settings.canDrawOverlays(this)) {
            val i = Intent(this, AssistantOverlayService::class.java).apply {
                action = AssistantOverlayService.ACTION_SHOW
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i)
            } else startService(i)
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
